## 1. Decoding

- [x] 1.1 Decode `non_transmitted_entities` records (UBitVar index delta, flag bit) in the field reader; unit test against a captured message from Deadlock #351

## 2. Reconcile

- [x] 2.1 `Entities`: per-tick non-transmitted sets (base lookup, diff, trim), cleared on reset CLEAR
- [x] 2.2 After applying a packet with field 19, queue deletions for entities neither transmitted nor in the set; skip and log when the base set is missing
- [x] 2.3 Skip the trailing deletion list when field 19 is present; keep the old path otherwise

## 3. Verification

- [x] 3.1 `dev/valuehash` unchanged on replays without field 19 (dota/s2/normal, a CS:GO S1 replay) and on Dota #357 and CS2 #350
- [x] 3.2 Deadlock #351: exactly the 63 known ghost entities (`CCitadel_Bounce_Pad`, `CCitadel_GuidedArrow_OwlModel`) are deleted, with deleted events; nothing else changes
- [x] 3.3 `dev/seekcheck` on Deadlock: the "missing inactive" counts after full-packet seeks drop accordingly
- [x] 3.4 If `seek-snapshots` is implemented first, add the per-tick sets to the `Entities` snapshot; otherwise record it as a task there
- [x] 3.5 Code review
