package skadistats.clarity.state.s2;

import skadistats.clarity.model.s2.Field;
import skadistats.clarity.model.s2.FieldType;
import skadistats.clarity.model.s2.S2FieldPath;
import skadistats.clarity.model.s2.Serializer;
import skadistats.clarity.model.s2.field.PolymorphicPointerField;
import skadistats.clarity.model.s2.field.SerializerField;
import skadistats.clarity.state.EntityState;
import skadistats.clarity.state.StateDelta;
import skadistats.clarity.state.StateMutation;

import java.util.BitSet;

public abstract sealed class S2EntityState implements EntityState
        permits S2FlatEntityState, S2NestedArrayEntityState, S2TreeMapEntityState {

    protected final SerializerField rootField;
    protected Serializer[] pointerSerializers;

    protected S2EntityState(SerializerField rootField, int pointerCount) {
        this.rootField = rootField;
        this.pointerSerializers = new Serializer[pointerCount];
    }

    protected S2EntityState(S2EntityState other) {
        this.rootField = other.rootField;
        this.pointerSerializers = other.pointerSerializers.clone();
    }

    public SerializerField getRootField() {
        return rootField;
    }

    public Serializer getPointerSerializer(int pointerId) {
        return pointerSerializers[pointerId];
    }

    public int getPointerCount() {
        return pointerSerializers.length;
    }

    public Field getFieldForFieldPath(S2FieldPath fp) {
        Field f = rootField;
        for (int i = 0; i <= fp.last(); i++) {
            f = f.getChild(this, fp.get(i));
            if (f == null) return null;
        }
        return f;
    }

    /** The ids of the pointers that select a different serializer in {@code other}, or null if none does. */
    public BitSet pointersDifferingFrom(S2EntityState other) {
        BitSet differing = null;
        for (var i = 0; i < pointerSerializers.length; i++) {
            if (pointerSerializers[i] == other.pointerSerializers[i]) continue;
            if (differing == null) differing = new BitSet();
            differing.set(i);
        }
        return differing;
    }

    public boolean passesThroughPointer(S2FieldPath fp, BitSet pointerIds) {
        Field f = rootField;
        for (int i = 0; i <= fp.last(); i++) {
            if (f instanceof PolymorphicPointerField ppf && pointerIds.get(ppf.getPointerId())) return true;
            f = f.getChild(this, fp.get(i));
            if (f == null) return false;
        }
        return false;
    }

    public String getNameForFieldPath(S2FieldPath fp) {
        var sb = new StringBuilder();

        Field currentField = rootField;
        var i = 0;
        var last = fp.last();
        while (true) {
            var idx = fp.get(i);
            var segment = currentField.getChildNameSegment(this, idx);
            if (segment == null) return null;
            if (i != 0) sb.append('.');
            sb.append(segment);
            if (i == last) return sb.toString();
            currentField = currentField.getChild(this, idx);
            i++;
        }
    }

    public S2FieldPath getFieldPathForName(String fieldName) {
        var fp = S2FieldPath.newBuilder();

        Field currentField = rootField;
        var search = fieldName;
        while (true) {
            var dotIdx = search.indexOf('.');
            var last = (dotIdx == -1);
            var segment = last ? search : search.substring(0, dotIdx);
            var fieldIdx = currentField.getChildIndex(this, segment);
            if (fieldIdx == null) return null;
            fp.cur(fieldIdx);
            if (last) return fp.snapshot();
            fp.down();
            currentField = currentField.getChild(this, fieldIdx);
            search = search.substring(segment.length() + 1);
        }
    }

    public FieldType getTypeForFieldPath(S2FieldPath fp) {
        var f = getFieldForFieldPath(fp);
        return f != null ? f.getType() : null;
    }

    public abstract <T> T getValueForFieldPath(S2FieldPath fp);

    public abstract boolean write(S2FieldPath fp, Object decoded);

    public abstract boolean applyMutation(S2FieldPath fp, StateMutation mutation);

    public abstract int getInt(S2FieldPath fp);

    public abstract long getLong(S2FieldPath fp);

    public abstract float getFloat(S2FieldPath fp);

    public abstract Object getObject(S2FieldPath fp);

    public abstract StateDelta captureChanged(S2FieldPath[] fps, int num);

    public abstract void applyFrom(StateDelta delta, S2FieldPath fp);

    public abstract void applyAll(StateDelta delta);

}
