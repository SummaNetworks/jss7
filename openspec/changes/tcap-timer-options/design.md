# Design

## Context

See proposal.md - Why, and `openspec/changes/archive/2026-12-14-tcap-idle-timer-load-test/baseline.md` for the measurements (note: its `shards:16` runs inject the executors in the test; this change implements them in the provider).

Current state in `tcap/tcap-impl`:

- `DialogImpl.startIdleTimer/stopIdleTimer/restartIdleTimer` arm, cancel and re-arm one `IdleTimerTask` per dialog on the provider's shared `ScheduledThreadPoolExecutor(4)` (`TCAPProviderImpl._EXECUTOR`). `restartIdleTimer` is called for every TCAP message.
- `IdleTimerTask.run` takes `dialogLock`, calls `provider.timeout(d)` (listener notification) and then either re-arms (a listener acted: `idleTimerActionTaken`) or `release()`s the dialog.
- `TCAPProviderImpl.dialogs` (`ConcurrentHashMap<Long, DialogImpl>`) holds the structured dialogs: filled in `_getDialog` and, for dialogs created by the `DialogReplicator`, in the receive paths (`replicate(...)` then `dialogs.put`); removed in `release(d)`. Unstructured and preview dialogs are not timed by this mechanism.
- Timer executors: `_EXECUTOR` is created in `start()` and used by the four `new DialogImpl(...)` sites and by `createOperationTimer` (invoke timers); dialogs capture it at construction. Dialogs created by the `DialogReplicator` are built outside this class.
- Stack configuration (`TCAPStackImpl`) is persisted XML plus the `TCAPStack` API; the lab patches of this investigation use system properties.

## Goals / Non-Goals

**Goals:**
- Two independent switches selected by system properties (option A), default off and identical to today: sharded timer queues (`tcap.timer.shards`) and the sweeper (`tcap.idle.sweeper`).
- Keep the observable timeout semantics (specs: `tcap-dialog-idle-timeout`, `tcap-timer-executors`) and the keep-alive handshake.

**Non-Goals:**
- Persistent or management-plane configuration (option B), lazy re-arm, hashed-wheel timers, the ANSI stack. Not choosing the final mechanism: this change makes the candidates measurable for real and switchable.

## Decisions

1. **System properties read once in `TCAPProviderImpl.start()`.** `tcap.timer.shards` (int >= 1, default 0 = off), `tcap.idle.sweeper` (boolean, default false) and `tcap.idle.sweeper.tick.ms` (default 1000); invalid values -> default + warning. The values are kept in provider fields; `DialogImpl` reads the mode from its provider at construction. Rationale: no API/XML change, trivial to roll back, same style as the lab patches. Alternative: persisted stack attribute + `TCAPStack` getter/setter + JMX/CLI: more invasive and `tcap-ansi` has a separate copy; reconsider if the sweeper wins.
2. **Per-dialog state: `lastActivityNanos` and a sweep state `STOPPED / ARMED / HANDOFF`.** `System.nanoTime()` because a wall-clock step (NTP) would fire timeouts early or late (about 20-25 ns per call, accepted). Every caller of `restartIdleTimer` already holds `dialogLock` (verified: `DialogImpl` lines 560-562, 641-644, 705, 759-766, 814, 1462-1474, 1534-1649, 1680-1708), so the restart needs no lock of its own and is kept to the minimum: `lastActivityNanos` is written with `AtomicLongFieldUpdater.lazySet` (no StoreLoad fence) first, then the state is written only if it is not already `ARMED` (a volatile read is cheap). The two fields sit next to `dialogLock` (hot per-dialog line, no false sharing between dialogs). Mapping in sweeper mode: `startIdleTimer` sets the activity time and **unconditionally** `ARMED` (the shared timeout body calls it after "listener acted", from `HANDOFF`); `restartIdleTimer` as above (a restart after a stop re-arms, as today); `stopIdleTimer` sets `STOPPED`; nothing is scheduled. The existing guards stay: `startIdleTimer` returns for unstructured and preview dialogs, `stopIdleTimer` for unstructured ones, so those never touch the state. The scan uses the dialog's own `idleTaskTimeout` (captured at construction), not the stack value. Outside sweeper mode the code paths are the existing ones.
3. **One dedicated scheduler thread per provider** (`ScheduledThreadPoolExecutor(1)`, daemon, named, `scheduleWithFixedDelay(tick)`), created in `start()` and shut down in `stop()` only in sweeper mode, with a named daemon thread (small anonymous `ThreadFactory`) and `setExecuteExistingDelayedTasksAfterShutdownPolicy(false)`/`setContinueExistingPeriodicTasksAfterShutdownPolicy(false)`. It is not the shared timer pool, so a slow listener cannot delay the scan. The task body catches `Throwable` per dialog and per scan, because an exception would silently cancel a periodic task.
4. **Scan and handoff.** Each tick iterates `dialogs.values()` (weakly consistent, no lock). For a dialog in `ARMED` with `now - lastActivityNanos >= idleTimeout` it does `compareAndSet(ARMED, HANDOFF)` and submits a one-shot task to the shared executor (volume = number of timeouts, not of messages). The task takes `dialogLock` and re-checks: state is not `HANDOFF` -> return (stopped/released); not expired any more (activity raced the scan) -> back to `ARMED`, return; otherwise run the existing timeout body (`idleTimerActionTaken=false`, `provider.timeout(d)`, then restart if a listener acted, `release()` if not). The `HANDOFF` state also prevents a second submission by the next tick. Details that must hold: the `HANDOFF -> ARMED` reset happens under `dialogLock`; the timeout body keeps setting `idleTimerInvoked` true/false (`keepAlive()` depends on it) and keeps its `finally`; the handoff `execute` catches `RejectedExecutionException` (executor shut down by `stop()`) and the scan never throws; a release while `HANDOFF` is pending is safe because `setState(Expunged)` calls `stopIdleTimer`, so the task sees `STOPPED` and returns.
5. **Timeout body shared, not copied.** The body of `IdleTimerTask.run` that follows the lock is moved to a private method used by both modes, so keep-alive and release behave identically.
6. **Sharded timer queues in the provider only.** With `tcap.timer.shards=N` `start()` creates N `ScheduledThreadPoolExecutor(1)` with `setRemoveOnCancelPolicy(true)` (named threads), and a `timerExecutor()` helper returns a random shard (`ThreadLocalRandom`, no shared counter) for each new dialog and each invoke timer; `_EXECUTOR` points to shard 0 so any other user of the field keeps working; `stop()` shuts every shard down. Shards use a small anonymous `ThreadFactory` (daemon, named `Tcap-Timer-<i>`) and `setExecuteExistingDelayedTasksAfterShutdownPolicy(false)`, because after a plain `shutdown()` a `ScheduledThreadPoolExecutor` keeps running its pending delayed tasks (60 s idle timers) and its non-daemon threads alive; the default pool is left exactly as it is. **Dialogs built outside the provider** (the `DialogReplicator`, test wrappers) read the protected `_EXECUTOR`, which is shard 0, so in shard mode both `DialogImpl` constructors ignore the executor passed in and take `provider.timerExecutor()`; no audit of external code is needed and the dialogs stay balanced. `PrevewDialogData` keeps using `_EXECUTOR` (out of scope). With N unset, `_EXECUTOR` is `newScheduledThreadPool(4)` and `timerExecutor()` returns it. `DialogImpl` needs no change for this. Alternatives: a round-robin counter (a shared atomic per dialog/invoke; random is enough and was what the lab patch did), a hashed-wheel timer (new component).
7. **The two switches are orthogonal.** The sweeper's one-shot handoff tasks go through `timerExecutor()`, so with both on, notifications are spread over the shards; the sweeper scan thread is always its own thread.
8. **Registration is the contract with the map.** A structured dialog that is not in `dialogs` would never time out in sweeper mode. The tasks include an audit of every creation path and a test per path that can be driven in a test.

## Risks / Trade-offs

- [Timeouts up to one tick late] -> default 1000 ms against a 60 s idle timeout; tick configurable; specified and tested.
- [Sharding: N threads instead of 4, so a slow `onDialogTimeout` listener or a held `dialogLock` stalls 1/N of the timers; it also moves the invoke timers] -> N is the operator's choice (16 is only the lab value, to be swept in the benchmark); documented.
- [Dialogs built outside the provider (replicator) would all land on shard 0] -> the `DialogImpl` constructors use `provider.timerExecutor()` in shard mode (decision 6).
- [Sweeper-only mode: the invoke timers still use the old pool without remove-on-cancel] -> expected; the results must not attribute the invoke cost to the sweeper.
- [A dialog missing from `dialogs` never times out] -> audit + tests; the mode is opt-in and the benchmark/`map/load` comparison is done before any default change.
- [Scan is O(live dialogs) on one thread. The model scanned small entries (about 10 ns per dialog, 2 ms at 200,000); the real scan dereferences a large `DialogImpl` per dialog, perhaps 50-100 ns (10-20 ms at 200,000), and reads lines the message threads write] -> the fields sit next to `dialogLock`; the scan duration (average and maximum) is exposed as a debug log/metric and measured on the real stack; revisit if live dialogs reach millions.
- [A burst of expirations (traffic stops) submits many tasks at once] -> they run on the shared pool, like the timers that would have fired together today.
- [Race between the scan and a message] -> re-check under `dialogLock` (decision 4), covered by the correctness tests running in both modes.
- [Different thread runs the notification] -> same shared pool as before; listeners already have to tolerate timer threads.

## Migration Plan

1. Ship with the properties unset: behavior identical to today.
2. Enable on one node, one combination at a time (`-Dtcap.timer.shards=16`, `-Dtcap.idle.sweeper=true`, both), and compare with `map/load` (about 4,300 vs 4,700 dialogs/s is the reference) and the benchmark.
3. Rollback: remove the properties and restart.

## Resolved questions

- Do callers of `restartIdleTimer` hold `dialogLock`? Yes, all of them (lines in decision 2), so the sweeper-mode restart takes no lock of its own.
- `dialogIdleTimeout=0` is legal today and fires at once; with the sweeper it fires at the first tick, which is within the specified lateness bound.

## Registration audit (task 5.2, done against the code)

Every place that builds a `DialogImpl` in `tcap-impl/src/main`:

| Path | Registers in `dialogs`? | Test |
|---|---|---|
| `TCAPProviderImpl._getDialog` (all `getNewDialog` overloads, and the Begin receive path, which calls `getNewDialog(...)`) | Yes, `dialogs.put(id, di)` right after construction (structured only) | every sweeper test creates its dialogs this way (`TcapIdleTimerFixture.newRegisteredDialog()`) |
| `getNewUnstructuredDialog` (through `_getDialog`, `structured=false`) | No, by design: no idle timer exists for unstructured dialogs | `TcapTimerOptionsTest.unstructuredAndPreviewDialogsAreNeverTouched` |
| `DialogReplicator.replicate(...)` receive paths: `onMessage` Continue, End and Abort branches and `onNotice` | Yes, `replicate(...)` followed by `dialogs.put(id, di)` in each (the replicator builds the `DialogImpl` itself, with the provider's `_EXECUTOR`) | `TcapTimerOptionsTest.replicatedDialogIsRegisteredAndTimesOut` drives the `onNotice` path; the three `onMessage` branches have the same replicate-then-put code but need a full encoded SCCP data message and a live dialog state machine and are not driven from a test |
| `createPreviewDialog` / `getPreviewDialog` (preview mode, `DialogImpl` constructor with `PrevewDialogData`) | No, and not needed: preview dialogs are not timed by this mechanism (out of scope) | the same test checks that they are never put in sweeper state |
| Topic handler (`dialogs.get(dialogId)` only) | Creates nothing | - |

Result: no structured, non-preview dialog escapes the map. Two details found in the audit: a dialog is put in the map after its constructor returns (the constructor arms the idle state first, harmless because the scan only sees dialogs in the map); and a listener that sends a TC-END during the timeout makes the shared timeout body call `startIdleTimer` on an already released dialog (it sets `ARMED`, today it schedules a timer), harmless in sweeper mode because the released dialog is no longer in the map, so no second timeout is reported.
