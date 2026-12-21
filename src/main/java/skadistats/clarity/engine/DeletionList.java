package skadistats.clarity.engine;

import skadistats.clarity.io.bitstream.BitStream;

/**
 * The two formats of the entity deletion list that follows the updates of a delta packet entities message.
 */
public final class DeletionList {

    private DeletionList() {
    }

    /**
     * A count followed by delta-coded entity indices, used by all engines except Dota S1.
     */
    public static int readCounted(BitStream bs, int[] deletions) {
        var n = bs.readUBitVar();
        var idx = -1;
        for (var i = 0; i < n; i++) {
            idx += bs.readUBitVar();
            deletions[i] = idx;
        }
        return n;
    }

    /**
     * A list of entity indices, each preceded by a set flag bit and terminated by a cleared one, used by Dota S1.
     */
    public static int readFlagged(BitStream bs, int indexBits, int[] deletions) {
        var n = 0;
        while (bs.readBitFlag()) {
            deletions[n++] = bs.readUBitInt(indexBits);
        }
        return n;
    }

}
