## Why

Newer Source 2 replays (Dota from about #357 on, CS2, Deadlock) carry `non_transmitted_entities` (field 19) in `CSVCMsg_PacketEntities`. The real client (decompiled from Dota's `libengine2.so`) uses it to decide which entities that were not transmitted in a frame still exist: after applying a packet it deletes every entity that is neither transmitted nor listed as non-transmitted ("deleting entity %d %s due to reconcile issue!"). When field 19 is present the client also does not read the trailing deletion list. Clarity ignores field 19, so it keeps entities the client has deleted: on Deadlock #351 that is 63 distinct entities (`CCitadel_Bounce_Pad`, `CCitadel_GuidedArrow_OwlModel`), up to 13 at a time. Dota #357 and CS2 #350 have none.

## What Changes

- Decode `non_transmitted_entities` (format: `header_count` records of UBitVar index delta plus one flag bit).
- Keep the non-transmitted set per applied tick, as the client does: the set for a packet starts from the set at its `delta_from` tick (empty for a non-delta packet); flag 1 adds the entity, flag 0 removes it.
- After a packet with field 19 is applied, delete every entity that is inactive after the packet and is not in its non-transmitted set, raising the usual deleted events.
- When field 19 is present, do not read the trailing deletion list. Replays without field 19 keep today's deletion handling unchanged.
- `outofpvs_entity_updates` (field 23) stays unimplemented: no replay at hand contains a record.

## Capabilities

### New Capabilities
- `entity-reconcile`: which entities survive a packet-entities update in replays that carry the non-transmitted list, matching the game client.

### Modified Capabilities

## Impact

- `processor/entities/Entities.java` (apply path, deletion handling), the field reader that decodes deletions, `state/` for the per-tick sets.
- Linear playback on newer CS2/Dota/Deadlock replays: entities the client deletes disappear, with deleted events.
- Interacts with `seek-snapshots`: the per-tick non-transmitted sets are part of the `Entities` snapshot.
- `dev/valuehash` and `dev/seekcheck` baselines change for Deadlock; they must not change for replays without field 19.
