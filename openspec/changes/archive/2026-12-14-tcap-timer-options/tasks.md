# Tasks

## 1. Configuration and lifecycle

- [x] 1.1 In `TCAPProviderImpl.start()` read `tcap.timer.shards`, `tcap.idle.sweeper` and `tcap.idle.sweeper.tick.ms` into provider fields (invalid shards -> off, invalid tick -> 1000, each with a warning naming the value). Verify with unit tests: all unset -> default behavior; `shards=abc`/`-3` and `tick=0`/`-5`/`abc` -> start succeeds, defaults used, warning logged.

## 2. Sharded timer queues

- [x] 2.1 Implement the shards in `TCAPProviderImpl`: N `ScheduledThreadPoolExecutor(1)` with remove-on-cancel, a named daemon `ThreadFactory`, `setExecuteExistingDelayedTasksAfterShutdownPolicy(false)`, `timerExecutor()` returning a random shard, `_EXECUTOR` = shard 0 when on, `timerExecutor()` used by the `new DialogImpl(...)` sites in `_getDialog` and by `createOperationTimer`, and every shard stopped in `stop()`; the default pool stays `newScheduledThreadPool(4)` untouched. Verify with tests: `shards=16` -> 16 named shard threads; unset -> none.
- [x] 2.2 In both `DialogImpl` constructors take `provider.timerExecutor()` instead of the executor passed in when shard mode is on (covers dialogs built by the replicator or tests). Verify with a test: a dialog built with the provider's default executor in shard mode arms its timer on a shard, and dialogs spread over several shards.
- [x] 2.3 Verify the shard behavior with tests: after many restarts on D live dialogs the shard queues hold at most D idle-timer tasks; the idle timeout and an invoke timeout fire at the configured time with `shards=16`; `stop()` with pending 60 s timers leaves no shard thread; `start()` after `stop()` creates fresh shards that work; the existing idle-timeout tests (`DialogIdleTest`, `DialogIdleEndTest`) and `TcapIdleTimerTimeoutTest` give the same results as before this change with the properties unset (compare with the pre-existing failures list).

## 3. Sweeper mode in the dialog

- [x] 3.1 In `DialogImpl` add `lastActivityNanos` (written with `AtomicLongFieldUpdater.lazySet`) and the `STOPPED/ARMED/HANDOFF` state next to `dialogLock`, with the mapping of design decision 2 (restart writes the time first and the state only if not `ARMED`; start sets `ARMED` unconditionally; keep the `!structured`/`previewMode` guards; nothing scheduled in sweeper mode), and move the timeout body of `IdleTimerTask.run` (including `idleTimerInvoked` and its `finally`) into a shared private method. Verify: with the properties unset the idle-timeout tests give the same results as before, and `keepAlive()` still sees `idleTimerInvoked`.

## 4. Sweeper scan and handoff

- [x] 4.1 Implement the sweeper task: named daemon scheduler thread with the after-shutdown policies off, `scheduleWithFixedDelay(tick)`, scan `dialogs.values()` using each dialog's own `idleTaskTimeout`, `ARMED -> HANDOFF` CAS, one-shot handoff through `timerExecutor()` catching `RejectedExecutionException`, the re-check under `dialogLock` (`HANDOFF -> ARMED` reset under the lock), `Throwable` contained per dialog and per scan, scan duration (average and maximum) exposed as a debug log/metric, stopped in `stop()`. Verify with tests in sweeper mode: no sweeper thread when off, one when on, none after `stop()` (also with pending handoffs) and a fresh one after a restart; quiet dialog times out between idle and idle + tick + margin; busy dialog never times out; timeout measured from the last activity; no second timeout while the first is handled; unstructured and preview dialogs are never touched.
- [x] 4.2 Cover keep-alive and failures. Verify with tests: a listener that sends a message during the timeout keeps the dialog alive and it is reported again only after another idle period; a listener that does nothing -> the dialog is released; a listener that throws on one dialog does not stop other dialogs or later scans; a listener that calls `release()` itself, or sends TC-END, during the timeout gives no second timeout and no exception; a stopped (TC-END) but unreleased dialog is never reported, same as today; the timeout and release statistics counters are the same in both modes.

## 5. Combinations and registration audit

- [x] 5.1 Make `TcapIdleTimerFixture` start the provider with any combination of the properties (set and restore them around `start()`) and create dialogs through the provider so they are registered in `dialogs` (the fixture builds `DialogImpl` directly today, which sweeper mode would never see); run `TcapIdleTimerTimeoutTest` in the four combinations (default, shards, sweeper, both), plus a short-tick lateness test (`tick.ms=200`). Verify: all pass in the four combinations on Java 8.
- [x] 5.2 Audit every path that creates a structured `DialogImpl` (`_getDialog`, the `DialogReplicator` receive paths, Begin processing) and confirm each registers it in `dialogs`; add a test for each path that can be driven from a test and document the rest. Verify: the audit result is in design.md and the tests pass.

## 6. Measurement

- [x] 6.1 Add provider-driven variants (`shards-real`, `sweeper-real`, `both-real`) to `TcapIdleTimerLoadTest` (same workload and output line as the others, plus the sweeper scan time). Verify: each run prints its summary line with `timeouts=0`.
- [x] 6.2 Run default (`pool4`), `shards-real` with N in {1, 2, 4, 8, 16, 32}, `sweeper-real` and `both-real` on Java 8 with the baseline parameters (10,000 dialogs, 22,500 restarts/s, 60 s idle, 150 s), plus a sweeper run with 200,000 dialogs to measure the real scan cost; save the table and environment as `results.md` in this change; compare with the injected-executor and model results of `baseline.md` and do not attribute the invoke-timer cost of sweeper-only mode to the sweeper. Verify: `results.md` exists with the summary lines.

## 7. Documentation

- [x] 7.1 Document the three properties, defaults, the combinations, the sweeper lateness bound, the shard thread trade-off and the rollback in the Javadoc of `TCAPProviderImpl` and, if the docs already list TCAP properties, in the TCAP section of `docs/`. Verify: the documented names and defaults match the code (grep), and the docs build if they were touched.

## Workflow follow-up

- Compare each combination with `map/load` on the same hardware (default, shards, sweeper, both).
- Decide which mechanism to keep with `results.md` and `map/load`, and only then consider a persistent configuration (option B).
- Archive the change after review.
