## Why

`ControllableRunner` seeks by applying the last `CDemoFullPacket` before the target and replaying from there. That is fast, but measured with `dev/seekcheck` (clarity-examples) it is inexact on most engines: CS2 and Deadlock full packets omit fields that deltas carry (e.g. `m_perRoundStats` rounds, pawn movement fields), they never contain inactive (out-of-PVS) entities, and old Dota full packets omit inactive entities as well. Only recent Dota replays seek exactly. CS:GO (S1) has no full packets, so every backward seek replays from the start. Several processors (`Resources`, `PlayerInfo`) are not reset at all, so a backward seek leaves later state in place.

## What Changes

- `ControllableRunner` gets a seek mode that is fixed for the runner's lifetime, so the quality of seek results depends only on the configuration:
  - **full packet** (default, today's behaviour): seeks start from the last full packet before the target; fast, exact only where the full packets are complete.
  - **snapshot** with a tick interval: the runner takes its own snapshots of all processor state during forward playback, and seeks start only from those snapshots, the current state or the replay start. Seeks are exact on every engine. Full packets are never used in this mode.
- Every processor that keeps state across ticks gets a snapshot/restore hook. This covers `Entities` (client frame, entity registry, baselines, deferred messages, skipped classes, server ticks), string tables, `Resources`, `PlayerInfo`, and any other processor the survey lists. Build-once data (send tables, DT classes, serializers, game event descriptors) is kept and needs no snapshot.
- The forward scan for full packets no longer stops after `getExpectedFullPacketInterval() + 100` ticks. That cutoff assumed Dota's 1800-tick spacing, while CS2 and Deadlock write a full packet every 3840 ticks, so the index lagged and seeks started from older packets than necessary, depending on seek order. **BREAKING**: `EngineType.getExpectedFullPacketInterval()` is removed.
- `dev/seekcheck` in clarity-examples becomes the acceptance check: in snapshot mode every seek must match linear playback on all engines.

## Capabilities

### New Capabilities
- `seek-snapshots`: how `ControllableRunner` seeks: the per-runner seek mode (full packet or snapshot with interval), starting points per mode, exactness guarantees, snapshot taking, and the processor snapshot/restore contract.

### Modified Capabilities

## Impact

- `processor/runner/ControllableRunner.java`, `LoopController`, `processor/reader/InputSourceProcessor.java` (reset driving), `processor/reader/ResetPhase` and `@OnReset` handlers.
- Stateful processors: `processor/entities/Entities.java` and `state/` (`ClientFrame`, `EntityRegistry`, `BaselineRegistry`), `processor/stringtables/*`, `processor/resources/Resources.java`, `processor/stringtables/PlayerInfo.java`, `processor/gameevents/*`.
- `engine/EngineType.java` and implementations (removal of `getExpectedFullPacketInterval`).
- Memory: one snapshot is 0.4–3 MB (CS2 ~0.5, Dota ~1.2, Deadlock ~3 MB, measured by object-graph walk of copied `FLAT` entity state); at one snapshot per game minute that is ~20–110 MB per replay, only when enabled.
- Downstream: clarity-analyzer gets a setting to seek in snapshot mode; clarity-examples `matchend` stays on full packet mode, `seek` shows both, `dev/seekcheck` gets a mode option. Both modes are documented for library users.
