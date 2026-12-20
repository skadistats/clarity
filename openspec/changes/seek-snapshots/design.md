## Context

See proposal.md for motivation and specs/seek-snapshots/spec.md for the required behaviour.

Today a seek in `ControllableRunner` is a fixed step list run through `InputSourceProcessor`: reset START (entities capture a capsule of the pre-seek state), CLEAR (entities, baselines and string tables emptied), ACCUMULATE (string tables from `CDemoStringTables` / full packets), APPLY (string tables applied, entry events re-raised, then the last full packet's entities applied), forward replay to the target with `resetInProgress`, and COMPLETE (entities diff the capsule against the new state and raise created/deleted/entered/left/updated events). Only `Entities` and the string table emitters take part. `Resources` and `PlayerInfo` keep state across ticks but are not reset. Full packets are found through an index of packet positions filled during playback and by a forward header scan that stops after `getExpectedFullPacketInterval() + 100` ticks.

Measurements behind this design (dev tools in clarity-examples, throwaway probes in the session scratchpad):
- `dev/seekcheck` on 7 replays with full packets: recent Dota exact; old Dota misses inactive entities; CS2 and Deadlock full packets omit fields (decoded cleanly, the fields are simply not in the packet) and Deadlock's omit inactive entities (listed only in `non_transmitted_entities`).
- Seek-snapshot measurements: see "Measurements" below. They replace the earlier size estimates (one copy of the `FLAT` entity state, CS2 ~0.5 MB, Dota ~1.2 MB, Deadlock ~3 MB, CS:GO ~0.36 MB; a linear pass of 1 s / 2.5 s / 6–8 s), which were too low for sizes and too high for times.

## Measurements

Task 5.3. Probe: entities, all string tables, `Resources` (Dota, CS2, Deadlock) and `PlayerInfo` (CS:GO, CS2) attached to a `ControllableRunner`; Java 21, 32 cores, machine load average 7–12 during the runs, so absolute times carry noise of a few percent (repetitions agree within ~5 %). Replays: Dota `normal/1560289528` (old, 93236 ticks), Dota `357/9131342954_1239945636` (80806 ticks), CS2 `350/3dmax-vs-falcons-m1-anubis` (154797 ticks), Deadlock `351/74696322` (132716 ticks), CS:GO `s1/faceit/faceit-test-1` (23057 ticks, short).

**Memory per snapshot.** Played to the end in snapshot mode with SerialGC, then the participant states of all snapshots were dropped one participant at a time with a full GC in between, so each figure is the retained size unique to the snapshots (objects shared with the live state are not counted). MB per snapshot, interval 1800; the total is for the whole replay.

| Replay | Entities | String tables | Resources | Total / snapshot | Snapshots | Total, 600 | Total, 1800 | Total, 5000 |
|---|---|---|---|---|---|---|---|---|
| Dota (old) | 1.68 | 0.09 | 0.17 | 1.94 | 52 | 303 MB | 101 MB | 36 MB |
| Dota (357) | 1.88 | 0.23 | 0.35 | 2.46 | 45 | 334 MB | 111 MB | 41 MB |
| CS2 | 1.17 | 0.01 | 0.03 | 1.21 | 86 | 312 MB | 104 MB | 37 MB |
| Deadlock | 3.55 | 0.08 | 0.04 | 3.67 | 74 | 820 MB | 272 MB | 98 MB |
| CS:GO | 0.53 | 0.11 | - | 0.64 | 13 | 23 MB | 8 MB | 4 MB |

`PlayerInfo` is below 0.01 MB per snapshot. Per-snapshot size is the same at all three intervals within 3 %, apart from CS:GO (13 or fewer snapshots, the first is the small tick 0 state). Entity state dominates everywhere. The entity part is 1.2 to 2.3 times the earlier single-copy estimates (Dota 1.68 vs 1.2 MB, CS2 1.17 vs 0.5, Deadlock 3.55 vs 3, CS:GO 0.5 vs 0.36); the cause was not investigated.

**Playback cost.** The first seek from tick 0 to the last tick in snapshot mode, min of 3 runs, in ms. "tick 0 only" is snapshot mode with an interval that never triggers, i.e. the same replay path without taking snapshots; the plain `SimpleRunner` pass over the same processors is given for reference.

| Replay | SimpleRunner | tick 0 only | 5000 | 1800 | 600 | ms/snapshot (1800) | Overhead (1800) |
|---|---|---|---|---|---|---|---|
| Dota (old) | 291 | 271 | 278 | 297 | 319 | 0.5 | 10 % |
| Dota (357) | 244 | 230 | 232 | 250 | 303 | 0.5 | 9 % |
| CS2 | 1190 | 1195 | 1200 | 1247 | 1260 | 0.6 | 4 % |
| Deadlock | 2680 | 2787 | 2793 | 2841 | 2989 | 0.7 | 2 % |
| CS:GO | 52 | 33 | 33 | 33 | 37 | below noise | below noise |

Cost per snapshot is 0.2 to 0.9 ms across the intervals (difference to "tick 0 only" divided by the snapshot count; the small differences are within noise for 5000). A linear pass is 0.3 s (Dota), 1.2 s (CS2) and 2.8 s (Deadlock) with this processor set once the JVM is warm.

**Seek times.** After the first pass to the end (all snapshots exist), 200 seeks to ticks drawn with a fixed seed (42) from the whole replay; mean / p95 in ms, best of 3 runs. Full packet mode is the committed default mode, run without `Resources` for Dota (see below); its first seek to the end is a jump via the last full packet and takes 17 to 64 ms. "Tick 0 only" is snapshot mode without further snapshots, i.e. every backward seek replays from the start (Deadlock: 30 seeks).

| Replay | Full packet | Snapshot 5000 | Snapshot 1800 | Snapshot 600 | Tick 0 only |
|---|---|---|---|---|---|
| Dota (old) | 6.8 / 11.4 | 8.1 / 17.6 | 3.5 / 6.2 | 1.7 / 2.9 | 92 / 218 |
| Dota (357) | 8.2 / 13.1 | 6.9 / 18.5 | 3.3 / 8.1 | 1.6 / 3.5 | 75 / 180 |
| CS2 | 16.4 / 32.8 | 20.0 / 41.2 | 8.1 / 16.2 | 2.8 / 5.8 | 402 / 922 |
| Deadlock | 43.4 / 81.6 | 53.6 / 100 | 19.2 / 35.8 | 7.5 / 15.0 | 861 / 2003 |
| CS:GO | 10.5 / 22.6 | 2.2 / 5.0 | 1.0 / 2.2 | 0.4 / 0.9 | 8.6 / 20.5 |

Conclusions: at interval 1800 snapshot seeks are about as fast as or faster than full packet seeks on Dota and CS2/Deadlock (full packets there are 3840 ticks apart); at 5000 they are slower than full packet seeks on CS2 and Deadlock. Seek time scales linearly with the interval (mean distance replayed is about half an interval). The first-time seek to the end costs a full linear pass (0.3 to 2.8 s) instead of a jump of under 70 ms.

**Findings outside this task.** In full packet mode, `Resources` is not reset: with `@UsesResources` attached, a backward seek on both Dota replays crashed the runner thread with `CNETMsg_SpawnGroup_Load for an already existing handle` (CS2 and Deadlock did not). Snapshot mode restores `Resources` and is unaffected. The full packet figures for Dota above were therefore taken without `Resources`.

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
- `PlayerInfo`: the snapshot is the set of player indexes. It is restored after the string tables: their re-raised `userinfo` events have already rebuilt the entries present in the snapshot, and restore removes the indexes the snapshot does not hold, raising `OnPlayerInfo` with `null` for each. `Modifiers` is stateless.
- `Resources`: copies of its maps (`dirs`, `exts`, manifests, resource handles).
- Build-once state (DT classes, serializers, field readers, game event descriptors, `TempEntities` field reader) is not snapshotted and must survive any seek.
- `CombatLog` buffers only within a tick; nothing to snapshot.

### Restore order
Processors are restored in a fixed order: string tables first (re-raising entry events, which also update `BaselineRegistry`'s class baseline indexes and dirty marks), then `Entities`, so its restored `BaselineRegistry` (`BaselineRegistry.fromSnapshot`) overwrites whatever the re-raised events touched, then all others (`Resources`, `PlayerInfo`, which prunes after the string table events have run). The order is declared by the contract (e.g. a phase or priority per implementation), not by registration order.

### Replay start is the first snapshot
In snapshot mode the runner always takes a snapshot at the end of tick 0. Processors without a CLEAR hook (`Resources`, `PlayerInfo`, ...) would otherwise keep later state when a seek starts "from the replay start". With the tick-0 snapshot, snapshot mode has exactly two starting points: a snapshot or the current state.

### Snapshot also stores the reader position
A snapshot is taken at tick end and stores the source offset of the next packet, the tick and the participants' states, so restore can continue reading exactly where the snapshot was taken. Loop control runs after the next packet's header is read, and the offset it receives is the start of that packet. Restore is a step of the seek loop control and runs under the runner lock, like a jump to a full packet. Snapshot mode does not index full packets, string tables or sync packets (`LoopController.tracksResetPackets()` is false); `chooseSeekStart` returns the list of steps that establishes the starting point (empty for the current state, a restore, or the full packet steps).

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
- [Memory grows with replay length and is never evicted] → ~100–270 MB for a full-length Dota, CS2 or Deadlock replay at one snapshot per game minute (interval 1800), see Measurements. Mitigation: off by default, interval chosen by the caller; eviction can be added later without changing the specs.
- [Copy cost at snapshot ticks] → 0.2–0.9 ms per snapshot (MB-sized array clones), once per interval; 2–10 % of a linear pass at interval 1800, see Measurements.
- [Snapshot references values the live state later replaces] → retained memory a bit above the measured copy size. Accepted.
- [First snapshot-mode seek far into unplayed territory] → plays forward once, up to the measured 0.3–2.8 s per replay. Accepted; callers that need the fast jump use full packet mode.
- [Reconcile deletes not implemented yet] → on Deadlock, linear playback (and so snapshot-mode seeks) keep ~63 entities the client deletes. Fixed by the separate reconcile change; snapshot-mode seeks match linear playback either way.

## Migration Plan

Additive for callers: the default mode is full packet, which behaves as before (plus the scan fix). `getExpectedFullPacketInterval()` disappears from `EngineType`; only clarity's own engine types implement it. clarity-examples (`seek`, `matchend`, `dev/seekcheck`) and clarity-analyzer are checked against the new API; `dev/seekcheck` gains an option for the seek mode and interval.

## Open Questions

- Background playthrough after the runner starts, to fill snapshots ahead of the user. Deferred until there is a caller that wants it.
