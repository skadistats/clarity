package skadistats.clarity.processor.entities;

import it.unimi.dsi.fastutil.ints.Int2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectSortedMap;
import skadistats.clarity.io.bitstream.BitStream;
import skadistats.clarity.protobuf.ByteString;

import java.util.ArrayDeque;
import java.util.BitSet;

/** Per-tick sets of entity indices that exist without having been transmitted, as carried by CSVCMsg_PacketEntities.non_transmitted_entities. */
final class NonTransmittedSets {

    private static final int RETAINED_TICKS = 64;

    private final Int2ObjectSortedMap<BitSet> sets = new Int2ObjectAVLTreeMap<>();
    private final ArrayDeque<BitSet> spare = new ArrayDeque<>();

    /**
     * Stores the set of the given tick, derived from the set of its base tick (empty for a non-delta message).
     * A tick whose base set is unknown is unknown itself and stores nothing, so all its descendants are unknown
     * until a non-delta message starts a fresh set.
     *
     * @return the stored set, or null if the set of this tick is unknown
     */
    BitSet apply(int tick, boolean isDelta, int deltaFrom, int headerCount, ByteString data) {
        BitSet set;
        if (isDelta) {
            var base = sets.get(deltaFrom);
            if (base == null) {
                return null;
            }
            set = acquire();
            set.or(base);
        } else {
            release(sets.headMap(tick));
            set = acquire();
        }
        applyRecords(BitStream.createBitStream(data), headerCount, set);
        var replaced = sets.remove(tick);
        if (replaced != null) {
            spare.push(replaced);
        }
        while (sets.size() >= RETAINED_TICKS) {
            spare.push(sets.remove(sets.firstIntKey()));
        }
        sets.put(tick, set);
        return set;
    }

    void clear() {
        release(sets);
    }

    Int2ObjectSortedMap<BitSet> snapshot() {
        Int2ObjectSortedMap<BitSet> copy = new Int2ObjectAVLTreeMap<>();
        for (var e : sets.int2ObjectEntrySet()) {
            copy.put(e.getIntKey(), (BitSet) e.getValue().clone());
        }
        return copy;
    }

    void restore(Int2ObjectSortedMap<BitSet> snapshot) {
        release(sets);
        for (var e : snapshot.int2ObjectEntrySet()) {
            var set = acquire();
            set.or(e.getValue());
            sets.put(e.getIntKey(), set);
        }
    }

    private BitSet acquire() {
        var set = spare.poll();
        if (set == null) {
            return new BitSet();
        }
        set.clear();
        return set;
    }

    private void release(Int2ObjectSortedMap<BitSet> map) {
        spare.addAll(map.values());
        map.clear();
    }

    static void applyRecords(BitStream bs, int headerCount, BitSet set) {
        var idx = -1;
        for (var i = 0; i < headerCount; i++) {
            idx += bs.readUBitVar() + 1;
            set.set(idx, bs.readBitFlag());
        }
    }

}
