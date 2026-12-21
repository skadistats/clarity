package skadistats.clarity.processor.modifiers;

import skadistats.clarity.event.InsertEvent;
import skadistats.clarity.event.Provides;
import skadistats.clarity.processor.reader.OnReset;
import skadistats.clarity.processor.reader.ResetPhase;
import skadistats.clarity.processor.runner.SnapshotSupport;
import skadistats.clarity.wire.shared.demo.proto.Demo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The active modifiers (buffs and debuffs) of the replay, built from the {@code "ActiveModifiers"} string table, with
 * lookups by serial number and by parent entity and the lifecycle events {@link OnModifierAdded},
 * {@link OnModifierChanged}, {@link OnModifierRenewed} and {@link OnModifierRemoved}.
 * <p>
 * The active modifiers are exactly the ACTIVE entries currently held in the slots of the table. A modifier stops
 * being active when its slot receives a REMOVED entry, another modifier or no data, or when the table is truncated.
 * Lifecycle changes are raised as {@link OnModifierAdded}, {@link OnModifierChanged} and
 * {@link OnModifierRemoved}; a pure renewal (only the time of last application differs) is raised as
 * {@link OnModifierRenewed} instead of {@link OnModifierChanged}, so a consumer that mirrors the state also has the
 * current time of last application.
 * <p>
 * During a seek no lifecycle event is raised between the start and the completion of the reset; at completion the
 * difference between the modifiers before and after the seek is raised: {@link OnModifierRemoved} first, then
 * {@link OnModifierChanged}, then {@link OnModifierRenewed}, then {@link OnModifierAdded}. A modifier counts as
 * changed if anything but its time of last application differs, and as renewed if only that time differs.
 * <p>
 * Available on Dota 2 (both engines) and Deadlock; on other engines (CS2, CS:GO) no emitter exists and a processor that needs it fails
 * during setup because no provider exists. Active when a processor declares {@link UsesModifiers} or listens to one
 * of the events.
 * <p>
 * Dota 2 modifiers carry a name from the {@code "ModifierNames"} string table. Deadlock has no such table:
 * {@link Modifier#getName()} is {@code null} and {@link Modifier#getTypeId()} holds the modifier subclass token.
 * <p>
 * Seeks: after a seek to a snapshot the state is exact. After a seek to a full packet it is approximate, because the
 * {@code "ActiveModifiers"} content stored in full packets runs a few hundred ticks ahead of the replay stream; modifiers
 * that start or end in that window are already reflected, and the stream then replays their entries.
 */
@Provides({OnModifierAdded.class, OnModifierChanged.class, OnModifierRenewed.class, OnModifierRemoved.class, UsesModifiers.class})
@ModifierEmitter
public class Modifiers implements SnapshotSupport {

    private Modifier[] bySlot = new Modifier[64];
    private final Map<Integer, Modifier> bySerial = new HashMap<>();
    private final Map<Integer, List<Modifier>> byParent = new HashMap<>();

    private boolean resetInProgress;
    private Map<Integer, Modifier> resetCapture;

    @InsertEvent
    private OnModifierAdded.Event evAdded;
    @InsertEvent
    private OnModifierChanged.Event evChanged;
    @InsertEvent
    private OnModifierRenewed.Event evRenewed;
    @InsertEvent
    private OnModifierRemoved.Event evRemoved;

    /**
     * @return a read-only view of all active modifiers; it reflects later changes, so copy it to keep the state of
     *         one point in time
     */
    public Collection<Modifier> getAll() {
        return Collections.unmodifiableCollection(bySerial.values());
    }

    /**
     * @param handle the handle of the entity
     * @return a copy of the current active modifiers whose parent is {@code handle}; empty if there are none
     */
    public List<Modifier> getByParent(int handle) {
        var list = byParent.get(handle);
        return list == null ? List.of() : List.copyOf(list);
    }

    /**
     * @param serial the serial number
     * @return the active modifier with that serial number, or {@code null} if there is none
     */
    public Modifier getBySerial(int serial) {
        return bySerial.get(serial);
    }

    /** Runtime hook: suppresses the lifecycle events during a seek and raises the net difference on completion. */
    @OnReset
    public void onReset(Demo.CDemoStringTables packet, ResetPhase phase) {
        switch (phase) {
            case START:
                resetInProgress = true;
                resetCapture = new HashMap<>(bySerial);
                break;
            case COMPLETE:
                resetInProgress = false;
                raiseDifference(resetCapture);
                resetCapture = null;
                break;
            default:
                break;
        }
    }

    private void raiseDifference(Map<Integer, Modifier> before) {
        for (var old : before.values()) {
            if (!bySerial.containsKey(old.getSerial())) {
                evRemoved.raise(old);
            }
        }
        for (var old : before.values()) {
            var current = bySerial.get(old.getSerial());
            if (current != null && !current.equalsIgnoringRenewal(old)) {
                evChanged.raise(old, current);
            }
        }
        for (var old : before.values()) {
            var current = bySerial.get(old.getSerial());
            if (current == null || !current.equalsIgnoringRenewal(old)) {
                continue;
            }
            if (renewalDiffers(old, current)) {
                evRenewed.raise(old, current);
            } else if (current != old) {
                replace(current, old);
            }
        }
        for (var current : bySerial.values()) {
            if (!before.containsKey(current.getSerial())) {
                evAdded.raise(current);
            }
        }
    }

    @Override
    public Object snapshot() {
        return copyOf(bySlot, bySerial, byParent);
    }

    /** Installs a copy of the snapshot, replacing what the table entries re-raised by the string table restore built. */
    @Override
    public void restore(Object snapshot) {
        var s = (State) snapshot;
        var copy = copyOf(s.bySlot, s.bySerial, s.byParent);
        bySlot = copy.bySlot;
        bySerial.clear();
        bySerial.putAll(copy.bySerial);
        byParent.clear();
        byParent.putAll(copy.byParent);
    }

    @Override
    public RestoreOrder restoreOrder() {
        return RestoreOrder.OTHER;
    }

    private record State(Modifier[] bySlot, Map<Integer, Modifier> bySerial, Map<Integer, List<Modifier>> byParent) {
    }

    private static State copyOf(Modifier[] bySlot, Map<Integer, Modifier> bySerial, Map<Integer, List<Modifier>> byParent) {
        var parents = new HashMap<Integer, List<Modifier>>();
        byParent.forEach((handle, list) -> parents.put(handle, new ArrayList<>(list)));
        return new State(bySlot.clone(), new HashMap<>(bySerial), parents);
    }

    Modifier getInSlot(int slot) {
        return slot < bySlot.length ? bySlot[slot] : null;
    }

    void put(Modifier modifier) {
        var slot = modifier.getSlot();
        var serial = modifier.getSerial();
        var occupant = getInSlot(slot);
        if (occupant != null && occupant.getSerial() == serial) {
            if (!occupant.equalsIgnoringRenewal(modifier)) {
                replace(occupant, modifier);
                raiseChanged(occupant, modifier);
            } else if (renewalDiffers(occupant, modifier)) {
                replace(occupant, modifier);
                raiseRenewed(occupant, modifier);
            }
            return;
        }
        if (occupant != null) {
            remove(occupant);
        }
        var moved = bySerial.get(serial);
        if (moved != null) {
            remove(moved);
        }
        if (slot >= bySlot.length) {
            bySlot = Arrays.copyOf(bySlot, Math.max(slot + 1, bySlot.length * 2));
        }
        bySlot[slot] = modifier;
        bySerial.put(serial, modifier);
        byParent.computeIfAbsent(modifier.getParent(), k -> new ArrayList<>()).add(modifier);
        if (occupant != null) {
            raiseRemoved(occupant);
        }
        if (moved != null) {
            raiseChanged(moved, modifier);
        } else {
            raiseAdded(modifier);
        }
    }

    void renew(Modifier modifier) {
        var old = bySlot[modifier.getSlot()];
        replace(old, modifier);
        raiseRenewed(old, modifier);
    }

    private static boolean renewalDiffers(Modifier a, Modifier b) {
        return Float.floatToRawIntBits(a.getLastAppliedTime()) != Float.floatToRawIntBits(b.getLastAppliedTime());
    }

    void clear(int slot) {
        var old = getInSlot(slot);
        if (old != null) {
            remove(old);
            raiseRemoved(old);
        }
    }

    void truncate(int slotCount) {
        var removed = new ArrayList<Modifier>();
        for (var slot = bySlot.length - 1; slot >= slotCount; slot--) {
            var old = bySlot[slot];
            if (old != null) {
                remove(old);
                removed.add(old);
            }
        }
        removed.forEach(this::raiseRemoved);
    }

    private void raiseAdded(Modifier modifier) {
        if (!resetInProgress) {
            evAdded.raise(modifier);
        }
    }

    private void raiseChanged(Modifier previous, Modifier current) {
        if (!resetInProgress) {
            evChanged.raise(previous, current);
        }
    }

    private void raiseRenewed(Modifier previous, Modifier current) {
        if (!resetInProgress && evRenewed.isListenedTo()) {
            evRenewed.raise(previous, current);
        }
    }

    private void raiseRemoved(Modifier modifier) {
        if (!resetInProgress) {
            evRemoved.raise(modifier);
        }
    }

    private void replace(Modifier old, Modifier modifier) {
        bySlot[modifier.getSlot()] = modifier;
        bySerial.put(modifier.getSerial(), modifier);
        var list = byParent.get(old.getParent());
        if (old.getParent() == modifier.getParent()) {
            list.set(list.indexOf(old), modifier);
        } else {
            removeFromParent(old);
            byParent.computeIfAbsent(modifier.getParent(), k -> new ArrayList<>()).add(modifier);
        }
    }

    private void remove(Modifier old) {
        bySlot[old.getSlot()] = null;
        bySerial.remove(old.getSerial());
        removeFromParent(old);
    }

    private void removeFromParent(Modifier old) {
        var list = byParent.get(old.getParent());
        list.remove(old);
        if (list.isEmpty()) {
            byParent.remove(old.getParent());
        }
    }

}
