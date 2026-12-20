## 1. Full-packet scan fix

- [x] 1.1 Make the forward header scan in `ControllableRunner.getResetPacketsBeforeTick` stop only at the target tick; remove `EngineType.getExpectedFullPacketInterval()` and its implementations
- [x] 1.2 Verify with `dev/seekcheck` on CS2 and Deadlock that a seek in a fresh runner starts from the last full packet before the target (log the chosen packet), and that seek times do not regress on a replay without full packets

## 2. Restructure seeking into capture / start / replay / diff

- [x] 2.0 Event mirror in `dev/seekcheck` (clarity-examples): a listener that rebuilds the entity set and values purely from created/entered/updated/left/deleted events and is compared with the real entity state after every seek; record the baseline on the code after group 1

- [x] 2.1 Refactor `ControllableRunner` so a seek is: START, establish a starting point (starting point chosen by `chooseSeekStart`: current state, or reset from string tables/full packet, which also covers the replay start in replays without full packets), forward replay, COMPLETE; behaviour unchanged. `ResetStep` is a sealed step type (phase, jump, restore) handled in the seek loop control, which is also where the snapshot restore (4.3) runs, under the runner lock
- [x] 2.2 Verify the refactor: unit tests pass, `dev/seekcheck` output (including the event mirror) byte-identical to the post-group-1 baseline on the 7 replays with full packets and on one without

## 3. Snapshot contract and processors

- [x] 3.1 Add the snapshot interface and let the runner collect implementing processors from the context
- [x] 3.2 `Entities`: snapshot/restore of entity states, client frame and entity registry metadata, baseline registry, deferred messages, skipped classes and server ticks, non-transmitted sets (`NonTransmittedSets`) and the inactive-entity bitset
- [x] 3.3 String tables: snapshot/restore of table contents; re-raise entry events after restore; `PlayerInfo` snapshots its key set and prunes the removed players after the string tables are restored
- [x] 3.4 `Resources`: snapshot/restore of its maps
- [x] 3.5 Unit tests: snapshot, mutate live state, restore twice yields identical state; restoring does not change the retained snapshot; for every `EntityState` implementation (S1 and S2), not only `FLAT`
- [x] 3.6 Restore order declared by the contract (`RestoreOrder`): string tables, `Entities`, then others (`Resources`, `PlayerInfo`); restore never touches `resetCapsule`/`resetInProgress`

## 4. Seek mode and snapshot store

- [x] 4.1 Runner configuration: seek mode fixed before start, full packet (default) or snapshot with interval
- [x] 4.2 In snapshot mode take snapshots at tick end during forward playback (normal and seek replay), always including tick 0, storing reader offset (start of the next packet), tick and participant states
- [x] 4.2a Verify that the tick-0 snapshot already contains all string tables (in particular `instancebaseline`) on every engine; restore assumes live state and snapshot both have a baseline registry or both lack one. Per-participant snapshot store must allow null snapshot values
- [x] 4.3 Add the snapshot starting point; snapshot mode never uses full packets, full packet mode never takes or uses snapshots

## 5. Verification and downstream

- [x] 5.1 Extend `dev/seekcheck` (clarity-examples) with a seek mode option and hashes of string tables, `Resources` and `PlayerInfo` state; snapshot mode must report 0 inexact seeks on Dota (old and recent), CS2, Deadlock and a CS:GO S1 replay, in random seek order
- [x] 5.2 Full packet mode: `matchend` example still jumps to the end without playing the replay; seekcheck results equal today's behaviour apart from the scan fix
- [x] 5.3 Measure memory per snapshot and seek times with snapshots enabled on the same replays and record them in the change
- [x] 5.4 Compile-check clarity-analyzer and clarity-examples against the changed API
- [x] 5.5 clarity-analyzer: add a setting to open replays in snapshot mode (exact seeking) with a configurable interval; full packet mode stays available
- [x] 5.6 clarity-examples: `matchend` explicitly uses full packet mode (fast jump to the end); `seek` example and its docs show both modes
- [x] 5.7 Document the two seek modes for library users (`ControllableRunner` javadoc, README/CHANGELOG): what each guarantees per engine, memory cost per snapshot, and the snapshot contract for custom stateful processors
- [x] 5.8 Code review of the whole change
