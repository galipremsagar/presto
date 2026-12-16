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
package com.facebook.presto.delta;

import com.facebook.presto.common.predicate.TupleDomain;
import io.delta.kernel.data.FilteredColumnarBatch;
import io.delta.kernel.data.Row;
import io.delta.kernel.utils.CloseableIterator;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.io.IOException;
import java.time.ZoneOffset;
import java.util.NoSuchElementException;

import static com.facebook.presto.delta.DeltaExpressionUtils.iterateWithPartitionPruning;
import static com.google.common.base.Preconditions.checkState;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;

public class TestDeltaExpressionUtils
{
    @DataProvider
    public Object[][] closeCases()
    {
        return new Object[][] {{false, false}, {false, true}, {true, false}, {true, true}};
    }

    @Test(dataProvider = "closeCases")
    public void testRepeatedClose(boolean pruneAllFiles, boolean exhaustIterator)
            throws IOException
    {
        StrictScanIterator input = new StrictScanIterator();
        // All/none predicates do not need a type manager.
        CloseableIterator<Row> rows = iterateWithPartitionPruning(
                input, pruneAllFiles ? TupleDomain.none() : TupleDomain.all(), null, true, ZoneOffset.UTC);
        if (exhaustIterator) {
            assertFalse(rows.hasNext());
        }
        rows.close();
        rows.close();
        assertEquals(input.closeCount, 1);
    }

    private static class StrictScanIterator
            implements CloseableIterator<FilteredColumnarBatch>
    {
        private boolean closed;
        private int closeCount;

        @Override
        public boolean hasNext()
        {
            checkState(!closed, "Iterator is closed");
            return false;
        }

        @Override
        public FilteredColumnarBatch next()
        {
            throw new NoSuchElementException();
        }

        @Override
        public void close()
        {
            // Kernel 4.4.1 checks for remaining scan files while closing to report metrics.
            hasNext();
            closed = true;
            closeCount++;
        }
    }
}
