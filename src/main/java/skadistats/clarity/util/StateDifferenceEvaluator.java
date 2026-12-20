package skadistats.clarity.util;

import skadistats.clarity.model.FieldPath;
import skadistats.clarity.state.EntityState;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;

/**
 * Compares two states of the same entity class. Leaf fields that exist in only
 * one state are reported as added or deleted, leaf fields with a differing value
 * as changed. A vector whose length differs is reported as changed at its length
 * path, as the parser does when it applies a resize; a vector without a length
 * counts as empty. Vectors below an element or pointer the current state no
 * longer has are not reported, and never cause a deletion on their own.
 */
public abstract class StateDifferenceEvaluator {

    private final EntityState prevState;
    private final EntityState curState;

    public StateDifferenceEvaluator(EntityState prevState, EntityState curState) {
        this.prevState = prevState;
        this.curState = curState;
    }

    protected abstract void onPropertiesDeleted(List<FieldPath> fieldPaths);

    protected abstract void onPropertiesAdded(List<FieldPath> fieldPaths);

    protected abstract void onPropertyChanged(FieldPath fieldPath);

    public void work() {
        diffFields();
        diffVectorLengths();
    }

    private void diffFields() {
        var prev = new Cursor(prevState.fieldPathIterator());
        var cur = new Cursor(curState.fieldPathIterator());
        while (prev.fieldPath != null || cur.fieldPath != null) {
            var order = Cursor.compare(prev, cur);
            if (order == 0) {
                var fp = prev.fieldPath;
                if (!Objects.equals(
                        EntityState.getValueForFieldPath(prevState, fp),
                        EntityState.getValueForFieldPath(curState, fp)
                )) onPropertyChanged(fp);
                prev.advance();
                cur.advance();
            } else if (order > 0) {
                var akku = new ArrayList<FieldPath>();
                do {
                    akku.add(cur.fieldPath);
                    cur.advance();
                } while (Cursor.compare(prev, cur) > 0);
                onPropertiesAdded(akku);
            } else {
                var akku = new ArrayList<FieldPath>();
                do {
                    akku.add(prev.fieldPath);
                    prev.advance();
                } while (Cursor.compare(prev, cur) < 0);
                onPropertiesDeleted(akku);
            }
        }
    }

    private void diffVectorLengths() {
        var prev = new Cursor(prevState.vectorLengthPathIterator());
        var cur = new Cursor(curState.vectorLengthPathIterator());
        while (prev.fieldPath != null || cur.fieldPath != null) {
            var order = Cursor.compare(prev, cur);
            var fp = order > 0 ? cur.fieldPath : prev.fieldPath;
            if (order <= 0) prev.advance();
            if (order >= 0) cur.advance();
            if (order < 0 && EntityState.getValueForFieldPath(curState, fp) == null) continue;
            if (vectorLength(prevState, fp) != vectorLength(curState, fp)) onPropertyChanged(fp);
        }
    }

    private static int vectorLength(EntityState state, FieldPath fp) {
        return EntityState.getValueForFieldPath(state, fp) instanceof Integer length ? length : 0;
    }

    private static final class Cursor {

        private final Iterator<FieldPath> iterator;
        private FieldPath fieldPath;

        private Cursor(Iterator<FieldPath> iterator) {
            this.iterator = iterator;
            advance();
        }

        private void advance() {
            fieldPath = iterator.hasNext() ? iterator.next() : null;
        }

        /** Positive if {@code prev} is exhausted or sorts after {@code cur}, negative for the reverse. */
        private static int compare(Cursor prev, Cursor cur) {
            if (prev.fieldPath == null) return cur.fieldPath == null ? 0 : 1;
            if (cur.fieldPath == null) return -1;
            return FieldPathUtil.compare(prev.fieldPath, cur.fieldPath);
        }

    }

}
