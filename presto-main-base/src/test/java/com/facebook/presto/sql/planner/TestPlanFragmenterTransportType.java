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

import com.facebook.presto.spi.plan.PlanFragmentId;
import com.facebook.presto.sql.planner.assertions.BasePlanTest;
import com.facebook.presto.sql.planner.plan.RemoteSourceNode;
import com.facebook.presto.sql.planner.plan.TransportType;
import org.testng.annotations.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import static com.facebook.presto.sql.Optimizer.PlanStage.OPTIMIZED_AND_VALIDATED;
import static java.lang.String.format;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

/**
 * Runs real plans through {@link PlanFragmenter} and checks the transport annotated on both ends of every remote
 * exchange edge: an edge that touches the coordinator on either end must be HTTP (the coordinator speaks only HTTP),
 * every other edge is ANY. The coordinator-only consumer is exercised with EXPLAIN ANALYZE, whose root fragment runs
 * on the coordinator exactly like the TableFinish fragment of a CTAS or INSERT but needs no write-capable connector.
 */
public class TestPlanFragmenterTransportType
        extends BasePlanTest
{
    @Test
    public void testEdgeIntoCoordinatorOnlyConsumerIsHttp()
    {
        // The grouped aggregation adds a worker-to-worker repartition edge below the gather into the root fragment.
        SubPlan root = subplan("EXPLAIN ANALYZE SELECT custkey, count(*) FROM orders GROUP BY custkey", OPTIMIZED_AND_VALIDATED, false);
        assertTrue(root.getFragment().getPartitioning().isCoordinatorOnly(), "the EXPLAIN ANALYZE root fragment runs on the coordinator");

        EdgeCounts counts = assertEdgeTransports(root);
        assertTrue(counts.http >= 1, "expected at least one edge into the coordinator-only root fragment");
        assertTrue(counts.any >= 1, "expected at least one worker-to-worker edge");
    }

    @Test
    public void testWorkerOnlyPlanKeepsAnyOnEveryEdge()
    {
        SubPlan root = subplan("SELECT custkey, count(*) FROM orders GROUP BY custkey", OPTIMIZED_AND_VALIDATED, false);
        assertFalse(root.getFragment().getPartitioning().isCoordinatorOnly(), "the output fragment of a plain query runs on a worker");

        EdgeCounts counts = assertEdgeTransports(root);
        assertEquals(counts.http, 0, "no edge of a worker-only plan touches the coordinator");
        assertTrue(counts.any >= 1, "expected at least one worker-to-worker edge");
    }

    // Walks every (producer fragment -> consumer fragment) edge of the sub plan tree and checks that the producer's
    // output transport and the consumer's RemoteSourceNode transport both equal what the topology requires.
    private static EdgeCounts assertEdgeTransports(SubPlan root)
    {
        EdgeCounts counts = new EdgeCounts();
        Deque<SubPlan> pending = new ArrayDeque<>();
        pending.add(root);
        while (!pending.isEmpty()) {
            SubPlan consumer = pending.remove();
            PlanFragment consumerFragment = consumer.getFragment();

            // the transport the consumer reads each producer fragment over
            Map<PlanFragmentId, TransportType> readTransport = new HashMap<>();
            for (RemoteSourceNode remoteSource : consumerFragment.getRemoteSourceNodes()) {
                for (PlanFragmentId sourceFragmentId : remoteSource.getSourceFragmentIds()) {
                    readTransport.put(sourceFragmentId, remoteSource.getTransportType());
                }
            }

            for (SubPlan producer : consumer.getChildren()) {
                PlanFragment producerFragment = producer.getFragment();
                boolean touchesCoordinator = consumerFragment.getPartitioning().isCoordinatorOnly() || producerFragment.getPartitioning().isCoordinatorOnly();
                TransportType expected = touchesCoordinator ? TransportType.HTTP : TransportType.ANY;
                String edge = format("edge %s -> %s", producerFragment.getId(), consumerFragment.getId());
                assertEquals(producerFragment.getOutputTransportType(), expected, edge + ": producer fragment output transport");
                assertEquals(readTransport.get(producerFragment.getId()), expected, edge + ": consumer RemoteSourceNode transport");
                if (expected == TransportType.HTTP) {
                    counts.http++;
                }
                else {
                    counts.any++;
                }
                pending.add(producer);
            }
        }
        return counts;
    }

    private static class EdgeCounts
    {
        private int http;
        private int any;
    }
}
