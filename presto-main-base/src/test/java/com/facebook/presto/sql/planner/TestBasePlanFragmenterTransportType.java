/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.facebook.presto.sql.planner;

import com.facebook.presto.common.type.BigintType;
import com.facebook.presto.spi.ConnectorId;
import com.facebook.presto.spi.TableHandle;
import com.facebook.presto.spi.plan.Partitioning;
import com.facebook.presto.spi.plan.PartitioningScheme;
import com.facebook.presto.spi.plan.PlanNode;
import com.facebook.presto.spi.plan.PlanNodeIdAllocator;
import com.facebook.presto.spi.plan.ValuesNode;
import com.facebook.presto.spi.relation.VariableReferenceExpression;
import com.facebook.presto.sql.planner.iterative.rule.test.PlanBuilder;
import com.facebook.presto.sql.planner.plan.ExchangeNode;
import com.facebook.presto.sql.planner.plan.ExplainAnalyzeNode;
import com.facebook.presto.sql.planner.plan.TransportType;
import com.facebook.presto.sql.tree.ExplainFormat;
import com.facebook.presto.testing.TestingMetadata.TestingTableHandle;
import com.facebook.presto.testing.TestingTransactionHandle;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.util.Optional;

import static com.facebook.presto.SessionTestUtils.TEST_SESSION;
import static com.facebook.presto.metadata.AbstractMockMetadata.dummyMetadata;
import static com.facebook.presto.sql.planner.BasePlanFragmenter.remoteStreamingExchangeTransportType;
import static com.facebook.presto.sql.planner.PlannerUtils.containsCoordinatorOnlyNode;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

@Test(singleThreaded = true)
public class TestBasePlanFragmenterTransportType
{
    private PlanBuilder planBuilder;
    private PlanNodeIdAllocator idAllocator;
    private VariableReferenceExpression col;

    @BeforeMethod
    public void setUp()
    {
        idAllocator = new PlanNodeIdAllocator();
        planBuilder = new PlanBuilder(TEST_SESSION, idAllocator, dummyMetadata());
        col = new VariableReferenceExpression(Optional.empty(), "col", BigintType.BIGINT);
    }

    // -----------------------------------------------------------------------
    // Tests for containsCoordinatorOnlyNode
    // -----------------------------------------------------------------------

    @Test
    public void testWorkerTableScanDoesNotRunOnCoordinator()
    {
        // A regular (non-system) table scan should NOT be detected as coordinator
        assertFalse(containsCoordinatorOnlyNode(
                planBuilder.tableScan("hive", ImmutableList.of(), ImmutableMap.of())));
    }

    @Test
    public void testInformationSchemaTableScanRunsOnCoordinator()
    {
        // information_schema connector is a system connector → should run on coordinator
        ConnectorId infoSchemaId = ConnectorId.createInformationSchemaConnectorId(new ConnectorId("hive"));
        TableHandle handle = new TableHandle(
                infoSchemaId,
                new TestingTableHandle(),
                TestingTransactionHandle.create(),
                Optional.empty());
        assertTrue(containsCoordinatorOnlyNode(
                planBuilder.tableScan(handle, ImmutableList.of(), ImmutableMap.of())));
    }

    @Test
    public void testSystemTablesConnectorRunsOnCoordinator()
    {
        // $system@ connector is a system connector → should run on coordinator
        ConnectorId systemId = ConnectorId.createSystemTablesConnectorId(new ConnectorId("hive"));
        TableHandle handle = new TableHandle(
                systemId,
                new TestingTableHandle(),
                TestingTransactionHandle.create(),
                Optional.empty());
        assertTrue(containsCoordinatorOnlyNode(
                planBuilder.tableScan(handle, ImmutableList.of(), ImmutableMap.of())));
    }

    @Test
    public void testExplainAnalyzeNodeRunsOnCoordinator()
    {
        // ExplainAnalyzeNode is a coordinator-only plan node
        ValuesNode source = planBuilder.values(col);
        ExplainAnalyzeNode explainAnalyze = new ExplainAnalyzeNode(
                Optional.empty(),
                idAllocator.getNextId(),
                source,
                col,
                false,
                ExplainFormat.Type.TEXT);
        assertTrue(containsCoordinatorOnlyNode(explainAnalyze));
    }

    @Test
    public void testValuesNodeDoesNotRunOnCoordinator()
    {
        // A plain ValuesNode is not coordinator-only
        assertFalse(containsCoordinatorOnlyNode(planBuilder.values(col)));
    }

    @Test
    public void testStopsAtRemoteExchangeBoundary()
    {
        // A coordinator-only node behind a remote exchange should NOT be detected,
        // because remote exchanges create fragment boundaries
        ConnectorId infoSchemaId = ConnectorId.createInformationSchemaConnectorId(new ConnectorId("hive"));
        TableHandle handle = new TableHandle(
                infoSchemaId,
                new TestingTableHandle(),
                TestingTransactionHandle.create(),
                Optional.empty());

        ExchangeNode remoteExchange = planBuilder.exchange(e -> e
                .scope(ExchangeNode.Scope.REMOTE_STREAMING)
                .type(ExchangeNode.Type.GATHER)
                .addSource(planBuilder.tableScan(handle, ImmutableList.of(), ImmutableMap.of()))
                .addInputsSet(ImmutableList.of())
                .singleDistributionPartitioningScheme(ImmutableList.of()));

        // The remote exchange itself should NOT be flagged as coordinator
        // (containsCoordinatorOnlyNode stops at remote exchange boundaries)
        assertFalse(containsCoordinatorOnlyNode(remoteExchange));
    }

    @Test
    public void testWalksThroughLocalExchange()
    {
        // A coordinator-only node behind a LOCAL exchange SHOULD be detected,
        // because local exchanges don't create fragment boundaries
        ConnectorId infoSchemaId = ConnectorId.createInformationSchemaConnectorId(new ConnectorId("hive"));
        TableHandle handle = new TableHandle(
                infoSchemaId,
                new TestingTableHandle(),
                TestingTransactionHandle.create(),
                Optional.empty());

        ExchangeNode localExchange = planBuilder.exchange(e -> e
                .scope(ExchangeNode.Scope.LOCAL)
                .type(ExchangeNode.Type.GATHER)
                .addSource(planBuilder.tableScan(handle, ImmutableList.of(), ImmutableMap.of()))
                .addInputsSet(ImmutableList.of())
                .singleDistributionPartitioningScheme(ImmutableList.of()));

        assertTrue(containsCoordinatorOnlyNode(localExchange));
    }

    // -----------------------------------------------------------------------
    // Tests for FragmentProperties transport type
    // -----------------------------------------------------------------------

    @Test
    public void testFragmentPropertiesDefaultsToHttp()
    {
        BasePlanFragmenter.FragmentProperties props = new BasePlanFragmenter.FragmentProperties(
                new com.facebook.presto.spi.plan.PartitioningScheme(
                        com.facebook.presto.spi.plan.Partitioning.create(
                                SystemPartitioningHandle.SINGLE_DISTRIBUTION,
                                ImmutableList.of()),
                        ImmutableList.of(col)));
        assertEquals(props.getOutputTransportType(), TransportType.HTTP);
    }

    @Test
    public void testFragmentPropertiesSetTransportType()
    {
        BasePlanFragmenter.FragmentProperties props = new BasePlanFragmenter.FragmentProperties(
                new com.facebook.presto.spi.plan.PartitioningScheme(
                        com.facebook.presto.spi.plan.Partitioning.create(
                                SystemPartitioningHandle.SINGLE_DISTRIBUTION,
                                ImmutableList.of()),
                        ImmutableList.of(col)));
        props.setOutputTransportType(TransportType.ANY);
        assertEquals(props.getOutputTransportType(), TransportType.ANY);
    }

    @Test
    public void testHasCoordinatorOnlyDistribution()
    {
        BasePlanFragmenter.FragmentProperties props = singleDistributionProperties();
        // Default is not coordinator-only
        assertFalse(props.hasCoordinatorOnlyDistribution());

        // After setting coordinator-only distribution via a coordinator-only node, it returns true
        props.setCoordinatorOnlyDistribution(coordinatorOnlyNode());
        assertTrue(props.hasCoordinatorOnlyDistribution());
    }

    @Test
    public void testSingleNodeDistributionIsNotCoordinatorOnly()
    {
        // SINGLE is a gathering stage on some worker, which speaks every transport; only COORDINATOR_ONLY forces HTTP.
        // force_single_node_output sets SINGLE on the root fragment first; visitTableFinish() then upgrades it.
        BasePlanFragmenter.FragmentProperties props = singleDistributionProperties();
        props.setSingleNodeDistribution();
        assertFalse(props.hasCoordinatorOnlyDistribution());

        props.setCoordinatorOnlyDistribution(coordinatorOnlyNode());
        assertTrue(props.hasCoordinatorOnlyDistribution());
    }

    // -----------------------------------------------------------------------
    // Tests for the per-edge transport decision
    // -----------------------------------------------------------------------

    @Test
    public void testWorkerToWorkerEdgeIsAny()
    {
        // Neither end of the edge touches the coordinator, so the plan may name the workers' in-memory transport
        // (UCX); whether a worker actually uses it is decided on the worker, not here.
        assertEquals(
                remoteStreamingExchangeTransportType(remoteStreamingExchange(workerSource()), singleDistributionProperties()),
                TransportType.ANY);
    }

    @Test
    public void testRepartitionWorkerToWorkerEdgeIsAny()
    {
        // The decision does not depend on the exchange type
        ExchangeNode exchange = planBuilder.exchange(e -> e
                .scope(ExchangeNode.Scope.REMOTE_STREAMING)
                .type(ExchangeNode.Type.REPARTITION)
                .addSource(planBuilder.values(col))
                .addInputsSet(col)
                .fixedHashDistributionPartitioningScheme(ImmutableList.of(col), ImmutableList.of(col)));
        assertEquals(remoteStreamingExchangeTransportType(exchange, singleDistributionProperties()), TransportType.ANY);
    }

    @Test
    public void testProducerOnCoordinatorEdgeStaysHttp()
    {
        assertEquals(
                remoteStreamingExchangeTransportType(remoteStreamingExchange(coordinatorOnlySource()), singleDistributionProperties()),
                TransportType.HTTP);
    }

    @Test
    public void testConsumerOnCoordinatorEdgeStaysHttp()
    {
        // The CTAS / INSERT shape: worker TableWriter fragments feed a fragment that runs on the coordinator (the
        // TableFinish). Judged by its producers alone the edge would be ANY; the consumer must force HTTP, because
        // the coordinator fetches task results over HTTP only and never finds a buffer written over any other transport.
        ExchangeNode exchange = remoteStreamingExchange(workerSource());
        assertEquals(remoteStreamingExchangeTransportType(exchange, singleDistributionProperties()), TransportType.ANY);

        BasePlanFragmenter.FragmentProperties consumerProperties = singleDistributionProperties();
        consumerProperties.setCoordinatorOnlyDistribution(coordinatorOnlyNode());
        assertEquals(remoteStreamingExchangeTransportType(exchange, consumerProperties), TransportType.HTTP);
    }

    @Test
    public void testConsumerUpgradedFromSingleNodeToCoordinatorEdgeStaysHttp()
    {
        // force_single_node_output / single-node execution set SINGLE on the root fragment before the coordinator-only
        // visitor upgrades it to COORDINATOR_ONLY; the edge below must see the final distribution.
        BasePlanFragmenter.FragmentProperties consumerProperties = singleDistributionProperties();
        consumerProperties.setSingleNodeDistribution();
        assertEquals(remoteStreamingExchangeTransportType(remoteStreamingExchange(workerSource()), consumerProperties), TransportType.ANY);

        consumerProperties.setCoordinatorOnlyDistribution(coordinatorOnlyNode());
        assertEquals(remoteStreamingExchangeTransportType(remoteStreamingExchange(workerSource()), consumerProperties), TransportType.HTTP);
    }

    @Test
    public void testBothEndsOnCoordinatorEdgeStaysHttp()
    {
        BasePlanFragmenter.FragmentProperties consumerProperties = singleDistributionProperties();
        consumerProperties.setCoordinatorOnlyDistribution(coordinatorOnlyNode());
        assertEquals(
                remoteStreamingExchangeTransportType(remoteStreamingExchange(coordinatorOnlySource()), consumerProperties),
                TransportType.HTTP);
    }

    @Test
    public void testOneCoordinatorOnlyProducerAmongSeveralForcesHttp()
    {
        // A union-shaped exchange: the edge has one transport annotation shared by all producer fragments, so a single
        // coordinator-only source forces the whole edge to HTTP.
        ExchangeNode exchange = planBuilder.exchange(e -> e
                .scope(ExchangeNode.Scope.REMOTE_STREAMING)
                .type(ExchangeNode.Type.GATHER)
                .addSource(workerSource())
                .addSource(coordinatorOnlySource())
                .addInputsSet(ImmutableList.of())
                .addInputsSet(ImmutableList.of())
                .singleDistributionPartitioningScheme(ImmutableList.of()));
        assertEquals(remoteStreamingExchangeTransportType(exchange, singleDistributionProperties()), TransportType.HTTP);
    }

    // -----------------------------------------------------------------------
    // Tests for PlanFragment transport type serialization
    // -----------------------------------------------------------------------

    @Test
    public void testPlanFragmentConvenienceConstructorDefaultsToHttp()
    {
        PlanFragment fragment = new PlanFragment(
                new com.facebook.presto.spi.plan.PlanFragmentId(0),
                planBuilder.values(col),
                com.google.common.collect.ImmutableSet.of(col),
                SystemPartitioningHandle.SINGLE_DISTRIBUTION,
                ImmutableList.of(),
                new com.facebook.presto.spi.plan.PartitioningScheme(
                        com.facebook.presto.spi.plan.Partitioning.create(
                                SystemPartitioningHandle.SINGLE_DISTRIBUTION,
                                ImmutableList.of()),
                        ImmutableList.of(col)),
                Optional.empty(),
                com.facebook.presto.spi.plan.StageExecutionDescriptor.ungroupedExecution(),
                false,
                Optional.empty(),
                Optional.empty());
        assertEquals(fragment.getOutputTransportType(), TransportType.HTTP);
    }

    @Test
    public void testPlanFragmentFullConstructorPreservesAny()
    {
        PlanFragment fragment = new PlanFragment(
                new com.facebook.presto.spi.plan.PlanFragmentId(1),
                planBuilder.values(col),
                com.google.common.collect.ImmutableSet.of(col),
                SystemPartitioningHandle.SINGLE_DISTRIBUTION,
                ImmutableList.of(),
                new com.facebook.presto.spi.plan.PartitioningScheme(
                        com.facebook.presto.spi.plan.Partitioning.create(
                                SystemPartitioningHandle.SINGLE_DISTRIBUTION,
                                ImmutableList.of()),
                        ImmutableList.of(col)),
                Optional.empty(),
                com.facebook.presto.spi.plan.StageExecutionDescriptor.ungroupedExecution(),
                false,
                TransportType.ANY,
                Optional.empty(),
                Optional.empty());
        assertEquals(fragment.getOutputTransportType(), TransportType.ANY);
    }

    @Test
    public void testPlanFragmentNullTransportTypeDefaultsToHttp()
    {
        // Simulates backward-compatible deserialization where outputTransportType is null
        PlanFragment fragment = new PlanFragment(
                new com.facebook.presto.spi.plan.PlanFragmentId(2),
                planBuilder.values(col),
                com.google.common.collect.ImmutableSet.of(col),
                SystemPartitioningHandle.SINGLE_DISTRIBUTION,
                ImmutableList.of(),
                new com.facebook.presto.spi.plan.PartitioningScheme(
                        com.facebook.presto.spi.plan.Partitioning.create(
                                SystemPartitioningHandle.SINGLE_DISTRIBUTION,
                                ImmutableList.of()),
                        ImmutableList.of(col)),
                Optional.empty(),
                com.facebook.presto.spi.plan.StageExecutionDescriptor.ungroupedExecution(),
                false,
                null,
                Optional.empty(),
                Optional.empty());
        assertEquals(fragment.getOutputTransportType(), TransportType.HTTP);
    }

    // -----------------------------------------------------------------------
    // Helpers
    // -----------------------------------------------------------------------

    // The properties of a consumer fragment as createRemoteStreamingExchange() sees them before any visitor has
    // set a distribution: not single-node, not coordinator-only.
    private BasePlanFragmenter.FragmentProperties singleDistributionProperties()
    {
        return new BasePlanFragmenter.FragmentProperties(new PartitioningScheme(
                Partitioning.create(SystemPartitioningHandle.SINGLE_DISTRIBUTION, ImmutableList.of()),
                ImmutableList.of(col)));
    }

    private ExchangeNode remoteStreamingExchange(PlanNode source)
    {
        return planBuilder.exchange(e -> e
                .scope(ExchangeNode.Scope.REMOTE_STREAMING)
                .type(ExchangeNode.Type.GATHER)
                .addSource(source)
                .addInputsSet(ImmutableList.of())
                .singleDistributionPartitioningScheme(ImmutableList.of()));
    }

    // A scan of the information_schema connector, which only runs on the coordinator.
    private PlanNode coordinatorOnlySource()
    {
        ConnectorId infoSchemaId = ConnectorId.createInformationSchemaConnectorId(new ConnectorId("hive"));
        TableHandle handle = new TableHandle(
                infoSchemaId,
                new TestingTableHandle(),
                TestingTransactionHandle.create(),
                Optional.empty());
        return planBuilder.tableScan(handle, ImmutableList.of(), ImmutableMap.of());
    }

    // A scan of a regular connector, which runs on the workers.
    private PlanNode workerSource()
    {
        return planBuilder.tableScan("hive", ImmutableList.of(), ImmutableMap.of());
    }

    // A plan node that forces its fragment onto the coordinator (same class set as TableFinish, StatisticsWriter,
    // MetadataDelete: PlanFragmenterUtils.isCoordinatorOnlyDistribution()).
    private PlanNode coordinatorOnlyNode()
    {
        ValuesNode source = planBuilder.values(col);
        return new ExplainAnalyzeNode(
                Optional.empty(),
                idAllocator.getNextId(),
                source,
                col,
                false,
                ExplainFormat.Type.TEXT);
    }
}
