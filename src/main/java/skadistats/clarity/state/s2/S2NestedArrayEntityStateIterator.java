package skadistats.clarity.state.s2;

import skadistats.clarity.model.FieldPath;
import skadistats.clarity.model.s2.Field;
import skadistats.clarity.model.s2.S2FieldPath;
import skadistats.clarity.model.s2.S2FieldPathBuilder;
import skadistats.clarity.model.s2.field.VectorField;
import skadistats.clarity.state.s2.S2NestedArrayEntityState.Entry;

import java.util.Iterator;
import java.util.NoSuchElementException;

class S2NestedArrayEntityStateIterator implements Iterator<FieldPath> {

    private final Entry[] entry = new Entry[S2FieldPath.MAX_DEPTH];
    private final S2FieldPathBuilder fp = S2FieldPath.newBuilder();
    private final Field[] field;
    private final S2EntityState state;
    private S2FieldPath next;

    /**
     * Without a {@code state}, iterates the leaf field paths. With one, iterates the
     * paths of the vectors that have a length instead; {@code rootField} is the field
     * the root entry belongs to.
     */
    public S2NestedArrayEntityStateIterator(S2EntityState state, Entry rootEntry, Field rootField) {
        this.state = state;
        this.field = state == null ? null : new Field[S2FieldPath.MAX_DEPTH];
        entry[0] = rootEntry;
        if (field != null) field[0] = rootField;
        fp.inc(1);
        next = advance();
    }

    private S2FieldPath advance() {
        while (true) {
            var last = fp.last();
            var e = entry[last];
            var idx = fp.get(last);
            if (e.length() <= idx) {
                if (last == 0) {
                    return null;
                }
                fp.up(1);
                fp.inc(1);
                continue;
            }
            if (!e.has(idx)) {
                fp.inc(1);
                continue;
            }
            if (e.isSub(idx)) {
                entry[last + 1] = (Entry) e.sub(idx);
                if (field != null) {
                    var child = field[last].getChild(state, idx);
                    field[last + 1] = child;
                    if (child instanceof VectorField) {
                        var result = fp.snapshot();
                        fp.down();
                        return result;
                    }
                }
                fp.down();
                continue;
            }
            if (field != null) {
                fp.inc(1);
                continue;
            }
            var result = fp.snapshot();
            fp.inc(1);
            return result;
        }
    }

    @Override
    public boolean hasNext() {
        return next != null;
    }

    @Override
    public S2FieldPath next() {
        if (next == null) {
            throw new NoSuchElementException();
        }
        var result = next;
        next = advance();
        return result;
    }

}
