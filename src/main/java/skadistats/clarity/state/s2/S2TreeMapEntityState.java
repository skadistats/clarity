package skadistats.clarity.state.s2;

import it.unimi.dsi.fastutil.objects.Object2IntAVLTreeMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectAVLTreeMap;
import skadistats.clarity.model.FieldPath;
import skadistats.clarity.model.s2.S2FieldPath;
import skadistats.clarity.model.s2.Serializer;
import skadistats.clarity.model.s2.field.FixedPointerField;
import skadistats.clarity.model.s2.field.PolymorphicPointerField;
import skadistats.clarity.model.s2.field.SerializerField;
import skadistats.clarity.model.s2.field.VectorField;
import skadistats.clarity.state.EntityState;
import skadistats.clarity.state.SparseStateDelta;
import skadistats.clarity.state.StateDelta;
import skadistats.clarity.state.StateMutation;

import java.util.Iterator;

public final class S2TreeMapEntityState extends S2EntityState {

    private final Object2ObjectAVLTreeMap<S2FieldPath, Object> state;
    private final Object2IntAVLTreeMap<S2FieldPath> vectorLengths;

    public S2TreeMapEntityState(SerializerField field, int pointerCount) {
        super(field, pointerCount);
        state = new Object2ObjectAVLTreeMap<>();
        vectorLengths = new Object2IntAVLTreeMap<>();
    }

    private S2TreeMapEntityState(S2TreeMapEntityState other) {
        super(other);
        state = other.state.clone();
        vectorLengths = other.vectorLengths.clone();
    }

    @Override
    @SuppressWarnings("unchecked")
    public Iterator<FieldPath> fieldPathIterator() {
        return (Iterator<FieldPath>) (Iterator<?>) state.keySet().iterator();
    }

    @Override
    @SuppressWarnings("unchecked")
    public Iterator<FieldPath> vectorLengthPathIterator() {
        return (Iterator<FieldPath>) (Iterator<?>) vectorLengths.keySet().iterator();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getValueForFieldPath(S2FieldPath fp) {
        return (T) getObject(fp);
    }

    @Override
    public EntityState copy() {
        return new S2TreeMapEntityState(this);
    }

    @Override
    public boolean write(S2FieldPath fp, Object decoded) {
        return switch (getFieldForFieldPath(fp)) {
            case PolymorphicPointerField ppf -> switchPointer(fp, ppf.getPointerId(), (Serializer) decoded);
            case FixedPointerField fpf       -> switchFixedPointer(fp, (Serializer) decoded);
            case VectorField vf              -> trimEntries(fp, decoded == null ? 0 : (Integer) decoded);
            default                          -> writeValue(fp, decoded);
        };
    }

    @Override
    public boolean applyMutation(S2FieldPath fp, StateMutation mutation) {
        return switch (mutation) {
            case StateMutation.WriteValue wv    -> writeValue(fp, wv.value());
            case StateMutation.ResizeVector rv  -> trimEntries(fp, rv.count());
            case StateMutation.SwitchPolymorphicPointer sp -> switchPointer(fp, sp.pointerId(), sp.newSerializer());
            case StateMutation.SwitchFixedPointer sfp -> switchFixedPointer(fp, sfp.serializer());
        };
    }

    private boolean writeValue(S2FieldPath fp, Object value) {
        if (value != null) {
            return state.put(fp, value) == null;
        }
        return state.remove(fp) != null;
    }

    private boolean switchPointer(S2FieldPath fp, int pointerId, Serializer newSerializer) {
        var currentSerializer = pointerSerializers[pointerId];
        if (currentSerializer == newSerializer) return false;
        var cleared = clearSubEntries(fp);
        pointerSerializers[pointerId] = newSerializer;
        return cleared;
    }

    private boolean switchFixedPointer(S2FieldPath fp, Serializer newSerializer) {
        if (newSerializer != null) return false;
        return clearSubEntries(fp);
    }

    private boolean trimEntries(S2FieldPath fp, int count) {
        var from = fp.childAt(count);
        var to = fp.upperBoundForSubtreeAt(fp.last());
        vectorLengths.subMap(from, to).clear();
        if (count != 0 || vectorLengths.containsKey(fp)) vectorLengths.put(fp, count);
        var sub = state.subMap(from, to);
        if (!sub.isEmpty()) {
            sub.clear();
            return true;
        }
        return false;
    }

    private boolean clearSubEntries(S2FieldPath fp) {
        var to = fp.upperBoundForSubtreeAt(fp.last());
        vectorLengths.subMap(fp, to).clear();
        var sub = state.subMap(fp, to);
        if (!sub.isEmpty()) {
            sub.clear();
            return true;
        }
        return false;
    }

    @Override
    public int getInt(S2FieldPath fp) {
        Object v = state.get(fp);
        return v instanceof Integer i ? i : vectorLengths.getInt(fp);
    }

    @Override
    public long getLong(S2FieldPath fp) {
        Object v = state.get(fp);
        return v instanceof Long l ? l : 0L;
    }

    @Override
    public float getFloat(S2FieldPath fp) {
        Object v = state.get(fp);
        return v instanceof Float f ? f : 0.0f;
    }

    @Override
    public Object getObject(S2FieldPath fp) {
        var v = state.get(fp);
        if (v != null) return v;
        if (vectorLengths.containsKey(fp)) return vectorLengths.getInt(fp);
        return switch (getFieldForFieldPath(fp)) {
            case VectorField vf              -> hasLiveParent(fp) ? (Object) 0 : null;
            case PolymorphicPointerField ppf -> pointerSerializers[ppf.getPointerId()];
            case FixedPointerField fpf       -> hasSubEntries(fp) ? fpf.getSerializer() : null;
            case null, default               -> null;
        };
    }

    private boolean hasSubEntries(S2FieldPath fp) {
        var to = fp.upperBoundForSubtreeAt(fp.last());
        return !state.subMap(fp, to).isEmpty() || !vectorLengths.subMap(fp, to).isEmpty();
    }

    private boolean hasLiveParent(S2FieldPath fp) {
        var last = fp.last();
        if (last == 0) return true;
        var parentIndices = new int[last];
        for (var i = 0; i < last; i++) parentIndices[i] = fp.get(i);
        var parent = S2FieldPath.of(parentIndices);
        var to = parent.upperBoundForSubtreeAt(last - 1);
        return !state.subMap(parent, to).isEmpty() || !vectorLengths.subMap(parent, to).isEmpty();
    }

    @Override
    public StateDelta captureChanged(S2FieldPath[] fps, int num) {
        var delta = new SparseStateDelta(num, true);
        for (var i = 0; i < num; i++) {
            var fp = fps[i];
            Object v = getObject(fp);
            if (v == null) delta.putEmpty(i, fp);
            else delta.putObject(i, fp, v);
        }
        return delta;
    }

    @Override
    public void applyFrom(StateDelta delta, S2FieldPath fp) {
        if (!(delta instanceof SparseStateDelta sd)) {
            throw new IllegalArgumentException("applyFrom requires a SparseStateDelta");
        }
        var i = sd.indexOf(fp);
        if (i < 0) return;
        applySlot(sd, i, fp);
    }

    @Override
    public void applyAll(StateDelta delta) {
        if (!(delta instanceof SparseStateDelta sd)) {
            throw new IllegalArgumentException("applyAll requires a SparseStateDelta");
        }
        var fields = sd.fields();
        for (var i = 0; i < fields.length; i++) {
            var fp = fields[i];
            if (fp == null) continue;
            applySlot(sd, i, (S2FieldPath) fp);
        }
    }

    private void applySlot(SparseStateDelta sd, int i, S2FieldPath fp) {
        write(fp, deltaSlotAsObject(sd, i));
    }

    private static Object deltaSlotAsObject(SparseStateDelta sd, int i) {
        return switch (sd.tagAt(i)) {
            case SparseStateDelta.TAG_OBJECT -> sd.objAt(i);
            case SparseStateDelta.TAG_INT    -> Integer.valueOf((int) sd.primAt(i));
            case SparseStateDelta.TAG_LONG   -> Long.valueOf(sd.primAt(i));
            case SparseStateDelta.TAG_FLOAT  -> Float.valueOf(Float.intBitsToFloat((int) sd.primAt(i)));
            default -> null;
        };
    }

}
