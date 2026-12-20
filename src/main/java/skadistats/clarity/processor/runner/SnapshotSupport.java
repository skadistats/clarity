package skadistats.clarity.processor.runner;

/**
 * Implemented by processors that keep state across ticks, so that a runner can capture and reinstall it.
 *
 * <p>{@link #snapshot()} returns a copy owned by the caller that shares no mutable state with the processor.
 * {@link #restore(Object)} installs a copy of the given snapshot and never mutates it, so one snapshot can be
 * restored any number of times. Restore runs inside a seek and raises no events of its own, except where an
 * implementation documents otherwise.
 *
 * <p>String table restore raises neither {@code OnStringTableCreated} nor {@code OnStringTableClear}. Tables that
 * exist live under the same id and name keep their identity and get the snapshot's contents, tables created after
 * the snapshot are dropped, and the entry events of all restored entries are re-raised. A processor holding a string
 * table reference across a restore must look it up again afterwards, as {@code Entities} does.
 *
 * <p>Participants are restored in the order of their {@link #restoreOrder()}, see {@link Context#getSnapshotParticipants()}.
 */
public interface SnapshotSupport {

    /**
     * Restore groups in the order they are restored. Processors fed by events that a later group re-raises come
     * first, processors whose state must overwrite what those events touched come after them.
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
