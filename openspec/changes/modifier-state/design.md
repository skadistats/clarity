## Context

`Modifiers` (processor/modifiers) listens to `@OnStringTableEntry("ActiveModifiers")`, drops entries without
data, parses the rest as `CDOTAModifierBuffTableEntry` and raises `OnModifierTableEntry(entry)`, on every engine.
It keeps no state and does not implement `SnapshotSupport`.

Facts from the replay investigation (Dota S2 and three Deadlock replays):
- The table key is the slot index. Dota identifies an entry by `serial_num` (equivalently `parent`, `index`);
  Deadlock by `serial_number` (field 3, no index).
- A modifier ends by a REMOVED entry in its slot (identity only, no type), by its slot being written with another
  serial, or by its slot being set to no data.
- Most rewrites only change the renewal time (Dota `creation_time`, Deadlock `last_applied_time`); about 30% of
  Dota rewrites are byte-identical, 85% of Deadlock rewrites change only `last_applied_time`. These are renewals of
  effects held by a condition, e.g. `modifier_mars_dauntless_effect` with 0.5 s duration.
- Dota's `modifier_class` indexes `ModifierNames` (all resolved). Deadlock's `modifier_subclass` is a
  `CUtlStringToken` (hash of the name); Deadlock has no names table.
- Deadlock's message is `CModifierTableEntry` from `base_modifier.proto` in Valve's Deadlock protos, not yet in
  clarity-protobuf. Beyond the common fields it has generic `bool/int/float/uint/vec/string` slots;
  `creation_time` (15) appears only in some replays.
- In both games a REMOVED entry for a serial that is no longer active is sometimes written to a slot that holds
  another modifier (Dota 17–82, Deadlock 30–89 times per replay); that modifier is never seen again.
- A serial is never in two slots at once, but one that ended can come back (up to 43 times after an overwrite,
  1,035 times after a cleared slot in an older Dota replay, up to 15 times on Deadlock).
- Modifiers are removed before their parent is deleted.
- In full packets the table content leads the replay stream by a few hundred ticks (more in old replays).

Seeks: `OnStringTableTruncated` (5.1.1) reports tables that shrank; snapshot restore re-raises all entries of the
`STRING_TABLES` group before `ENTITIES` and `OTHER` are restored; `Entities` suppresses events between
`ResetPhase.START` and `COMPLETE` and raises the difference at `COMPLETE`. `ControllableRunner` queues `RESET_START`
before a snapshot restore step.

## Goals / Non-Goals

**Goals:**
- One place that turns `ActiveModifiers` into correct modifier state for Dota and Deadlock, with cheap per-entry
  handling (the table is among the busiest in a replay).
- Snapshot seeks exact, full packet seeks consistent with the table at the target.

**Non-Goals:**
- Names on Deadlock: resolving subclass tokens needs a name list from outside the replay.
- Expiry by duration, or any game-time estimation.
- Linking modifier state to entity state (no lookups by `Entity`, only by handle).

## Decisions

**`OnModifierTableEntry` goes.** The event is typed to the Dota message, so it cannot serve Deadlock, and it lacks
the slot index and empty slots the state needs. Keeping it beside the new events would leave a second, Dota-only
path. The decoded message stays reachable through `Modifier.message()`, raw rewrites through
`OnStringTableEntry("ActiveModifiers")`.

**One engine-neutral `Modifiers`, one emitter per entry format.** Like `StringTables`, which is served by the
`S1`/`S2StringTableEmitter` chosen by engine through `@Provides(engine = ...)`, `Modifiers` is served by an emitter
chosen the same way. The usage marker points the other way: `Modifiers` carries `@ModifierEmitter` (it needs an
emitter), the emitters provide it.
- `Modifiers` (public, engine-neutral) owns everything a consumer sees and everything shared: the slot model and
  its state (`bySlot`, `bySerial`, `byParent`), the lookups, the three lifecycle events, seek handling and
  `SnapshotSupport`. It `@Provides({OnModifierAdded, OnModifierChanged, OnModifierRenewed, OnModifierRemoved, UsesModifiers})` and
  carries the internal feature marker `@ModifierEmitter`, which makes the runtime pull in an emitter for the
  replay's engine.
- `DotaModifierEmitter` (`@Provides(value = ModifierEmitter.class, engine = {DOTA_S1, DOTA_S2})`) and
  `DeadlockModifierEmitter` (`engine = DEADLOCK`), internal, on a small `BaseModifierEmitter`. `BaseModifierEmitter`
  holds the listeners for `@OnStringTableEntry("ActiveModifiers")`, `@OnStringTableTruncated("ActiveModifiers")` and
  `@OnStringTableClear`, and the decode-with-hexdump handling. An emitter decodes the entry
  with its message, builds the `Modifier` (on Dota with a lazy name lookup in `ModifierNames`), knows the tag of its renewal
  field, and hands `Modifiers` one of: slot i holds this ACTIVE modifier / slot i is empty / the table now has n
  slots. It keeps no state of its own.
- On CS2 and CS:GO no emitter is provided, so a processor using modifier events or `@UsesModifiers` fails at setup
  with clarity's usual missing-provider error.
- A further engine or a changed Dota format is one more emitter; the slot logic, events and seek handling exist
  once.

Alternative considered: a single `Modifiers` with `@Provides(engine = {DOTA_S1, DOTA_S2, DEADLOCK})` that picks a
decoder at initialization — works, but is a second way of handling engine differences next to the established
emitter pattern.

**The state is a pure function of the slot contents.** A modifier is active exactly while its ACTIVE entry is in
a slot. Alternative: track serials and end a modifier only by a REMOVED naming it — rejected, because the data
shows REMOVED entries landing in other modifiers' slots (those modifiers are never heard of again) and ended
serials coming back. The slot model needs no ended-set, matches what a full packet rebuild yields, and can be
tested against a fresh scan of the live table.

**Data structures.** `Modifier[] bySlot` (grown as needed), `Map<Integer, Modifier> bySerial`,
`Map<Integer, List<Modifier>> byParent` (handle → modifiers, insertion order). `Modifier` is an immutable value
built from the common fields, the decoded message, its serialized bytes and the resolved name; a change replaces
the object in all three structures, so the `previous` passed to `OnModifierChanged` and `OnModifierRenewed` stays valid. Accessors on
`Modifiers`: `getAll()`, `getByParent(handle)`, `getBySerial(serial)`, read-only views.

**Entry handling** (emitter and `Modifiers` together, per `ActiveModifiers` entry at slot i, with `old` the
modifier in slot i):
1. If `old` exists and the new bytes equal `old`'s bytes outside the renewal field: keep `old`'s identity and
   fields, take the new renewal time, raise Renewed if the renewal time differs and nothing for an identical
   rewrite.
2. Otherwise parse. If the entry is ACTIVE with `old`'s serial: replace and raise Changed (also when the renewal
   time differs too; Renewed means renewal only).
3. Otherwise: if `old` exists, end it (Removed). If the entry is ACTIVE, create the modifier and raise Added.
   A REMOVED entry or an entry without data leaves slot i empty.

**Renewal comparison on bytes.** Protobuf writes fields in field order, so two entries differ only in their renewal
time exactly when their bytes are equal outside the renewal field (its tag plus four bytes). This needs no message
copy or builder, and a parse happens only for entries that really changed. Step 1 still has to produce a
`Modifier` with the new renewal time; it is built from `old` plus the float read from the four bytes, without a
full parse.

**Renewals are their own event.** Renewals used to be swallowed silently, which left a consumer that mirrors the
state from events with a stale `lastAppliedTime`. They are now reported as `OnModifierRenewed`, separate from
Changed so that Changed keeps meaning that something besides the renewal time changed. `Renewed` is only raised if a
listener exists, since renewals are by far the most frequent rewrite (85% of Deadlock rewrites). A seek raises
Renewed for the modifiers whose renewal time differs from before the seek, so the mirror is current afterwards.

**Names.** On Dota the `Modifier` keeps its type id and a resolver and looks the name up in `ModifierNames` on the
first `getName()` that finds one; the table can lag behind `ActiveModifiers` after a full packet seek, and the
name stays once resolved. On Deadlock the name is `null` and the type id identifies the type.

**Truncation and clear.** The emitter forwards `@OnStringTableTruncated("ActiveModifiers")`; `Modifiers` ends the
modifiers in slots ≥ the new count. `@OnStringTableClear` ends all modifiers.

**One modifier per serial.** If an ACTIVE entry names a serial that is active in another slot, the modifier moves:
it leaves the old slot and is reported as Changed. Full packet seeks re-raise entries in slot order and linear
playback can rewrite slots in either order, so the old slot's entry may follow later.

**Seeks.** Like `Entities`: on `ResetPhase.START` capture the active set (serial → `Modifier`) and suppress
lifecycle events (state is still maintained); on `COMPLETE` diff the captured set against the current one and
raise Removed, then Changed (ignoring the renewal time), then Renewed (same serial and slot, equal except for a
different renewal time), then Added. Because `RESET_START` precedes a snapshot
restore, the suppression also covers the entries the restore re-raises. In full packet mode the state rebuilds
from the re-raised entries after the truncation/clear; in snapshot mode `Modifiers` implements `SnapshotSupport` in
group `OTHER`: `snapshot()` copies the three structures (the `Modifier` values are immutable and shared),
`restore()` installs a copy over whatever the re-raised entries built.

**Cost.** Per entry: a byte comparison against the slot's stored bytes, a parse only when something besides the
renewal time changed, map updates only on add/remove. Today's `Modifiers` parses every entry, so the new code is
expected to be no slower; a clarity-bench run checks it.

## Risks / Trade-offs

- [Full packet seeks are approximate for modifiers, since the table in full packets leads the stream] →
  documented on `Modifiers`; snapshot mode is exact.
- [Unknown `modifier_class` or missing `ModifierNames` (Dota S1?)] → name is `null`; the state works without it.
- [The game may track modifiers by serial, not by slot, so the slot model may end a modifier the game still shows
  after a REMOVED of another modifier lands in its slot] → the data shows no later activity for such modifiers; the
  slot model is the only one a full packet can reproduce, so seeks stay consistent.
- [Removing `OnModifierTableEntry` breaks its users] → listed as breaking in the 5.2.0 CHANGELOG with the
  replacement; the only known user is the clarity-examples `modifiers` example, which moves to the new events.
- [A proto update moves the renewal field] → the tag lives in the format next to the message type, and the format
  test (renewal-only rewrite compares equal) catches a mismatch.

## Open Questions

- Dota S1 replays carry `ActiveModifiers` (same `CDOTAModifierBuffTableEntry`, renewal in field 8) and
  `ModifierNames` with the same indexing: on `271076032.dem` and `1697818230.dem` every added modifier has a name, the
  state equals the table scan at every check, and no entry fails to parse. The S1 replays are part of
  `ModifiersTest`.
