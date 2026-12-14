# Design

## Context

See proposal.md - Why. Relevant current state:

- `DialogImpl.restartIdleTimer()` is `stopIdleTimer(); startIdleTimer();`, both under the per-dialog `dialogLock`. `stopIdleTimer` does `Future.cancel(false)`, `startIdleTimer` does `executor.schedule(...)`.
- The executor is passed to the `DialogImpl` constructor (`protected DialogImpl(..., ScheduledExecutorService executor, TCAPProviderImpl provider, ...)`), so a test in package `org.mobicents.protocols.ss7.tcap` can choose it per dialog.
- The constructor reads `provider.getStack().getDialogIdleTimeout()` and calls `startIdleTimer()`; the timer task calls `provider.timeout(d)`.
- Existing test wrappers (`TCAPStackImplWrapper`, `TCAPProviderImplWrapper`) and the `load` group precedent (`Mtp3DeliveryQueueLoadTest`, run with `-Dgroups=load`).

## Goals / Non-Goals

**Goals:**
- Reproduce the contention in isolation: the schedule/cancel path on the shared queue, without SCCP/M3UA/network.
- Compare variants with the same workload: baseline (one pool of 4), sharded single-thread pools with remove-on-cancel, and later the lazy timer or a sweeper once implemented.
- Include a correctness leg so a faster but wrong timer cannot pass.

**Non-Goals:**
- Not a replacement for the end-to-end `map/load` measurement.
- Not implementing or choosing a fix.
- Not asserting absolute performance numbers in CI (hardware dependent); the test reports, and asserts only correctness.

## Decisions

1. **Microbenchmark on `DialogImpl`, not a full TCAP flow.** Build N `DialogImpl` objects directly (same package, protected constructor) and have M producer threads call `restartIdleTimer` on them (private: invoked by reflection, so no production change). Rationale: isolates exactly the lock/queue; the existing `Client`/`Server` harness would add SCCP and message-processing cost that hides the effect. Alternative considered: send real Begin/Continue/End through the harness - more realistic but slower and noisier; left to `map/load`.
2. **Executor injected per run.** A system property (e.g. `-Dtcap.bench.timer=pool4|shards:N`) selects what is passed to the dialog constructor: `Executors.newScheduledThreadPool(4)` (today's behavior) or N single-thread pools with `setRemoveOnCancelPolicy(true)` and round-robin assignment per dialog. Rationale: evaluates sharding with zero production changes. The lazy timer needs production code, so it is measured by running the same test against the patched build (flag `-Dtcap.idle.lazy`); the test must not depend on any flag existing.
3. **Measures per run:** achieved restarts/s; p50/p99/max latency of each `restartIdleTimer` call (nanoTime around the call, recorded in per-thread histograms and merged, to avoid adding contention); executor queue size sampled each second (`ThreadPoolExecutor.getQueue().size()`, summed over shards) and used heap after GC at the end. Results are printed as one summary line per run (CSV-friendly), so runs can be pasted into a table.
4. **Long enough run.** The garbage plateaus only after one idle timeout. Default idle timeout in the test is shortened (e.g. 10 s) and the run lasts at least 2x that; both configurable (`-Dtcap.bench.seconds`, `-Dtcap.bench.idle.ms`). A full-fidelity run uses the production 60 s.
5. **Correctness leg (separate test method, asserts).** (a) Quiet dialogs: no activity -> `provider.timeout(d)` is observed at about `idleTimeout` (not earlier, bounded lateness). (b) Busy dialogs: activity arrives more often than the idle timeout -> no timeout is observed. (c) Activity then silence -> timeout at about `lastActivity + idleTimeout`, not `firstActivity + idleTimeout`. Rationale: a lazy timer is the variant most likely to break these.
6. **Group `load`.** Skipped by the default build, run with `-Dgroups=load`, same as the MTP3 load test.

## Spike result (task 1.1)

No production seam is needed. `TcapIdleTimerFixture` (test sources) builds a `TCAPStackImpl` on a `java.lang.reflect.Proxy` stub of `SccpProvider` (the provider constructor only stores the factories), with a temp `persistDir`; because `setInvokeTimeout`/`setDialogIdleTimeout` need a started stack and the idle timeout can not be lower than the invoke timeout, it lowers the invoke timeout first. Dialogs are created with the protected `DialogImpl` constructor (same package) on the executor under test, `restartIdleTimer` is called through a `MethodHandle` resolved at class load (fails fast if renamed), and timeouts are observed with a `TCListener` proxy. Dialogs are not registered in the provider's map, which is irrelevant to the timer path. The default build runs the whole package through `testng-classes.xml`, so `tcap-impl/pom.xml` got the same `load` excluded-group property/profile as `mtp-impl`.

## Risks / Trade-offs

- [Building a `DialogImpl`/provider without a real SCCP stack may not be possible with the current wrappers] -> First task is a spike to find the lightest way (stub `SccpProvider`, or subclass overriding what the provider calls on timeout); if it needs a production seam, stop and discuss rather than adding one silently.
- [Reflection on a private method breaks silently if the method is renamed] -> Resolve the method once at startup and fail fast with a clear message.
- [Microbenchmark pitfalls: JIT warm-up, coordinated omission, noisy machine] -> Warm-up phase excluded from stats, fixed-concurrency closed loop documented as such, report hardware/JVM/run parameters with every result.
- [Result may not transfer to the real system] -> The benchmark ranks variants; the final number is confirmed once with `map/load` before and after the chosen fix.
