# Proposal

## Why

`MAPProviderImpl.dialogListeners` is a `FastList<MAPDialogListener>().shared()`. Every `deliver*` method iterates it for each dialog event, and the shared list takes one global monitor per iteration. In the lab, 183-272 MTP3 workers were blocked in `deliverDialogRelease` at 7,000 + 3,500 req/s. The collection is read on every event and written only when a listener registers or unregisters, which is the textbook case for a copy-on-write list. A lab patch (`jss7-1.3.18-map-dialoglisteners.diff`) already confirms the approach; it needs to be ported to this branch.

## What Changes

- In `map/map-impl/.../map/MAPProviderImpl.java`, replace `new FastList<MAPDialogListener>().shared()` with `new java.util.concurrent.CopyOnWriteArrayList<MAPDialogListener>()`. The field stays declared as `Collection<MAPDialogListener>`.
- Remove the now unused `javolution.util.FastList` import and the dead commented-out `FastList.Node` loop in `deliverDialogAccept`. `FastMap` is still used and its import stays.
- Verified beforehand: no code casts the field to `FastList`; all uses are `add`, `remove` and for-each iteration.
- Compare against the baseline captured by `map-dialog-listeners-benchmark` and record the result.
- No configuration switch: the change is unconditional.

## Capabilities

### New Capabilities
<!-- None: observable behavior is unchanged. -->

### Modified Capabilities
<!-- None. Listeners still register, unregister and receive every dialog event. The change sets `skip_specs: true`. -->

## Impact

- Code: one field declaration and one import in `MAPProviderImpl.java`.
- Behavior: an iteration now works on a snapshot, so a listener removed during an in-flight event may still receive that one event; it never throws `ConcurrentModificationException`. Registration is O(n) per add/remove, irrelevant given how rarely it happens.
- Tests: the existing MAP functional suite must pass (listeners register and receive dialog events); the benchmark from `map-dialog-listeners-benchmark` must show the improvement.
- Depends on: `map-dialog-listeners-benchmark` (baseline must be captured on the unmodified code first).
- Out of scope: the identical pattern in `CAPProviderImpl` (`FastList.shared()`, same contention risk) is a candidate follow-up change; lab validation at 7,000 + 3,500 req/s remains the final acceptance.
