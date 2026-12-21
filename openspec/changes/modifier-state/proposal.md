## Why

Clarity's only modifier support is `OnModifierTableEntry`, which parses every `ActiveModifiers` string table entry
as the Dota message `CDOTAModifierBuffTableEntry` and passes it on. Every consumer that wants to know which
modifiers an entity has must rebuild the state itself: track slots, notice the different ways a modifier ends,
resolve names, ignore renewals and survive seeks. The replay investigation showed that most of that is easy to get
wrong (slots are overwritten without a REMOVED entry thousands of times per replay). On Deadlock the event is wrong
outright: Deadlock writes its own message, `CModifierTableEntry`, so the Dota parse yields mislabelled and missing
fields.

## What Changes

- The `Modifiers` processor keeps the set of active modifiers for Dota S1, Dota S2 and Deadlock as `Modifier`
  objects: serial number, type id, name where the replay provides one, parent, caster, ability, aura source,
  stacks, renewal time, duration and the full engine-specific entry message. Queryable as a whole, per parent
  entity and by serial number.
- New events `OnModifierAdded`, `OnModifierChanged`, `OnModifierRenewed` and `OnModifierRemoved`.
  - The active modifiers are exactly the ACTIVE entries currently in the table's slots, so Removed covers a REMOVED
    entry, an overwritten slot, a cleared slot and a truncated table; it carries the last known state.
  - Changed is not raised for a pure renewal (only the renewal time differs) nor for a byte-identical rewrite;
    a pure renewal raises Renewed, a byte-identical rewrite nothing.
- `Modifiers` implements `SnapshotSupport`, so snapshot seeks restore the state exactly; after a full packet seek
  the state is as exact as the full packet's table (documented).
- **BREAKING**: `OnModifierTableEntry` is removed. The decoded entry is available from the `Modifier`; a consumer
  that needs every raw rewrite listens to `OnStringTableEntry("ActiveModifiers")` itself.
- **BREAKING** (nominal): `Modifiers` is provided only for Dota S1, Dota S2 and Deadlock; CS2 and CS:GO have no
  modifier table.
- clarity-protobuf gains Deadlock's `base_modifier.proto` (`CModifierTableEntry`).

## Capabilities

### New Capabilities
- `modifier-state`: the active modifier state of Dota and Deadlock replays, its lifecycle events, lookups, and its
  behaviour across seeks.

### Modified Capabilities

## Impact

- clarity-protobuf: add `deadlock/base_modifier.proto`, release a new version (7.2); clarity's dependency range
  `[7.0,8.0-SNAPSHOT)` picks it up.
- clarity `processor/modifiers`, split like string tables: engine-neutral `Modifiers` (state, lookups, events, seeks,
  snapshots) and internal per-engine emitters (`DotaModifierEmitter`, `DeadlockModifierEmitter`) that decode
  `ActiveModifiers` entries; new `Modifier` type, three event annotations, `UsesModifiers`,
  `OnModifierTableEntry` removed, `package-info`.
- clarity-examples: the `modifiers` example moves to the new events.
- CHANGELOG (5.2.0), including the breaking changes.
