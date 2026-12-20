## Purpose

Defines how the controllable runner seeks: which starting points it may use (its own state snapshots or the replay's full packets), how exact the resulting state is in each mode, and how snapshots are taken and kept.

## ADDED Requirements

### Requirement: Seek mode is fixed per runner

The controllable runner SHALL be configured with exactly one seek mode before it starts, and SHALL use only that mode's starting points for every seek:
- **full packet** (default): a seek starts from the last full packet at or before the target. If the replay has no full packet before the target, it starts from the start of the replay, or from the current state when the target is ahead of it. The runner takes no snapshots in this mode.
- **snapshot**, with an interval of N ticks: a seek starts from the latest runner snapshot at or before the target, from the current state when the target is ahead of it and no later snapshot exists, or from the start of the replay. It SHALL NOT start from a full packet.

The mode SHALL NOT change while the runner is running, so the quality of the state after a seek depends only on the configured mode.

#### Scenario: Default mode
- **WHEN** a controllable runner is started without configuring a seek mode
- **THEN** it seeks from full packets as before this change and takes no snapshots

#### Scenario: Snapshot mode seek backwards
- **WHEN** the runner is in snapshot mode and a snapshot exists at or before the target
- **THEN** the runner restores the latest such snapshot and plays forward to the target

#### Scenario: Snapshot mode seek into unplayed territory
- **WHEN** the runner is in snapshot mode and the target lies beyond the last tick the runner has played
- **THEN** the runner plays forward from its current state or latest snapshot without applying a full packet

#### Scenario: Full packet mode seek to the end of the replay
- **WHEN** the runner is in full packet mode and the replay has full packets
- **THEN** a seek to the last tick starts from the last full packet before it without playing the replay from the start

#### Scenario: Engine without full packets in full packet mode
- **WHEN** the runner is in full packet mode and the replay has no full packets
- **THEN** a backward seek replays from the start of the replay

### Requirement: Snapshots are taken during forward playback

In snapshot mode the runner SHALL take snapshots during forward playback, including the forward replay of a seek, so that it holds a snapshot at least every N ticks of the replay it has played.

#### Scenario: Forward playback from the start
- **WHEN** the runner in snapshot mode plays forward from the start of the replay
- **THEN** it takes snapshots at the configured interval

#### Scenario: Snapshots during seek replay
- **WHEN** a seek restores a snapshot and replays forward to the target
- **THEN** the runner takes snapshots at the configured interval for the ticks it replays

### Requirement: Snapshot mode seeks reproduce linear playback

A seek in snapshot mode SHALL leave every processor in the same state as linear playback from the start of the replay to the target tick: the same entities with the same class, serial, activity and property values, the same string table contents, and the same state in every other processor that keeps state across ticks.

#### Scenario: Entity state after an exact seek
- **WHEN** the runner in snapshot mode seeks to tick T
- **THEN** the set of entities and all their property values equal those of linear playback at tick T, including inactive entities

#### Scenario: Seek order does not matter
- **WHEN** the same set of targets is sought in any order in snapshot mode
- **THEN** the state at each target is identical

### Requirement: Full-packet seeks find the nearest full packet

In full packet mode the runner SHALL find the last full packet at or before the target tick, regardless of how far the target lies beyond the part of the replay it has already played or indexed. The search SHALL NOT depend on an assumed spacing between full packets.

#### Scenario: Target far beyond the indexed part
- **WHEN** a seek in full packet mode targets a tick beyond the last indexed full packet in a replay with full packets every 3840 ticks
- **THEN** the seek starts from the last full packet before the target, not from an earlier one

### Requirement: Seeking emits the difference as events

After a seek completes, the runner SHALL raise entity events that transform the pre-seek entity state into the post-seek state: deleted and left events for entities that no longer exist, created and entered events for new ones, and updated events for changed properties. Entity events, `OnTickStart` and `OnTickEnd` SHALL NOT be raised for the ticks replayed during the seek, and `CombatLog` entries of those ticks SHALL be dropped; message-level listeners still see the replayed packets. The entity events at completion describe the target state relative to the pre-seek state.

#### Scenario: Entity gone after a backward seek
- **WHEN** an entity existed before the seek and does not exist at the target tick
- **THEN** listeners receive left (if it was active) and deleted events for it once the seek completes

#### Scenario: No intermediate entity or tick events
- **WHEN** a seek replays several ticks between its starting point and the target
- **THEN** listeners receive no entity, `OnTickStart` or `OnTickEnd` events for those intermediate ticks

### Requirement: Restoring a snapshot does not affect retained snapshots

Restoring a snapshot and playing forward from it SHALL NOT modify that snapshot or any other retained snapshot.

#### Scenario: Restore the same snapshot twice
- **WHEN** a snapshot is restored, playback continues, and the same snapshot is restored again
- **THEN** the second restore yields the same state as the first
