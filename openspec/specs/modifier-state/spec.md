# modifier-state Specification

## Purpose
Gives consumers of Dota and Deadlock replays the set of active modifiers (buffs and debuffs) with their lifecycle
as events and lookups, so they do not have to rebuild it from the raw `ActiveModifiers` string table entries.
## Requirements
### Requirement: Active modifier state

For Dota S1, Dota S2 and Deadlock replays, clarity SHALL keep the set of active modifiers built from the
`ActiveModifiers` string table, decoding each entry with the engine's own message (Dota:
`CDOTAModifierBuffTableEntry`, Deadlock: `CModifierTableEntry`). A modifier SHALL be identified by its serial
number. Each active modifier SHALL expose, independent of the engine: serial number, type id (Dota: modifier
class, Deadlock: modifier subclass token), parent, caster, ability and aura source as entity handles, stack count,
renewal time (Dota: creation time, Deadlock: last applied time), duration, and the complete decoded message of its
last ACTIVE entry. Its name SHALL be resolved from the `ModifierNames` string table where the replay has one (Dota);
otherwise the modifier has no name. The active modifiers SHALL be queryable as a whole, per parent entity handle,
and by serial number.

#### Scenario: Modifier becomes active
- **WHEN** an ACTIVE entry is written to an empty slot
- **THEN** a modifier with that entry's serial number and fields is active and is listed for its parent

#### Scenario: Name resolution on Dota
- **WHEN** a modifier becomes active on Dota whose class index exists in `ModifierNames`
- **THEN** the modifier's name is the key of that `ModifierNames` entry

#### Scenario: Deadlock modifier
- **WHEN** a modifier becomes active on Deadlock
- **THEN** its type id is the entry's subclass token, it has no name, and its message is the decoded
  `CModifierTableEntry`

#### Scenario: Lookup by parent
- **WHEN** a consumer asks for the modifiers of an entity handle
- **THEN** it gets exactly the active modifiers whose parent is that handle

#### Scenario: Other engines
- **WHEN** the replay is a CS2 or CS:GO replay
- **THEN** modifier state and modifier events are not available

### Requirement: The active modifiers are the ACTIVE entries of the table

The set of active modifiers SHALL at every point equal the set of `ActiveModifiers` slots that currently hold an
entry of type ACTIVE, one modifier per such slot, with that entry's fields. Consequently a modifier SHALL stop
being active when the slot it occupies:
- is written with an entry of type REMOVED (whichever serial number that entry names),
- is written with an ACTIVE entry of a different serial number,
- is set to an entry without data, or
- no longer exists because the table was truncated.

A serial number SHALL be active in at most one slot: when an ACTIVE entry names a serial number that is active in
another slot, the modifier moves to the new slot, leaves the old one, and is reported as changed, not as removed and
added. A REMOVED entry SHALL NOT end a modifier that occupies a different slot. A modifier SHALL NOT end because its
duration has passed. A serial number that ended and later appears again in an ACTIVE entry SHALL be active again.

#### Scenario: Explicit removal
- **WHEN** a REMOVED entry for an active modifier is written to its slot
- **THEN** the modifier is no longer active

#### Scenario: Slot overwritten without removal
- **WHEN** the slot of active modifier X is written with an ACTIVE entry of modifier Y
- **THEN** X is no longer active and Y is active

#### Scenario: Slot taken by a removal of another modifier
- **WHEN** the slot of active modifier X is written with a REMOVED entry naming a serial number that is not active
- **THEN** X is no longer active and no other modifier changes

#### Scenario: Serial number appears in another slot
- **WHEN** an ACTIVE entry names the serial number of modifier X, which is active in another slot
- **THEN** X is active in the new slot only, listed once for its parent, the old slot is empty, and one modifier
  changed event is raised

#### Scenario: Slot cleared
- **WHEN** the slot of an active modifier is set to an entry without data
- **THEN** the modifier is no longer active

#### Scenario: Serial number reappears
- **WHEN** an ACTIVE entry names a serial number whose modifier ended earlier
- **THEN** that modifier is active again

#### Scenario: Expired duration
- **WHEN** the game time passes a modifier's renewal time plus its duration but the table still holds its ACTIVE entry
- **THEN** the modifier is still active

#### Scenario: State matches the table
- **WHEN** a consumer compares the active modifiers with the ACTIVE entries in the current `ActiveModifiers` table
- **THEN** both contain the same serial numbers with the same fields

### Requirement: Modifier lifecycle events

Clarity SHALL raise:
- **modifier added** with the modifier, when a modifier becomes active;
- **modifier changed** with the previous and the current modifier, when an active modifier's slot is rewritten
  with an ACTIVE entry of the same serial number in which a field other than the renewal time differs;
- **modifier renewed** with the previous and the current modifier, when an active modifier's slot is rewritten
  with an ACTIVE entry of the same serial number in which only the renewal time differs;
- **modifier removed** with the last active state of the modifier, when a modifier stops being active.

A rewrite in which only the renewal time differs (a renewal) SHALL update the modifier's state and raise modifier
renewed, not modifier changed. A rewrite in which nothing differs SHALL leave the state untouched and raise no event. The modifier instance held in
the state SHALL always be the instance passed as the current (or added) modifier in the most recent event raised for
its serial number; a change of state without an event SHALL NOT replace the instance, also not at the completion of a
seek, where the instance held before the seek is kept for every modifier for which no event is raised.
When one table entry ends one modifier and starts another, the removed event
SHALL be raised before the added event.

#### Scenario: Rewrite without event keeps the instance
- **WHEN** an active modifier's slot is rewritten with an entry that differs in nothing, or a seek completes with a
  modifier that is active before and after and raises no event
- **THEN** the modifier returned by lookups is the instance last passed to a listener for that serial number

#### Scenario: Renewal
- **WHEN** an active modifier's entry is rewritten with only a new renewal time
- **THEN** modifier renewed is raised with the previous and the current state, modifier changed is not raised, and
  the modifier's renewal time is the new one

#### Scenario: Identical rewrite
- **WHEN** an active modifier's entry is rewritten with bytes identical to the stored entry
- **THEN** no event is raised

#### Scenario: Stack change
- **WHEN** an active modifier's entry is rewritten with a different stack count
- **THEN** modifier changed is raised with the previous and the current state

#### Scenario: Overwrite order
- **WHEN** the slot of active modifier X is written with an ACTIVE entry of modifier Y
- **THEN** modifier removed is raised for X before modifier added is raised for Y

#### Scenario: Removed carries the last state
- **WHEN** a REMOVED entry, which carries only the identity, ends an active modifier
- **THEN** modifier removed carries the modifier's name and fields from its last ACTIVE entry

#### Scenario: Removal of an unknown modifier in an empty slot
- **WHEN** a REMOVED entry is written to a slot that holds no active modifier
- **THEN** no event is raised

### Requirement: Raw table entry event removed

Clarity SHALL NOT provide a dedicated event for raw `ActiveModifiers` entries; the decoded message of a modifier's
last ACTIVE entry SHALL be available from the modifier itself.

#### Scenario: Access to the decoded entry
- **WHEN** a consumer receives a modifier from an event or a lookup
- **THEN** it can obtain the engine-specific decoded message of the modifier's last ACTIVE entry

### Requirement: Modifier state across seeks

After a seek the modifier state SHALL be the state of the seek target as far as the seek mode allows: in snapshot
mode it SHALL equal the state linear playback has at the target; in full packet mode it SHALL be built from the
table the replay holds at the target. Modifier lifecycle events SHALL NOT be raised while a seek is in progress;
when the seek completes, clarity SHALL raise modifier removed for modifiers active before and not after the seek,
modifier changed for modifiers active in both whose fields other than the renewal time differ, modifier renewed for
modifiers active in both that differ only in the renewal time, and modifier added for modifiers active after and
not before, in the order removed, changed, renewed, added.

#### Scenario: Snapshot mode seek backwards
- **WHEN** the runner is in snapshot mode and seeks backwards
- **THEN** the active modifiers equal those of linear playback at the target

#### Scenario: Events after a seek
- **WHEN** a seek completes
- **THEN** a listener that applies the added, changed, renewed and removed events of the seek to its view of the
  modifiers before the seek holds the active modifiers after the seek, including their renewal times

#### Scenario: Renewal-only difference after a seek
- **WHEN** a modifier is active before and after a seek and only its renewal time differs
- **THEN** modifier renewed is raised once for it at completion, after all modifier changed events and before any
  modifier added event

