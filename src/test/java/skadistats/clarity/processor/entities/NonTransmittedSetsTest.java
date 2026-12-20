package skadistats.clarity.processor.entities;

import org.testng.annotations.Test;
import skadistats.clarity.io.bitstream.BitStream;
import skadistats.clarity.protobuf.ByteString;

import java.util.BitSet;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertNotNull;

public class NonTransmittedSetsTest {

    private static final class BitWriter {
        private final byte[] buf = new byte[64];
        private int pos;

        void bits(int value, int n) {
            for (var i = 0; i < n; i++) {
                if (((value >> i) & 1) != 0) {
                    buf[pos >> 3] |= (byte) (1 << (pos & 7));
                }
                pos++;
            }
        }

        void ubitvar(int v) {
            if (v < 16) {
                bits(v, 6);
            } else if (v < 256) {
                bits((v & 15) | (1 << 4), 6);
                bits(v >> 4, 4);
            } else {
                bits((v & 15) | (2 << 4), 6);
                bits(v >> 4, 8);
            }
        }

        void record(int delta, boolean flag) {
            ubitvar(delta - 1);
            bits(flag ? 1 : 0, 1);
        }

        ByteString data() {
            return ByteString.copyFrom(buf, 0, (pos + 7) / 8 + 8);
        }
    }

    private static BitSet bitSet(int... idx) {
        var s = new BitSet();
        for (var i : idx) s.set(i);
        return s;
    }

    @Test
    public void decodesIndexDeltasAndFlags() {
        var w = new BitWriter();
        w.record(6, true);
        w.record(1, true);
        w.record(1, false);
        w.record(300, true);
        var set = new BitSet();
        NonTransmittedSets.applyRecords(BitStream.createBitStream(w.data()), 4, set);
        assertEquals(set, bitSet(5, 6, 307));
    }

    @Test
    public void deltaInheritsFromBaseAndAppliesDiff() {
        var sets = new NonTransmittedSets();
        var full = new BitWriter();
        full.record(6, true);
        full.record(4, true);
        assertEquals(sets.apply(10, false, 0, 2, full.data()), bitSet(5, 9));

        var delta = new BitWriter();
        delta.record(6, false);
        delta.record(5, true);
        assertEquals(sets.apply(12, true, 10, 2, delta.data()), bitSet(9, 10));
        assertEquals(sets.apply(14, true, 10, 0, new BitWriter().data()), bitSet(5, 9));
    }

    @Test
    public void missingBaseIsUnknownAndStoresNothing() {
        var sets = new NonTransmittedSets();
        var w = new BitWriter();
        w.record(3, true);
        assertNull(sets.apply(20, true, 18, 1, w.data()));
        assertNull(sets.apply(22, true, 20, 0, new BitWriter().data()));
    }

    @Test
    public void descendantsOfUnknownTickStayUnknownUntilFullPacket() {
        var sets = new NonTransmittedSets();
        var w = new BitWriter();
        w.record(3, true);
        assertNull(sets.apply(20, true, 18, 1, w.data()));
        assertNull(sets.apply(22, true, 20, 0, new BitWriter().data()));
        assertNull(sets.apply(24, true, 22, 0, new BitWriter().data()));
        assertEquals(sets.apply(26, false, 0, 1, w.data()), bitSet(2));
        assertEquals(sets.apply(28, true, 26, 0, new BitWriter().data()), bitSet(2));
    }

    @Test
    public void retainsLast64TicksRegardlessOfBaseOrder() {
        var sets = new NonTransmittedSets();
        var w = new BitWriter();
        w.record(2, true);
        sets.apply(10, false, 0, 1, w.data());
        for (var t = 11; t < 10 + 64; t++) {
            sets.apply(t, true, t - 1, 0, new BitWriter().data());
        }
        assertEquals(sets.apply(100, true, 10, 0, new BitWriter().data()), bitSet(1));
        assertNull(sets.apply(101, true, 10, 0, new BitWriter().data()));
        assertEquals(sets.apply(102, true, 11, 0, new BitWriter().data()), bitSet(1));
    }

    @Test
    public void retentionNeverEvictsTheTickJustStored() {
        var sets = new NonTransmittedSets();
        var w = new BitWriter();
        w.record(2, true);
        sets.apply(100, false, 0, 1, w.data());
        for (var t = 101; t < 100 + 64; t++) {
            sets.apply(t, true, t - 1, 0, new BitWriter().data());
        }
        assertEquals(sets.apply(50, true, 100, 0, new BitWriter().data()), bitSet(1));
        assertEquals(sets.apply(51, true, 50, 0, new BitWriter().data()), bitSet(1));
    }

    @Test
    public void storingAnExistingTickReplacesItsSet() {
        var sets = new NonTransmittedSets();
        var a = new BitWriter();
        a.record(2, true);
        var b = new BitWriter();
        b.record(5, true);
        sets.apply(10, false, 0, 1, a.data());
        assertEquals(sets.apply(10, false, 0, 1, b.data()), bitSet(4));
        assertEquals(sets.apply(12, true, 10, 0, new BitWriter().data()), bitSet(4));
    }

    @Test
    public void fullPacketDropsOlderSets() {
        var sets = new NonTransmittedSets();
        sets.apply(10, false, 0, 0, new BitWriter().data());
        sets.apply(20, false, 0, 0, new BitWriter().data());
        assertNull(sets.apply(22, true, 10, 0, new BitWriter().data()));
    }

    @Test
    public void clearDropsAllSets() {
        var sets = new NonTransmittedSets();
        assertNotNull(sets.apply(10, false, 0, 0, new BitWriter().data()));
        sets.clear();
        assertNull(sets.apply(12, true, 10, 0, new BitWriter().data()));
    }

    @Test
    public void decodesCapturedDeadlockMessage() {
        var data = ByteString.copyFrom(hex("6deca8041a45"));
        var bs = BitStream.createBitStream(data);
        var set = new BitSet();
        NonTransmittedSets.applyRecords(bs, 5, set);
        assertEquals(set, bitSet(2845, 2949));
        assertEquals(bs.pos(), 47);
        assertEquals(bs.len(), 48);
    }

    private static byte[] hex(String s) {
        var b = new byte[s.length() / 2];
        for (var i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        }
        return b;
    }

    @Test
    public void snapshotAndRestoreAreIndependentOfLiveState() {
        var sets = new NonTransmittedSets();
        var w = new BitWriter();
        w.record(3, true);
        sets.apply(10, false, 0, 1, w.data());
        var snapshot = sets.snapshot();

        var more = new BitWriter();
        more.record(2, true);
        assertEquals(sets.apply(12, true, 10, 1, more.data()), bitSet(1, 2));
        sets.restore(snapshot);
        assertNull(sets.apply(14, true, 12, 0, new BitWriter().data()));
        assertEquals(sets.apply(14, true, 10, 0, new BitWriter().data()), bitSet(2));

        assertEquals(snapshot.size(), 1);
        assertEquals(snapshot.get(10), bitSet(2));
        sets.restore(snapshot);
        sets.apply(16, true, 10, 1, more.data());
        assertEquals(snapshot.get(10), bitSet(2));
    }

}
