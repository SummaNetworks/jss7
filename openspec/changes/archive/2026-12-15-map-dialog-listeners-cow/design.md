# Design

## Context

`MAPProviderImpl.dialogListeners` is declared as `Collection<MAPDialogListener>` and initialised with `new FastList<MAPDialogListener>().shared()`. It is only used through `add` (`addMAPDialogListener`), `remove` (`removeMAPDialogListener`) and eleven for-each loops in the `deliver*` methods. Nothing casts it to `FastList`. The baseline in `map-dialog-listeners-benchmark/baseline.md` shows total dispatch throughput that does not scale with threads.

## Goals / Non-Goals

**Goals**
- Dialog event dispatch iterates the listeners without taking any shared lock.
- Same public behavior: listeners register, unregister and receive every event.

**Non-Goals**
- Changing `CAPProviderImpl` (same pattern; separate follow-up).
- Changing the listener API or dispatch order.

## Decisions

1. **`java.util.concurrent.CopyOnWriteArrayList`.** Reads are lock-free (they iterate an immutable array snapshot); writes copy the array under a lock. Listeners register once at start-up, so the O(n) write cost does not matter. The field type stays `Collection<MAPDialogListener>`, so no caller changes.
2. **Insertion order is preserved** (`ArrayList` semantics, like `FastList`), so listeners are still called in registration order.
3. **No feature switch.** The change is small, behavior-preserving and reversible by a code revert.
4. **Remove the unused `FastList` import and the dead commented `FastList.Node` loop** in `deliverDialogAccept`; `FastMap` stays.

## Risks / Trade-offs

- Snapshot semantics: a listener removed while an event is being dispatched may still receive that one event. Acceptable: listeners are long-lived services; the previous collection gave weaker guarantees under concurrent modification.
- The same listener registered twice is called twice, as before.
