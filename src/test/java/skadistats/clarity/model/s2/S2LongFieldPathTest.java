package skadistats.clarity.model.s2;

import org.testng.annotations.Test;
import skadistats.clarity.ClarityException;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

public class S2LongFieldPathTest {

    @Test
    public void maxIndexAtDepthAccountsForOffset() {
        assertEquals(S2LongFieldPathFormat.maxIndexAtDepth(0), 510);
        assertEquals(S2LongFieldPathFormat.maxIndexAtDepth(1), 4095);
        assertEquals(S2LongFieldPathFormat.maxIndexAtDepth(2), 1023);
        assertEquals(S2LongFieldPathFormat.maxIndexAtDepth(3), 1023);
        assertEquals(S2LongFieldPathFormat.maxIndexAtDepth(4), 255);
    }

    @Test
    public void component3HoldsIndex256() {
        var id = 0L;
        for (var i = 0; i < 3; i++) {
            id = S2LongFieldPathFormat.down(id);
        }
        id = S2LongFieldPathFormat.set(id, 3, 256);
        assertEquals(S2LongFieldPathFormat.get(id, 3), 256);
    }

    @Test
    public void component4HoldsIndex128() {
        var id = 0L;
        for (var i = 0; i < 4; i++) {
            id = S2LongFieldPathFormat.down(id);
        }
        id = S2LongFieldPathFormat.set(id, 4, 128);
        assertEquals(S2LongFieldPathFormat.get(id, 4), 128);
    }

    @Test
    public void component0RoundTripsAtMax() {
        var id = S2LongFieldPathFormat.set(0L, 0, 510);
        assertEquals(S2LongFieldPathFormat.get(id, 0), 510);
        assertTrue(id > 0);
    }

    @Test
    public void component0RejectsOverflow() {
        assertThrows(ClarityException.class, () -> S2LongFieldPathFormat.set(0L, 0, 511));
    }

    @Test
    public void upperBoundAtMaxIndexIsSentinel() {
        var fp = new S2LongFieldPath(S2LongFieldPathFormat.set(0L, 0, 510));
        assertEquals(((S2LongFieldPath) fp.upperBoundForSubtreeAt(0)).id(), Long.MAX_VALUE);
    }

    @Test
    public void upperBoundBelowMaxIndexOrdersCorrectly() {
        var below = new S2LongFieldPath(S2LongFieldPathFormat.set(0L, 0, 509));
        var max = new S2LongFieldPath(S2LongFieldPathFormat.set(0L, 0, 510));
        assertTrue(below.compareTo(max) < 0);
        assertEquals(below.upperBoundForSubtreeAt(0), max);
    }

}
