package skadistats.clarity.state;

import skadistats.clarity.protobuf.ByteString;
import skadistats.clarity.model.StringTable;

import java.util.Arrays;

public class BaselineRegistry {

    private StringTable baselineTable;
    private final int entityCount;
    private final int classCount;
    private final int[] classBaselineIdx;
    private final EntityState[] baselineStateCache;
    private final int[] entityAlternateBaselineIdx;
    private final EntityState[] entityBaselineStateCache;
    private final int[] entityBaselineClassId;

    public BaselineRegistry(StringTable baselineTable, int entityCount) {
        this.baselineTable = baselineTable;

        this.entityCount = entityCount;
        this.classCount = baselineTable.getMaxEntries() != null ? baselineTable.getMaxEntries() : 4096;

        this.classBaselineIdx = new int[classCount];
        this.baselineStateCache = new EntityState[classCount];
        for (var i = 0; i < classCount; i++) {
            classBaselineIdx[i] = -1;
        }

        this.entityAlternateBaselineIdx = new int[entityCount];
        this.entityBaselineStateCache = new EntityState[2 * entityCount];
        this.entityBaselineClassId = new int[2 * entityCount];
        for (var i = 0; i < entityCount; i++) {
            this.entityAlternateBaselineIdx[i] = -1;
        }
    }

    public void clear() {
        for (var i = 0; i < classCount; i++) {
            baselineStateCache[i] = null;
        }
        for (var i = 0; i < entityCount; i++) {
            entityAlternateBaselineIdx[i] = -1;
        }
        clearEntityBaselines();
    }

    public void clearEntityBaselines() {
        Arrays.fill(entityBaselineStateCache, null);
    }

    public void clearEntityAlternateBaselineIndex(int entityIdx) {
        entityAlternateBaselineIdx[entityIdx] = -1;
    }

    public void updateClassBaselineIndex(int dtClassId, int baselineIdx) {
        classBaselineIdx[dtClassId] = baselineIdx;
    }

    public void updateEntityAlternateBaselineIndex(int entityIdx, int baselineIdx) {
        entityAlternateBaselineIdx[entityIdx] = baselineIdx;
    }

    public void markClassBaselineDirty(int baselineIdx) {
        baselineStateCache[baselineIdx] = null;
    }

    public ByteString getClassBaselineData(int baselineIdx) {
        return baselineTable.getValueByIndex(baselineIdx);
    }

    public int getClassBaselineIndex(int dtClassId, int entityIdx) {
        if (entityAlternateBaselineIdx[entityIdx] != -1) {
            return entityAlternateBaselineIdx[entityIdx];
        } else {
            return classBaselineIdx[dtClassId];
        }
    }

    public EntityState getClassBaselineState(int baselineIdx) {
        return baselineStateCache[baselineIdx];
    }

    public void setClassBaselineState(int baselineIdx, EntityState state) {
        baselineStateCache[baselineIdx] = state;
    }

    public EntityState getEntityBaselineState(int entityIdx, int baseline, int dtClassId) {
        // FIXME: not sure whether to ignore entity baselines when an alternate baseline is found
        // FIXME: do so for now, remove next line if entity baseline should be preferred
        if (entityAlternateBaselineIdx[entityIdx] != -1) return null;
        var slot = 2 * entityIdx + baseline;
        if (entityBaselineClassId[slot] != dtClassId) return null;
        return entityBaselineStateCache[slot];
    }

    public void updateEntityBaseline(int iFrom, int entityIdx, int dtClassId, EntityState state) {
        var slot = 2 * entityIdx + 1 - iFrom;
        entityBaselineStateCache[slot] = state;
        entityBaselineClassId[slot] = dtClassId;
    }

    public void switchEntityBaselines(int iFrom) {
        var iTo = 1 - iFrom;
        for (var j = 0; j < 2 * entityCount; j += 2) {
            entityBaselineStateCache[j + iTo] = entityBaselineStateCache[j + iFrom];
            entityBaselineClassId[j + iTo] = entityBaselineClassId[j + iFrom];
        }
    }

    public Snapshot snapshot() {
        return new Snapshot(
                classBaselineIdx.clone(),
                baselineStateCache.clone(),
                entityAlternateBaselineIdx.clone(),
                entityBaselineStateCache.clone(),
                entityBaselineClassId.clone()
        );
    }

    public void restore(Snapshot snapshot, StringTable baselineTable) {
        this.baselineTable = baselineTable;
        System.arraycopy(snapshot.classBaselineIdx, 0, classBaselineIdx, 0, classCount);
        System.arraycopy(snapshot.baselineStateCache, 0, baselineStateCache, 0, classCount);
        System.arraycopy(snapshot.entityAlternateBaselineIdx, 0, entityAlternateBaselineIdx, 0, entityCount);
        System.arraycopy(snapshot.entityBaselineStateCache, 0, entityBaselineStateCache, 0, 2 * entityCount);
        System.arraycopy(snapshot.entityBaselineClassId, 0, entityBaselineClassId, 0, 2 * entityCount);
    }

    /** Copy of the registry's arrays; the referenced baseline states are never mutated once stored. */
    public record Snapshot(
            int[] classBaselineIdx,
            EntityState[] baselineStateCache,
            int[] entityAlternateBaselineIdx,
            EntityState[] entityBaselineStateCache,
            int[] entityBaselineClassId
    ) {
    }

}
