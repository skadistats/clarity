## Purpose

Defines which entities exist after a packet-entities update in replays that carry the non-transmitted entity list, so that clarity's entity set matches the game client's.

## ADDED Requirements

### Requirement: Non-transmitted set per tick

For every applied packet-entities message that carries a non-transmitted list, the parser SHALL compute that tick's non-transmitted set: the set of the message's base tick (empty for a non-delta message), with every entry flagged 1 added and every entry flagged 0 removed.

#### Scenario: Delta packet inherits from its base tick
- **WHEN** a delta packet with base tick B lists entity 5 with flag 0 and entity 9 with flag 1
- **THEN** its non-transmitted set equals the set of tick B without entity 5 and with entity 9

#### Scenario: Non-delta packet starts empty
- **WHEN** a non-delta packet (full packet) carries a non-transmitted list
- **THEN** its set contains exactly the entries flagged 1

### Requirement: Reconcile deletes unlisted entities

After applying a packet-entities message that carries a non-transmitted list, the parser SHALL delete every existing entity that is inactive after the message has been applied and is not in that tick's non-transmitted set. Entities that are active after the message SHALL NOT be deleted by reconcile, whether or not the message carried an update for them, and SHALL raise a deleted event for each. Being in the non-transmitted set SHALL NOT create or change an entity.

#### Scenario: Inactive entity not listed
- **WHEN** an entity is inactive after the packet and not in the tick's non-transmitted set
- **THEN** it is deleted and listeners receive a deleted event

#### Scenario: Inactive entity listed
- **WHEN** an inactive entity is in the tick's non-transmitted set
- **THEN** it keeps existing with its current state

#### Scenario: Active entity without an update
- **WHEN** an entity is active and the packet carries no update for it
- **THEN** it keeps existing, whether or not it is in the non-transmitted set

#### Scenario: Listed index without an entity
- **WHEN** the non-transmitted set contains an index with no entity
- **THEN** no entity is created

### Requirement: Deletion list depends on the non-transmitted list

When a packet-entities message carries a non-transmitted list, the parser SHALL NOT read a trailing deletion list. When it carries none, the parser SHALL handle deletions as before this change.

#### Scenario: Replay without the field
- **WHEN** a replay's packet-entities messages carry no non-transmitted list
- **THEN** the entities and their values at every tick equal those before this change

#### Scenario: Replay with the field
- **WHEN** a message carries a non-transmitted list
- **THEN** entities are deleted only by reconcile, not by a trailing deletion list
