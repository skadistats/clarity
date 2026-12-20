package skadistats.clarity.processor.runner;

/**
 * Implemented by processors that keep state across ticks, so that a {@link ControllableRunner} in snapshot seek mode
 * ({@link ControllableRunner#withSnapshotSeek(int)}) can capture and reinstall it. Clarity's own stateful processors
 * ({@code Entities}, the string tables, {@code Resources}, {@code PlayerInfo}) implement it; a custom processor that
 * keeps state across ticks has to implement it too, or a snapshot seek leaves its state as it was before the seek.
 *
 * <p><b>When it is called.</b> The runner calls {@link #snapshot()} on all implementing processors on the runner
 * thread at the end of a tick. In normal forward playback that is after the {@code OnTickEnd} listeners have run; during
 * the forward replay of a seek no {@code OnTickStart} or {@code OnTickEnd} is raised for the replayed ticks, so a
 * participant's snapshot must not depend on those events. The runner calls {@link #restore(Object)} on the runner
 * thread while it processes a seek, under the lock that synchronizes it with the controlling thread. Both
 * are called only by a runner in snapshot seek mode. Participants are all processors of the runner's context, whether
 * passed to {@code runWith} or instantiated by the runner for the events and services the listeners use.
 *
 * <p><b>Independence.</b> {@link #snapshot()} returns a copy owned by the caller that shares no mutable state with the
 * processor, either by deep copy or by sharing only immutable objects. The processor keeps mutating its live state
 * after the call, and the snapshot is kept for the lifetime of the runner, so it must not change. {@link #restore(Object)}
 * installs a copy of the given snapshot and never mutates it, so one snapshot can be restored any number of times.
 *
 * <p><b>Order.</b> Participants are restored in the order of their {@link #restoreOrder()} group: string tables,
 * then entities, then all others. Within a group the order is unspecified. A processor must not rely on the state of
 * another processor in its own group during {@code restore}.
 *
 * <p><b>Events.</b> Restore raises no events of its own, except where an implementation documents otherwise. String
 * table restore raises neither {@code OnStringTableCreated} nor {@code OnStringTableClear}: tables that exist live
 * under the same id and name keep their identity and get the snapshot's contents, tables created after the snapshot
 * are dropped. A processor holding a string table reference across a restore must look it up again afterwards, as
 * {@code Entities} does. String table restore does raise {@code OnStringTableEntry} for all entries of all restored
 * tables, as a full table reset does; a processor fed by those events (like {@code PlayerInfo}) is restored in a later
 * group so its restore sees their effect.
 *
 * <p><b>Reset phases.</b> Around a restore the runner raises the {@code @OnReset} phases {@code START} before and
 * {@code COMPLETE} after the replay to the target tick. {@code CLEAR}, {@code ACCUMULATE} and {@code APPLY} are
 * raised only by full packet seeks and are not raised here, so state that a processor rebuilds in those phases is
 * restored through this interface instead.
 *
 * <p><b>Processors without this interface</b> keep whatever state they have when a snapshot seek happens: after a
 * backward seek that is the state of the tick the runner was at before the seek, and the ticks replayed to the target
 * are processed on top of it. Such a processor is exact only if it keeps no state across ticks or rebuilds it from
 * restored state; otherwise its state differs from linear playback.
 */
public interface SnapshotSupport {

    /**
     * Restore groups in the order they are restored: string tables, then entities, then all others. Processors fed
     * by events that the string table restore re-raises (like {@code PlayerInfo}) are in {@link #OTHER}, so their
     * restore sees the effect of those events.
     */
    enum RestoreOrder {
        STRING_TABLES,
        ENTITIES,
        OTHER
    }

    /**
     * @return a copy of the processor's cross-tick state, owned by the caller
     */
    Object snapshot();

    /**
     * Installs a copy of the given snapshot; the snapshot itself stays unchanged.
     *
     * @param snapshot an object returned by {@link #snapshot()} of this processor
     */
    void restore(Object snapshot);

    /**
     * @return the group this processor is restored in; processors of one group are restored in unspecified order
     */
    RestoreOrder restoreOrder();

}
