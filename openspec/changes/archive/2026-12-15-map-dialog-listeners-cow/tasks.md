# Tasks

## 1. Implementation

- [x] 1.1 Replace `FastList<MAPDialogListener>().shared()` with `CopyOnWriteArrayList<MAPDialogListener>` in `MAPProviderImpl`, keeping the `Collection` declaration.
- [x] 1.2 Remove the unused `javolution.util.FastList` import and the dead commented `FastList.Node` loop.
- [x] 1.3 Confirm nothing casts `dialogListeners` to `FastList` (grep).

## 2. Verification

- [x] 2.1 Run the MAP unit/functional suite and confirm no regression: 29 failures, identical with and without the change (pre-existing, see `preexisting-test-failures.txt`).
- [x] 2.2 Re-run the JMH benchmark with the command in `map-dialog-listeners-benchmark/baseline.md` on a quiet machine.
- [x] 2.3 Write `results.md` in this change comparing against the baseline.
