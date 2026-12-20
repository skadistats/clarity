## Context

See proposal.md for motivation and specs/seek-snapshots/spec.md for the required behaviour.

Today a seek in `ControllableRunner` is a fixed step list run through `InputSourceProcessor`: reset START (entities capture a capsule of the pre-seek state), CLEAR (entities, baselines and string tables emptied), ACCUMULATE (string tables from `CDemoStringTables` / full packets), APPLY (string tables applied, entry events re-raised, then the last full packet's entities applied), forward replay to the target with `resetInProgress`, and COMPLETE (entities diff the capsule against the new state and raise created/deleted/entered/left/updated events). Only `Entities` and the string table emitters take part. `Resources` and `PlayerInfo` keep state across ticks but are not reset. Full packets are found through an index of packet positions filled during playback and by a forward header scan that stops after `getExpectedFullPacketInterval() + 100` ticks.

Measurements behind this design (dev tools in clarity-examples, throwaway probes in the session scratchpad):
- `dev/seekcheck` on 7 replays with full packets: recent Dota exact; old Dota misses inactive entities; CS2 and Deadlock full packets omit fields (decoded cleanly, the fields are simply not in the packet) and Deadlock's omit inactive entities (listed only in `non_transmitted_entities`).
- One full copy of the `FLAT` entity state: CS2 ~0.5 MB, Dota ~1.2 MB, Deadlock ~3 MB, CS:GO ~0.36 MB.
- A full linear pass with entities: Dota ~1 s, CS2 ~2.5 s, Deadlock ~6–8 s.

## Goals / Non-Goals

**Goals:**
- Exact seeks on every engine in snapshot mode, verified by `dev/seekcheck`.
- Keep the fast full-packet jump (e.g. straight to the end of the game, as the `matchend` example does) as the default mode.
- Seek result quality depends only on the configured mode, never on which starting point happened to be closest.
- One seek pipeline with interchangeable starting points, not a second path beside the reset machinery.

**Non-Goals:**
- Making full packets themselves exact (the data is not in them).
- Persisting snapshots to disk or sharing them between runners.
- Snapshots for `SimpleRunner` (it never seeks).
- Background playthrough that fills snapshots ahead of the user (possible follow-up, see Open Questions).
- Reconcile deletes from `non_transmitted_entities` (separate change; it fixes linear playback, not seeking).

## Decisions

### Seek = capture, establish starting point, replay, diff
The existing START and COMPLETE phases already do the parts every seek needs: capture the pre-seek entity state and, at the end, emit the difference as events. The middle part becomes a choice of starting point:
- **snapshot**: restore all processor state and the reader position from a snapshot;
- **full packet**: today's CLEAR, ACCUMULATE, APPLY with the full packet's string tables and entities;
- **replay start**: CLEAR, then read from the beginning of the replay data;
- **current state**: nothing to do (forward seek).

Then forward replay with `resetInProgress`, then COMPLETE. Alternative considered: a separate snapshot seek path beside the reset steps. Rejected: two paths with duplicated capture/diff logic, and the user's rule is to restructure rather than add a parallel path.

### Processor contract: an interface, not a generated event
Processors with cross-tick state implement a small interface (working name `SnapshotSupport`): `Object snapshot()` returns an immutable or privately owned copy, `void restore(Object)` installs it. The runner collects implementing processors from the context once. Restore copies again, so a snapshot can be restored any number of times (spec: restoring does not affect retained snapshots). Alternative considered: annotation-driven events like `@OnReset`. Rejected: events have no return values, and the generated dispatch is built for many listeners per event, not for one owner per state.

### What each processor snapshots
- `Entities`: per index the plain values uid, existent, active, spawn group handle and a deep copy of the `EntityState` (this is today's `ClientFrame.Capsule` plus existent and spawn group handle; the capsule is extended and reused, not duplicated). Never references to mutable `Entity` objects. `EntityRegistry` is an identity cache (uid → `Entity`, never shrinks, uid stable for an entity's life) and is NOT rolled back: restore looks up each snapshot uid in the registry and writes state, existent, active and spawn group handle back into that same `Entity`, then rebuilds the frame. This keeps object identity across seeks, so the COMPLETE diff sees unchanged entities as updates, and deleted entities are still found by uid. Further: `BaselineRegistry` (array clones of references: stored baseline states are copies on write and never mutated afterwards; class baseline index and cache arrays included), `deferredMessages` (immutable protobuf messages, map copy), `skippedClass`, `serverTick`, `entitiesServerTick`, the per-tick non-transmitted sets and the inactive-entity bitset from `reconcile-non-transmitted`. `queuedUpdates` is empty at tick end. `resetInProgress` and `resetCapsule` are seek-control state: never captured, never touched by restore.
- String tables: entry names and values per table (values are immutable `ByteString`s). After restore the emitter re-raises entry events for all entries, as APPLY does today.
- `PlayerInfo`: cleared before string tables are restored (it implements the contract with an empty snapshot and a restore that clears), so the re-raised `userinfo` events rebuild it and removed entries disappear. `Modifiers` is stateless.
- `Resources`: copies of its maps (`dirs`, `exts`, manifests, resource handles).
- Build-once state (DT classes, serializers, field readers, game event descriptors, `TempEntities` field reader) is not snapshotted and must survive any seek.
- `CombatLog` buffers only within a tick; nothing to snapshot.

### Restore order
Processors are restored in a fixed order: processors fed by string table events first cleared (`PlayerInfo`), then string tables (re-raising entry events, which also update `BaselineRegistry`'s class baseline indexes and dirty marks), then `Entities` last, so its restored `BaselineRegistry` overwrites whatever the re-raised events touched, then `Resources`. The order is declared by the contract (e.g. a phase or priority per implementation), not by registration order.

### Replay start is the first snapshot
In snapshot mode the runner always takes a snapshot at the end of tick 0. Processors without a CLEAR hook (`Resources`, `PlayerInfo`, ...) would otherwise keep later state when a seek starts "from the replay start". With the tick-0 snapshot, snapshot mode has exactly two starting points: a snapshot or the current state.

### Snapshot also stores the reader position
A snapshot is taken at tick end and stores the source offset of the next packet, the tick, and the loop controller state that matters for resuming (`syncTickSeen`), so restore can continue reading exactly where the snapshot was taken. The implementation must establish whether loop control runs before or after the next packet's header is read, so the stored offset is the start of the next packet.

### Seek mode is fixed per runner, no mixing
The mode (full packet, or snapshot with interval) is set before the runner starts and never changes. Full packet mode uses full packets, the replay start or the current state; snapshot mode uses snapshots, the replay start or the current state. Alternative considered: a "nearest" policy that picks whichever starting point is closest, snapshot or full packet. Rejected: the caller could not tell whether a given seek result is exact, because it would depend on which starting point happened to be nearer. Fixing the mode also removes the need for a lineage flag: in snapshot mode every state descends from the replay start or a snapshot through forward playback, so every snapshot is exact by construction.

### When snapshots are taken
In snapshot mode, at tick end during forward playback (normal or seek replay), when the tick is at least one interval past the latest retained snapshot at or before it. Snapshots are kept in a sorted map by tick; there is no eviction.

### Starting-point choice
Within the configured mode the latest starting point at or before the target wins; the current state counts when the target is ahead of it.

### Full-packet index scan runs to the target
The forward header scan stops only at the target tick. `getExpectedFullPacketInterval()` is removed from `EngineType` and its implementations. The scan reads packet headers and skips payloads, so scanning to the target is cheap even in replays without full packets. Alternative considered: per-engine interval values (3840 for CS2/Deadlock). Rejected: breaks again whenever Valve changes the spacing and may differ between replay versions of one game.

## Risks / Trade-offs

- [A processor keeps state without implementing the snapshot contract] → exact seeks silently differ. Mitigation: `dev/seekcheck` in snapshot mode on Dota, CS2, Deadlock and CS:GO as acceptance; document the contract for library users who write their own stateful processors.
- [Memory grows with replay length and is never evicted] → ~20–110 MB per replay at one snapshot per game minute. Mitigation: off by default, interval chosen by the caller; eviction can be added later without changing the specs.
- [Copy cost at snapshot ticks] → a few milliseconds per snapshot (MB-sized array clones), once per interval.
- [Snapshot references values the live state later replaces] → retained memory a bit above the measured copy size. Accepted.
- [First snapshot-mode seek far into unplayed territory] → plays forward once, up to the measured 1–8 s per replay. Accepted; callers that need the fast jump use full packet mode.
- [Reconcile deletes not implemented yet] → on Deadlock, linear playback (and so snapshot-mode seeks) keep ~63 entities the client deletes. Fixed by the separate reconcile change; snapshot-mode seeks match linear playback either way.

## Migration Plan

Additive for callers: the default mode is full packet, which behaves as before (plus the scan fix). `getExpectedFullPacketInterval()` disappears from `EngineType`; only clarity's own engine types implement it. clarity-examples (`seek`, `matchend`, `dev/seekcheck`) and clarity-analyzer are checked against the new API; `dev/seekcheck` gains an option for the seek mode and interval.

## Open Questions

- Background playthrough after the runner starts, to fill snapshots ahead of the user. Deferred until there is a caller that wants it.
