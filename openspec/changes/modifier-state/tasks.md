## 1. Protobuf

- [ ] 1.1 clarity-protobuf: add Deadlock's `base_modifier.proto` (`CModifierTableEntry`, `MODIFIER_ENTRY_TYPE`) under
      `src/main/proto/deadlock/` following the existing Deadlock proto conventions (java package, outer class,
      imports of the common `networkbasetypes` for `CMsgVector`); build
- [ ] 1.2 Release clarity-protobuf 7.2 (maintainer decision on timing); until then develop against the composite/local
      build

## 2. Model and events

- [ ] 2.1 Immutable `Modifier`: serial, slot, type id, name, parent/caster/ability/aura source handles, stack count,
      renewal time, duration, decoded message (`getMessage()`), serialized bytes
- [ ] 2.2 Event annotations `OnModifierAdded(Modifier)`, `OnModifierChanged(Modifier previous, Modifier current)`,
      `OnModifierRemoved(Modifier)`, `UsesModifiers`, internal feature marker `ModifierEmitter`
- [ ] 2.3 Remove `OnModifierTableEntry`

## 3. State and emitters

- [ ] 3.1 `Modifiers` (engine-neutral): `@Provides` the three events and `UsesModifiers`, carries `@ModifierEmitter`;
      `bySlot`, `bySerial`, `byParent` as a pure function of the slot contents (design.md: entry handling); public
      lookups `getAll()`, `getByParent(handle)`, `getBySerial(serial)` with Javadoc
- [ ] 3.2 `BaseModifierEmitter` and `DotaModifierEmitter` (`engine = {DOTA_S1, DOTA_S2}`): listen to `ActiveModifiers`
      entries and truncation, decode `CDOTAModifierBuffTableEntry`, byte-level renewal comparison, names from
      `ModifierNames`, hand slot updates to `Modifiers`
- [ ] 3.3 `DeadlockModifierEmitter` (`engine = DEADLOCK`) for `CModifierTableEntry`
- [ ] 3.4 Check that a processor using only `@UsesModifiers` gets the emitter, and that modifier usage on CS2 fails
      with the missing-provider error

## 4. Seeks

- [ ] 4.1 Suppress lifecycle events between `ResetPhase.START` and `COMPLETE`; at `COMPLETE` raise Removed, Changed,
      Added for the difference to the state captured at `START`
- [ ] 4.2 Implement `SnapshotSupport` (group `OTHER`)

## 5. Tests

- [ ] 5.1 Format tests: renewal comparison on real entries of both engines (renewal-only rewrite equal, stack change
      different)
- [ ] 5.2 Linear-playback test on a Dota S2 and a Deadlock replay: at regular ticks `getAll()` equals a fresh scan of
      the ACTIVE entries of the live `ActiveModifiers` table, and an event mirror built from Added/Changed/Removed
      equals `getAll()`; no Changed for renewal-only rewrites; Removed before Added on overwrite
- [ ] 5.3 Seek test in both seek modes (pattern of `ControllableRunnerSeekEventsTest`): after every seek `getAll()`
      equals the live table scan and the event mirror equals `getAll()`; no lifecycle event is raised between
      reset start and completion; in snapshot mode `getAll()` equals linear playback at the target
- [ ] 5.4 Run on a Dota S1 replay; record whether `ModifierNames` resolves there
- [ ] 5.5 clarity-bench: parse with a modifier listener, before (`OnModifierTableEntry`) vs. after (lifecycle events)

## 6. Docs and downstream

- [ ] 6.1 Javadoc of `Modifiers`, `Modifier`, the events and `package-info` (incl. the full packet seek limitation
      and the missing names on Deadlock)
- [ ] 6.2 CHANGELOG 5.2.0: new feature, breaking removal of `OnModifierTableEntry` with replacement, engine
      restriction
- [ ] 6.3 Move the clarity-examples `modifiers` example to the new events; build examples and compile
      clarity-analyzer
