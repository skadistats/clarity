# Clarity Changelog

## Unreleased

### Fixes

* The annotation processors no longer print "Supported source version
  'RELEASE_21' ... less than -source" on JDKs newer than 21.

## December 23, 2026: Version 5.2.1 released

### Fixes

* Dota 2: replays of the current event mode could fail with "field path
  component 3 cannot hold the value 256". The list of items a player can sell
  back (`m_vecPlayerData[].m_vecItemsInSellback[]`) can have more than 256
  entries. Component 3 of the packed field path now has 10 bits (highest
  index 1023, was 255), taken from component 0 (now 510, was 1022) and
  component 2 (now 1023, was 2047) (#357).

## December 22, 2026: Version 5.2.0 released

### Breaking changes

* `OnModifierTableEntry` is removed. Use the lifecycle events
  `OnModifierAdded`, `OnModifierChanged` and `OnModifierRemoved`; the
  decoded protobuf message is `Modifier.getMessage()`. Raw rewrites of the
  table remain available as `OnStringTableEntry("ActiveModifiers")`.
* The public static `Modifiers.formatHexDump` is removed.
* Modifier events and `@UsesModifiers` need an engine specific emitter, which
  exists for Dota 2 (both engines) and Deadlock. `Modifiers` used to be
  offered on every engine; on Deadlock `OnModifierTableEntry` decoded the
  entries with the Dota message, so its fields were wrong. On other engines
  a processor that needs modifiers now fails during setup with a
  missing-provider `ClarityException`.
* Requires clarity-protobuf 7.2 (`CModifierTableEntry`).
* With clarity-protobuf 7.2, the particle manager user message on Dota 2
  Source 1 is delivered as `DOTAS1UserMessages.CDOTAUserMsg_ParticleManager`
  instead of `DemoUserMessages.CUserMsg_ParticleManager`, whose wire types
  did not match: `getParticleNameIndex()` was always 0. The index refers to
  the string table `ParticleEffectNames`.
* `EngineType.shouldHandleDeletions` and `FieldReader.readDeletions` are
  replaced by `EngineType.readDeletions(BitStream, int[])`. The format of
  the deletion list belongs to the engine, not the field reader (internal
  API).

### New features

* Modifier state: `Modifiers` keeps the active modifiers as immutable
  `Modifier` instances, with lookups `getAll()`, `getByParent(handle)` and
  `getBySerial(serial)`.
* New events `OnModifierAdded`, `OnModifierChanged`, `OnModifierRenewed`
  and `OnModifierRemoved`. A renewal (only the time of last application
  differs) is not reported as a change but as `OnModifierRenewed`, so a
  consumer mirroring the state has the current `lastAppliedTime`; an
  identical rewrite raises nothing.
* Seeks: the modifier state takes part in seeks and snapshots. During a
  seek no events are raised; on completion the difference is reported
  (removed, changed, renewed, added).
* Deadlock is supported (`CModifierTableEntry`). Modifier names come from
  `ModifierNames` and exist on Dota only; on Deadlock `Modifier.getName()`
  is `null` and `getTypeId()` is the modifier subclass token.
* `GameEvent.getDescriptor()` returns the descriptor of an event, with its
  keys.
* `CombatLogEntry.getTypeId()` returns the numeric combat log type. On
  Source 1, `getType()` is `null` for a type the protobuf enum does not
  know; the id is still available.

### Fixes

* After a backward seek a string table can be smaller than before.
  `OnStringTableEntry` listeners were not told that the entries above the
  new size no longer exist, so mirrors kept stale entries. The new
  `OnStringTableTruncated` event reports the new entry count, before the
  entry events of the remaining entries.
* CS:GO replays: the deletion list of `PacketEntities` was ignored, so
  deleted entities (mostly dropped weapons, `DT_BaseWeaponWorldModel`, also
  ragdolls, chickens, planted C4) stayed alive until a later create reused
  their index or until the end of the replay. They are now deleted in the
  tick the server deletes them.
* Memory leak in JVMs that parse many replays: every run defined new lambda
  classes for all event listeners, which were never unloaded, until the JVM
  ended with `OutOfMemoryError: Compressed class space`. The classes are now
  created once per listener method and reused (#358, thanks to Howard Chung).

### clarity-protobuf 7.2

These changes also reach projects that stay on clarity 5.0 or 5.1, if their
build picks the newest clarity-protobuf 7.x, as Maven does.

* Synced with the current game versions: about 110 new fields and values,
  among them many in the Dota match metadata, and new Deadlock messages.
  `CDOTAUserMsg_InvalidCommand` and `CDOTAUserMsg_DismissAllStatPopups` are
  now delivered on Dota 2 Source 2.
* 35 fields that were `required` are `optional`, as in the games. A message
  without such a field no longer fails to parse; use the `has` methods to
  tell whether it is present.
* `CMsgPlaceDecalEvent` has its current layout. Valve reused several field
  numbers, so on current replays the old getters returned wrong values or
  nothing. In replays from before about August 2025 the new getters are wrong
  for the reused numbers.
* Deadlock definitions follow the current game:
  * `CMsgBulletImpact`: `getAbilityEhandle()`, `getImpactedEhandle()` and
    `getShooterEhandle()` replace the entity index getters, and
    `getImpactedBoneIndex()` replaces `getImpactedHitbox()`. In replays from
    before about August 2025 the handle getters still return an entity index.
  * `ChatMsgPingMarkerInfo`: the values 1 and 2 are swapped. Replays from
    before about February 2025 show the wrong one of the two names.
  * `PostProcessingGameStates`: 2 is `DoormanHotelVictim` and 3 is `Blinded`;
    before about August 2025 they meant `Blinded` and `ShivPossessed`.
  * `CCitadelUserMsg_PostProcessingAnim`: `getDelay()` replaces
    `getStartTime()`. Old replays carry a game time there.

## December 21, 2026: Version 5.1.0 released

### Breaking changes

* `EngineType.getExpectedFullPacketInterval()` is removed.
* Internals of the runners are no longer public: `LoopController`,
  `OnInputSource`, `InputSourceProcessor` (moved from `processor.reader`
  to `processor.runner`), `ControllableRunner.LockingLoopController` and
  `ControllableRunner.ResetStep`. `AbstractFileRunner.loopController` is
  no longer protected.
* `BaselineRegistry` (internal to `Entities`, though the class is public):
  `getEntityBaselineState` and `updateEntityBaseline` take the class id of
  the entity, and `clearEntity` is replaced by `clearEntityBaselines` and
  `clearEntityAlternateBaselineIndex`.

### New features

* Snapshot seek mode for `ControllableRunner`. `withSnapshotSeek(interval)`
  makes the runner snapshot the state of its processors during forward
  playback (at the end of tick 0 and then every `interval` ticks). A seek
  starts from the latest snapshot at or before the target, or from the
  current state for a forward seek that does not pass a newer snapshot.
  Seeks then reproduce linear playback exactly; this was verified on
  Dota, CS2, Deadlock and CS:GO. Full packets are never used in this
  mode. A tick must be played once before a snapshot covers it, so a
  first seek far ahead plays forward (0.3 s on Dota to 2.8 s on
  Deadlock for a whole replay). A snapshot takes about 0.6 to 3.7 MB
  (CS:GO 0.6, CS2 1.2, Dota 1.9 to 2.5, Deadlock 3.7) and is kept for the
  runner's lifetime, so one snapshot per 1800 ticks costs about 100 to
  270 MB for a full game.
* `withFullPacketSeek()` selects the previous behaviour and stays the
  default: seeks start from the last full packet at or before the
  target. It is fast, but only as exact as the replay's full packets:
  measured inexact on CS2 and Deadlock entities and on Dota and Deadlock
  string tables, and on old Dota replays it misses inactive entities.
  CS:GO replays have no full packets, so there every seek backwards
  replays from the start of the replay: exact, but slow, and the
  snapshot mode is the better choice for CS:GO. `Resources` cannot be
  rebuilt from full packets, so its spawn group manifests can be
  incomplete after a forward seek and stale after a backward seek. The
  mode is fixed before `runWith`.
* `SnapshotSupport`: processors that keep state across ticks implement
  it (`snapshot()`, `restore(Object)`, `restoreOrder()`) so that snapshot
  seeks roll their state back. `Entities`, the string tables,
  `Resources` and `PlayerInfo` do. Processors without it keep their
  state across a snapshot seek. See the interface's Javadoc for the
  contract. A snapshot seek raises only the `START` and `COMPLETE` reset
  phases (no `CLEAR`, `ACCUMULATE` or `APPLY`) and no
  `OnStringTableCreated` or `OnStringTableClear`. `OnStringTableEntry` is
  raised again for all entries of the restored string tables, and
  `OnPlayerInfo` is raised with `null` for players that no longer exist.
* `EntityState.vectorLengthPathIterator()` lists the paths of the vectors
  that have a length. `fieldPathIterator()` does not list them. The length
  is read with `getValueForFieldPath`.

### Performance

* `SimpleRunner` and `ControllableRunner` in snapshot mode no longer
  parse `CDemoFullPacket` unless an `@OnFullPacket` listener exists, and
  snapshot mode does not index full packets.

### Fixes

* The seek completion diff (`StateDifferenceEvaluator`, used for the
  entity updates after a seek and for an entity recreate) no longer
  matches field paths below a polymorphic pointer that selects a
  different serializer in the two states. Such leaves were reported as
  changed and are now reported as deleted and added, as in linear
  playback.
* The entity updates a seek raises on completion did not announce
  changed vector lengths. A listener that follows vector lengths through
  `OnEntityUpdated` (for example `m_aPlayers` of the Dota team entity, or
  `m_hMyWeapons` of a CS2 pawn) kept the length from before the seek. The
  same diff runs when an entity is recreated in linear playback, so the
  updates on seek completion and on a recreate now list the length paths,
  and all updated paths are in field path order.
  `StateDifferenceEvaluator.onPropertyChanged` also receives vector length
  paths. The `TREE_MAP` Source 2 state now keeps vector lengths too:
  `getInt`, `captureChanged` and `applyFrom` carry them, and `getObject`
  and `getValueForFieldPath` return the length for a vector path (0 for an
  unsized vector under a live parent) and the selected serializer for a
  pointer path.
* `Resources` no longer kills the runner thread on a full packet seek
  (`CNETMsg_SpawnGroup_ManifestUpdate for an unknown handle`,
  `CNETMsg_SpawnGroup_Load for an already existing handle`, seen on
  current Dota replays). It takes part in the reset: it keeps its state,
  and only while a full packet seek replays (from `CLEAR` to `COMPLETE`)
  a spawn group load replaces an existing manifest and a manifest update
  for an unknown handle is ignored. Linear playback and snapshot seeks still
  fail on such messages.
* Full packet seeks scanned for full packets only up to 1800 ticks (plus
  100) past the last one found, and missed a full packet on the target
  tick when another packet of that tick came first. CS2 and Deadlock
  write them every 3840 ticks, so a seek into unindexed territory
  started from a much older full packet, depending on seek order. The
  scan now starts where playback or the previous scan stopped and runs
  through the target tick, and the seek starts from the latest full
  packet at or before the target. This also fixes a
  `NullPointerException` on backward seeks in CS:GO replays.
* Entities that are inactive and absent from the
  `non_transmitted_entities` of a `CSVCMsg_PacketEntities` are deleted,
  as the game client does. Applies to replays that carry the field
  (recent Dota, CS2 and Deadlock); on Deadlock it removes entities that
  clarity kept after the client had deleted them (63 in #351), so
  listeners receive additional, earlier `OnEntityDeleted` events. With
  the field present the trailing deletion list is not read; replays
  without it behave as before. Parse cost is
  about 1 to 2 % higher.
* Per-entity baselines (`update_baseline`) now survive deletes of the
  entity, are only used for a create of the same class and are cleared
  on a full packet, as in the Dota client. Re-created Dota creeps had the
  wrong unit type, max health, level and bounty, and a create over an
  entity of a different class failed with `no field for class ... at ...`
  (#236, #284). 28 CS:GO replays that failed with
  `ArrayIndexOutOfBoundsException` or `Decoder id 26 has no decodeInto`
  now parse.
* `OnTickEnd` was raised twice for the current tick after a forward
  seek of 0 to 5 ticks.
* `CombatLog` raised the entries of the whole replayed range at the seek
  target. Entries of replayed ticks and of the target tick are now
  dropped.
* After a seek, entities that no longer exist were reported as left and
  deleted while still flagged active and existent.
* `ControllableRunner.seek` and `setDemandedTick` throw
  `IllegalArgumentException` for a negative tick.

## December 10, 2026: Version 5.0.2 released

### Fixes

* Current Dota replays failed with `field path component 4 cannot
  hold the value 128 (max is 127)` (#357). The list of available
  heroes per player now has 129 entries. Field path component 4 gets
  8 bits instead of 7; the bit is taken from component 0, whose limit
  drops from 2046 to 1022 (at most 254 seen across Dota, CS2 and
  Deadlock replays).
* Field path component 0 accepted index 2047, which overflowed into the
  sign bit of the packed field path.

### Performance

* Decoders are stored in the flat entity state layout, so the flat
  decode path no longer resolves the field for every update.
* Per-message-kind listener flags are cached when processing embedded
  messages.

## October 5, 2026: Version 5.0.1 released

### Fixes

* Entity filter: when a CREATE for a class rejected by the filter
  reused the index of an entity that passed the filter, the old entity
  was not deleted. The next update at that index was decoded with the
  old entity's class and failed with `no field for class ... at ...`
  (reported in odota/parser#95). Only affects runs with
  `withEntityFilter`.

## October 4, 2026: Version 5.0.0 released

Clarity 5.0 requires Java 21 and clarity-protobuf 7.0. Code that only
writes `@On*` event handlers mostly needs import updates. Code that
queries `Entities`, switches over `EngineId`, references the protobuf
runtime directly or works with the schema and state internals needs the
migrations below.

### Breaking changes

**Java 21 minimum**

The published jar no longer runs on Java 17. The model types are sealed
and dispatched with exhaustive `switch`, which needs source 21, and
javac couples that to target 21.

**Protobuf runtime relocated to `skadistats.clarity.protobuf`**

The protobuf runtime that `clarity-protobuf` vendors has moved out of
`com.google.protobuf`. Clarity no longer squats on that namespace, so it
can finally run alongside a stock `protobuf-java` in the same
application — on the classpath (previously
`IncompatibleClassChangeError`) and on the module path (previously a
split-package `LayerInstantiationException`).

Generated message classes have **not** moved — they remain in
`skadistats.clarity.wire.*`. An `@OnMessage` handler with a generated
message type in its signature needs no edit. Code that references the
runtime directly needs its imports rewritten; the compiler flags every
site:

| Old | New |
|---|---|
| `com.google.protobuf.ByteString` | `skadistats.clarity.protobuf.ByteString` |
| `com.google.protobuf.GeneratedMessage` | `skadistats.clarity.protobuf.GeneratedMessage` |
| `com.google.protobuf.ZeroCopy` | `skadistats.clarity.protobuf.ZeroCopy` |

To bridge clarity bytes into a stock protobuf 3.x message, wrap without
copying via `UnsafeByteOperations.unsafeWrap(ZeroCopy.extract(bs))`.

**Stream-based `Entities` query API**

The four legacy query methods have been replaced by one stream-returning
method and a static predicate factory. Two of the removed methods
(`getByPredicate`, `getByDtName`) silently picked the first match when
several entities were live, a recurring source of subtle bugs. The new
shape makes callers state the cardinality with a stream terminal
operation.

| Old | New |
|---|---|
| `entities.getAllByPredicate(p)` | `entities.stream().filter(p)` (a `Stream<Entity>` instead of an `Iterator<Entity>`) |
| `entities.getByPredicate(p)` | `entities.stream().filter(p).findFirst().orElse(null)` |
| `entities.getAllByDtName(name)` | `entities.stream().filter(Entities.byDtName(name))` |
| `entities.getByDtName(name)` | `entities.stream().filter(Entities.byDtName(name)).findFirst().orElse(null)` |

`Entities.stream()` yields the entities in ascending index order,
skipping empty slots. The helpers `skadistats.clarity.util.SimpleIterator`
and `skadistats.clarity.util.Iterators` have been deleted along with
them.

**CS2 naming**

The Source 2 Counter-Strike engine was called `CSGO_S2`, but CS:GO and
Counter-Strike 2 are distinct products. Names have been corrected
throughout:

* `EngineId.CSGO_S2` → `EngineId.CS2`, `EngineId.CSGO_S1` → `EngineId.CSGO`
  (`DOTA_S1`, `DOTA_S2` and `DEADLOCK` are unchanged)
* `engine.s1.CsGoS1EngineType` → `CsgoEngineType`,
  `engine.s2.CsgoS2EngineType` → `Cs2EngineType`,
  `PacketInstanceReaderCsGoS1` → `PacketInstanceReaderCsgo`
* `model.csgo.PlayerInfoType` → `model.cs.PlayerInfoType`
* clarity-protobuf wire packages: `wire.csgo.common.proto` →
  `wire.cs.common.proto`, `wire.csgo.s1.proto` → `wire.cs.csgo.proto`,
  `wire.csgo.s2.proto` → `wire.cs.cs2.proto`. Outer classes use
  plain-camel acronyms: `CSGOCommonGcMessages` → `CsCommonGcMessages`,
  `CSGOS1NetMessages` → `CsgoNetMessages`, `CSGOS2ClarityMessages` →
  `Cs2ClarityMessages`, etc.

Parsing is unchanged; downstream code updates imports and switch cases.

**Package layout**

Every horizontal concern now has the same `(root, s1, s2)` shape:

* new `skadistats.clarity.engine` for `EngineType`,
  `AbstractEngineType`, the concrete engine types (`engine.s1`,
  `engine.s2`) and the `PacketInstanceReader*` classes
* new `skadistats.clarity.state` for entity-state storage: `EntityState`,
  registries and field layout at the root, implementations in
  `state.s1` and `state.s2`
* schema types (`SendProp`, `SendTable`, `ReceiveProp`, `Serializer`,
  `Field`, `FieldType`, `FieldOp`, `S1DTClass`, `S2DTClass`, ...) move
  from `io.s1` / `io.s2` to `model.s1` / `model.s2`
* `io` keeps field reading only (`FieldReader`, `FieldChanges`,
  `MutationListener`, `S1FieldReader`, `S2FieldReader`, decoder
  factories)

The `@On*` handler parameter types (`Entity`, `FieldPath`, `GameEvent`,
`StringTable`, `DTClass`, `CombatLogEntry`) keep their packages. Code
that imported `EngineType` from `skadistats.clarity.model` or used
`model.engine.*`, `model.state.*` or `io.s1.*` / `io.s2.*` needs
import updates.

**Sealed model types**

* `DTClass permits S1DTClass, S2DTClass`, `FieldPath permits S1FieldPath,
  S2FieldPath`, `EntityState permits S1EntityState, S2EntityState`.
  Removed: `DTClass.evaluate(Function, Function)`, `DTClass.s1()`,
  `DTClass.s2()`, `FieldPath.s1()`, `FieldPath.s2()`.
  *Migration:* replace the escape hatches with an exhaustive `switch`,
  e.g. `switch (dtClass) { case S1DTClass s1 -> …; case S2DTClass s2 -> …; }`.
* `DTClass.getFieldPathForName(String)` and
  `DTClass.getNameForFieldPath(FieldPath)` are now static helpers taking
  the entity state, `DTClass.getFieldPathForName(dtClass, state, name)`,
  because S2 path resolution depends on the entity's current state.
  *Migration:* with an `Entity` at hand, use
  `entity.getFieldPathForName(name)` / `entity.getNameForFieldPath(fp)`.
* The engine-typed state methods (`write`, `decodeInto`, `applyMutation`,
  `getValueForFieldPath`) moved from `EntityState` to `S1EntityState` /
  `S2EntityState` with typed field path arguments. The static helpers
  `EntityState.getValueForFieldPath(state, fp)` and
  `EntityState.applyMutation(state, fp, mutation)` cover callers holding
  a plain `EntityState`. `S2AbstractEntityState` was merged into
  `S2EntityState`.
* `FieldReader` became the generic interface
  `FieldReader<D extends DTClass, FP extends FieldPath, S extends EntityState>`,
  and `FieldChanges` became `FieldChanges<FP extends FieldPath>`. The
  static `FieldReader.DEBUG_STREAM` moved to `FieldReader.Debug.STREAM`.
* `S2ModifiableFieldPath` was replaced by `S2FieldPathBuilder`, which is
  not itself an `S2FieldPath`; `FieldOp.execute` takes the builder.

**Smaller changes**

* The `with*` configuration methods of the file runners throw
  `IllegalStateException` once `runWith` has been called, instead of
  being silently ignored.
* Removed `ResetPhase.FORWARD`, which was never raised.
* Removed `UsagePointMarker.parameterClasses`, which was no longer read
  since the switch to typed event dispatch.
  *Migration:* delete the attribute from custom event annotations; the
  nested `Listener` interface defines the handler parameters.
* The annotation processor `EventAnnotationProcessor` was split into
  `ListenerValidationProcessor`, `ProvidesIndexProcessor` and
  `EventGenerationProcessor`; `DecoderAnnotationProcessor` is new. Builds
  that pick up processors via service discovery need no change; builds
  that name processors explicitly (`-processor`, Maven
  `<annotationProcessors>`) must list the new classes.
* `UsagePoint` is now sealed, and `EventListener` and `InitializerMethod`
  are final.
* The default entity state is now `FLAT` for both engines (previously
  `OBJECT_ARRAY` for Source 1 and `NESTED_ARRAY` for Source 2).
  `withS1EntityState` / `withS2EntityState` select the old ones.
* Strings decoded from the bit stream are no longer interned. Compare
  them with `equals`, not `==`.
* `BitStream32` and `BitStream64` were merged into a single concrete
  `BitStream`; `ClarityPlatform` no longer has the `VM_64BIT` flag or a
  pluggable bit stream constructor.
* `EntityStateFactory` and `ContextData` were removed; `Context` creates
  entity states and field readers.
* S2 pointer fields: `PointerField` → `PolymorphicPointerField`,
  `PointerDecoder` → `PolymorphicPointerDecoder`; single-serializer
  pointers now use the new `FixedPointerField` / `FixedPointerDecoder`.

### New features

**Per-class entity filter**

`withEntityFilter(Predicate<DTClass>)` on the file runners declares
which entity classes a consumer cares about before the parse starts.
Entities of rejected classes are skipped on the wire: no `Entity` is
allocated, no listener fires, and `entities.getByIndex(id)` returns
`null` for them. The default (no filter) behaves exactly as before.
Every decoder now has a `skip` counterpart to `decode`, enforced at
build time by the annotation processor, so skipping cannot desync the
bit stream.

**Primitive property accessors and sparse state snapshots**

`Entity` and `EntityState` gain `getInt`, `getLong` and `getFloat` (by
`FieldPath`, and on `Entity` also by property name) that read primitive
properties without boxing; on the flat entity states they allocate
nothing. Unset or differently-typed fields return `0`; the name-based
variants throw `IllegalArgumentException` for unknown properties, like
`getProperty`. `getObject` is the counterpart for non-primitive types.

```java
int health = hero.getInt("m_iHealth");
```

For handing entity changes to another thread (e.g. a UI),
`EntityState.captureChanged(state, fieldPaths, num)` captures only the
changed fields into an independent `StateDelta`. The receiving side
merges it into its own long-lived state with
`EntityState.applyFrom(state, delta, fp)` or `applyAll(state, delta)`
instead of taking a full `state.copy()` per update. In an
analyzer-shaped benchmark the per-update `copy()` accounted for ~78% of
all allocated bytes; clarity-analyzer now uses the delta path.

**Other additions**

* `withS1EntityState(S1EntityStateType)` and
  `withS2EntityState(S2EntityStateType)` select the entity-state
  storage: `FLAT` (default) or `OBJECT_ARRAY` for Source 1,
  `FLAT` (default), `NESTED_ARRAY` or `TREE_MAP` for Source 2.
* `withS2FieldPath(S2FieldPathType)` selects the S2 field path
  implementation; `LONG` is currently the only one.
* `ControllableRunner.setOnException(Consumer<Throwable>)` reports a
  crash of the runner thread without blocking in `seek()` / `tick()`.
* `Context.createEvent` returns the typed event, so the cast at the
  call site can go.
* `Resources.Manifest` and `Resources.Entry` have public getters for the
  parsed resource paths.

### Performance

`parse` workload of [clarity-bench](https://github.com/spheenik/clarity-bench)
(Ryzen 9 9950X, JDK 21.0.12), 4.0.3 against 5.0, each with its default
entity states (5.0: `FLAT` for both engines; 4.0.3: `OBJECT_ARRAY` /
`NESTED_ARRAY`):

| Engine | Replay               | wall-clock (4.0.3 → 5.0) | alloc/parse (4.0.3 → 5.0) |
|--------|----------------------|--------------------------|---------------------------|
| S2     | dota 8168882574      | 1828 → 1162 ms (-36%)    | 9.47 → 3.30 GB (-65%)     |
| S2     | dota 1560289528      | 470 → 273 ms (-42%)      | 3.63 → 0.66 GB (-82%)     |
| S2     | deadlock 19206063    | 1355 → 959 ms (-29%)     | 5.60 → 2.45 GB (-56%)     |
| S2     | cs2 liquid-betboom   | 1472 → 941 ms (-36%)     | 11.81 → 2.87 GB (-76%)    |
| S1     | dota S1 271145478    | 417 → 238 ms (-43%)      | 4.40 → 0.97 GB (-78%)     |

Most of this comes from the decoder and field-op dispatch rewrites, the
reader rewrite that removed the intermediate `WriteValue` records for
every state implementation, and dropping copy-on-write from the entity
states. The flat states account for 3-8% of the wall-clock and 8-13% of
the allocation gain on Source 2 compared to `NESTED_ARRAY` on 5.0.

The entity filter adds to that: in the OpenDota parser, filtering to
the classes it reads takes another 12-14% off the parse time on Dota
replays from 2023 to 2026.

### Fixes

* `ControllableRunner`: `seek()` and `tick()` no longer block forever
  once the runner thread has terminated (crash or `halt()`), including
  calls made after it ended; they throw `InterruptedException` with the
  runner's exception, if any, as cause. All waiters are woken, waits
  survive spurious wakeups, and `halt()` no longer races the thread's
  own cleanup.
* `Entities`: on demos with PVS visibility bits, an entity entering or
  leaving the client's view now raises `OnEntityEntered` /
  `OnEntityLeft` instead of silently flipping `Entity.isActive()`.
  After a seek, active-state changes of entities that survived the
  reset raise the same events.
* `Clarity.infoForFile` and `Clarity.metadataForFile` close the file
  they open.

### Documentation

* Javadoc for the user-facing API: runners, `Context`, sources, every
  `@On*` event annotation (when it fires, handler signature, attribute
  semantics), the built-in processors, the model and state types, and
  the `event` package for writing custom processors.
* `package-info.java` overviews for the public packages, including a
  minimal processor/runner example.

### Dependencies

* clarity-protobuf 7.0 (relocated protobuf runtime, CS2 package
  restructure).

## October 4, 2026: Version 4.0.3 released

**Fixes**

* fix #355: honor the `fixed8` encoder on all S2 field types. Recent
  Deadlock builds send `uint8`, `int8` and many enum and handle types
  (`MoveType_t`, `RenderMode_t`, `AnimationAlgorithm_t`, ...) as 8 raw
  bits; reading them as varints desynced the bit stream and failed with
  `Entity not found for update`. Thanks to @Rupas1k for the report.

## September 24, 2026: Version 4.0.2 released

**Fixes**

* fix #354: decode 32-bit `qangle_precise` QAngles as three raw floats.
  CS2 declares `CBodyComponentBaseModelEntity.m_angRotation` (used by
  `CFuncConveyor`) this way; decoding it with the precise encoding
  desynced the bit stream and failed with `decoder desync: vector length
  ... exceeds the structural maximum` on maps with conveyors (e.g.
  `rush_001`). Thanks to @LukasW1337.

## May 10, 2026: Version 4.0.1 released

**Fixes**

* fix #353: register S2 decoders for `CUtlBinaryBlock` (varint length +
  payload bytes) and `CGlobalSymbol` (null-terminated string). Both
  types previously fell back to the 32-bit varint decoder, under-reading
  the bit stream and causing `Entity not found for update at index N`
  on CS2 demos that exercise these field types (observed on builds
  10772+).
* fix: `CombatLogEntry` now exposes `heal_from_regen`.

**Dependency bumps**

* clarity-protobuf: `[6.0,7.0)` → `[6.1,7.0)`. Brings in
  `CCSUsrMsg_WeaponMagDrop` (CSGO_S2/389) and
  `CMsgDOTACombatLogEntry.heal_from_regen`.

## April 12, 2026: Version 4.0.0 released

**Breaking changes**

* typed event dispatch via `LambdaMetafactory`, and `Event` subclasses are
  now generated by an annotation processor.
  *Migration:* delete any hand-written `Event` subclass — the processor
  emits it from your `@Provides`/`@Initializer` declarations. Custom
  listener-invocation code (`listeners()`, `handleListenerException()`)
  is no longer needed.
* JPMS module declaration `com.skadistats.clarity`.
  *Migration:* if you consume clarity as a module, add
  `requires com.skadistats.clarity;` to your `module-info.java`.
* adapted to clarity-protobuf 6.0: several generated proto classes moved,
  notably `DOTACombatLog` was extracted out of `DOTAUserMessages`.
  *Migration:* re-import the affected proto classes; the Gradle/Maven
  dependency bumps to `clarity-protobuf:[6.0,7.0)` automatically.
* fix #289: `Source` is now `Closeable` and `ControllableRunner` exposes
  `join()`.
  *Migration:* you can drop any manual cleanup workarounds and use
  try-with-resources on `Source`.

**Fixes**

* fix #350, #351: `ResourceId_t` was falling back to the 32-bit varint
  decoder, under-reading the bit stream for values larger than 35 bits
  and desynchronising the entity decoder for the rest of the packet —
  causing either multi-minute hangs or `ArrayIndexOutOfBoundsException`
  in `ClientFrame.getEntity`. Now registered as a 64-bit varint decoder.
* fix #260: `LiveSource` watcher thread is terminated on close/stop, and
  the aborted flag is reset on reopen.
* fix: CSGO S1 temp entities; `TempEntities` processor scoped to DOTA_S1.
* fix: clean up `readCellCoord` and implement the low-precision path.

**New features**

* feat #322: `Clarity.headerForFile()` helper to read just the file
  header without iterating the demo.
* expose the S2 entity spawn group handle on `Entity`.
* expose `tracked_stat_id` and `modifier_purged_duration` on
  `CombatLogEntry`.

**Performance & hardening**

* replaced `sun.misc.Unsafe` with `VarHandle` for buffer access.
* Huffman field-op decoding via 8-bit lookup table; flattened `Event`
  listener storage; cached `classPattern` matches; partitioned
  `@OnEntityPropertyChanged` listeners by `DTClass`; interned strings
  from `readString()`.
* defensive caps on vector lengths and packed-long field-path limits;
  warn when baseline decoding has remaining bits; baseline-application
  errors now include the class name.

**Build**

* switched to the `nmcp` plugin for Maven Central Portal publishing;
  Gradle wrapper 8.14.4.

## December 16, 2025: Version 3.1.3 released

* fix #349: m_flRuneTime low and high value are null for 7.40

## October 29, 2025: Version 3.1.2 released

* fix #345: new type VectoWS

## September 21, 2024: Version 3.1.1 released

* fix #321: cleanup baselines when entity is deleted
* remove SimulationTimeDecoder, as it depends on ticks/second, and return uint32 instead

## September 14, 2024: Version 3.1.0 released

* add support for Deadlock
* update protobufs
* properly support HeroID_t type

## July 10, 2024: Version 3.0.6 released

* CS2 stopped sending deletions as well
* implemented a fix that should be backwards compatible
  (in replays that still have deletions, they are read)

## May 25, 2024: Version 3.0.5 released

Compatibility with patch 7.36

## April 19, 2024: Version 3.0.4 released

Workaround #311: Deletions are not encoded correctly. Maybe Valve removed them?

## April 06, 2024: Version 3.0.3 released

Fix clarity-examples #60: cannot determine last tick before engine type is known

## Febuary 15, 2024: Version 3.0.2 released

Some additional fixes to support PVS bits.

## Febuary 09, 2024: Version 3.0.1 released

Fix CS2: Arms Race Update

* add support for polymorphic pointers

## November 18, 2023: Version 3.0.0 released

Major release with a lot of new features:

* switched build system to Gradle
* raised minimum required JDK version to 17
* support for parsing CSGO 2 replays
* Protobuf structure improved

## April 21, 2023: Version 2.7.9 released

Compatibility with Dota 7.33 - The New Frontiers Update

## March 08, 2023: Version 2.7.8 released

Fix game events not correctly parsing.

## March 07, 2023: Version 2.7.7 released

Yesterday, Valve released "The Dead Reckoning" update.
This release adds a new "GameTime_t" data type to be able to parse new replays.
The protobufs have also been updated to 4.29.

## January 14, 2023: Version 2.7.6 released

Finally, protobufs have been updated to version 4.28.

You can use the new protobufs with older versions (they will use them automatically), 
however there have been some additions to the combatlog, and if you want to be able 
to access them, you need 2.7.6.

Also contains a performance update for `Util.arrayIdxToString()`, as well as dependency 
updates to bring everything to current versions.

Attention: Some dependencies could not be updated to their newest revisions, because they
rely on a minimum of Java 11. So it's quite possible that I will up the minimum
requirement to Java 11 in the near future as well. If you're still on 8, start working on it!

## October 7, 2022: Version 2.7.5 released

Improve on the incomplete fix from yesterday.

## October 6, 2022: Version 2.7.4 released

Fixes an issue with today's update, which introduced field path length 7.

## August 01, 2022: Version 2.7.3 released

Fixes an issue with console recorded replays on a bad connection, where more than one entity update needs to be deferred.

## July 27, 2022: Version 2.7.2 released

Fixes an issue with CSGO replays where entities with the same handle but different dtClass are created.

## August 4, 2021: Version 2.7.1 released

Fixes an issue where bytecode generated was not executable on an older JVM.

## July 27, 2021: Version 2.7.0 released

Version 2.7.0 brings support for running on JDK > 8.
Tested with 8, 11 and 16.

## June 24, 2021: Version 2.6.2 released

Contains a bugfix for replays with the new Nemestice update, as well as a fix for an NPE when using the LiveSource.
Sorry for the double jump in patch level.

## January 26, 2021: New releases and versioning model update!

Starting today, I will switch to a semantic versioning theme (MAJOR.MINOR.PATCH)

* MAJOR will probably not change in a long time
* MINOR will be increased when there are changes that I believe to be disruptive (and want you to test them first)
* PATCH will be for bugfixes, like we had with the latest 7.28 update.

Today, I made two releases:
* Version 2.5: this is simply the last snapshot as a release
* Version 2.6.0: the first version using the new scheme

There will be no bugfix releases for 2.5, so please migrate your code in a timely manner.

## Changes in 2.6.0

* lots of restructuring / code cleanup regarding the field update parsing code (should not be noticeable)
* package rename `skadistats.clarity.decoder` -> `skadistats.clarity.io` (global search/replace should suffice)
* package rename `skadistats.clarity.io.unpacker` -> `skadistats.clarity.io.decoder` (global search/replace should suffice)
* new event `OnEntityPropertyCountChanged`, which is raised when the amount of properties in an entity changed
* with ControllableRunner (seeking), improved `OnEntityUpdated` to only contain FieldPaths that have been changed
* small performance increase for BitStream
* added proper handling of a special case with Dota 2 console recorded replays, which would throw an exception before
