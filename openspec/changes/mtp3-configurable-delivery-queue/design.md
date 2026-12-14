# Design

## Context

`Mtp3UserPartBaseImpl.start()` selects the delivery executor from the `mtp3.executor.type` property. `CACHED_LQ` (`buildCachedLQExecutor`) builds a `ThreadPoolExecutor` with `core = N/2`, `max = N` (N = `deliveryTransferMessageThreadCount`), a 60 s keep-alive and a `LinkedBlockingQueue(1000)`. See proposal.md for motivation.

`ThreadPoolExecutor.execute()` decides in this order:

```
threads < core ?          -> new thread runs the task (even if other threads are idle)
queue.offer(task) ok ?    -> queued
threads < max ?           -> new thread runs the task directly (queue stays full)
otherwise                 -> RejectedExecutionHandler
```

Consequences for the current setup: threads between N/2 and N only appear after the queue holds 1000 messages, and the default `AbortPolicy` throws `RejectedExecutionException` into the reader thread, because `sendTransferMessageToLocalUser` does not catch it. Messages are submitted without SLS affinity, so no ordering guarantee exists to preserve. `enableMetrics` wraps `msgDeliveryExecutor` with `ExecutorServiceMetrics.monitor`.

## Goals / Non-Goals

**Goals:**
- Tune queue capacity per deployment without a code change.
- Reach N threads before queueing, bounded by N.
- Make saturation non-fatal for the caller and observable.

**Non-Goals:**
- Changing `FIXED`, `FORK_JOIN` or `CACHED_SQ`.
- Making the thread count itself configurable (existing TODO).
- Adding back-pressure to the network layer.

## Decisions

**1. `core = max = N` with `allowCoreThreadTimeOut(true)`.**
The pool then grows from 0 to N, one thread per incoming task while below N (idle threads are not reused during this ramp-up, which is cheap), and queues only afterwards. Idle threads die after 60 s and are recreated on demand.
Alternatives: keep `N/2..N` (a large queue would leave threads unused); a Tomcat-style queue that refuses `offer()` while `threads < max` (more code for the same result); `prestartAllCoreThreads()` (removes warm-up, but is defeated by `allowCoreThreadTimeOut`; can be added later if first-burst latency matters).

**2. Bounded queue, size from `mtp3.executor.queue.size`, validated.**
A bounded queue keeps worst-case queueing latency at about `queueSize / throughput`; an unbounded queue never rejects, ignores `max`, and risks OOM with stale messages. Parsing uses `Integer.getInteger` and falls back to 1000 with a warning when the value is `<= 0` (a `LinkedBlockingQueue(0)` throws `IllegalArgumentException`). A non-numeric value already yields the default from `Integer.getInteger`, but gets no warning, so the raw string is read with `System.getProperty` and parsed explicitly to log the invalid value. The parsing is a package-private static method so it can be unit-tested without starting the stack.

**3. Custom `RejectedExecutionHandler` that drops, counts and logs.**
It increments an `AtomicLong` held as a field of `Mtp3UserPartBaseImpl`, logs at error level on the 1st drop and every 1000th (queue size and total in the message), and never throws. Dropping is chosen over `CallerRunsPolicy` because running delivery on the SCTP/M3UA reader thread would stop link reads and could trigger heartbeat timeouts and link flaps; a dropped message only causes a timeout at the peer. Logging is count-based as in the original proposal; time-based limiting is a possible refinement.
The handler is built by a package-private factory so tests can exercise it directly.

**4. Micrometer counter in `enableMetrics`.**
`enableMetrics(MeterRegistry)` registers a plain `Counter` (name `mtp3_delivery_rejected`), increments it by the number of drops already counted, and from then on the rejection handler increments it too. Both steps run under a small lock so no drop is lost or counted twice; the lock is only taken on the drop path, which is already cold. A `FunctionCounter` was rejected because it requires `java.util.function.ToDoubleFunction`: the IDE compiles the 1.7-level modules with `--release 7`, where that package does not exist. The existing executor monitoring is unchanged.

**5. Tests.**
- Unit tests (JUnit, in `mtp-impl`): property parsing (unset, valid, 0, negative, non-numeric); executor configuration (core = max = N, `allowsCoreThreadTimeOut`, queue capacity); rejection handler (no exception, counter, log frequency using a log4j in-memory appender or a counting wrapper); burst below N creates one thread per task.
- Load tests: submit tasks far above N + queue capacity from several producer threads with workers blocked on a latch. Assert: no exception reaches producers, `executed + dropped == submitted`, threads never exceed N, queue never exceeds capacity, and after releasing the workers a new batch is fully delivered. Load tests run with a bounded duration and are tagged so they can be excluded from the default quick build (see tasks.md).

## Risks / Trade-offs

- [Message loss under saturation is now silent apart from log and metric] -> The counter and rate-limited error log make it alertable; capacity is documented as `rate x tolerable latency`.
- [Behavior change for `CACHED_LQ`: the pool is larger earlier, with more context switching if N is oversized] -> Bounded by N, which is already configured; default N is unchanged.
- [Thread re-creation after 60 s idle adds latency to the first burst] -> Acceptable for sustained SS7 traffic; `prestartAllCoreThreads()` is a documented fallback.
- [`ExecutorServiceMetrics.monitor` replaces the executor with a wrapper, so tests must inspect the executor before `enableMetrics`] -> Tests read the pool through the package-private builder result.
- [Load tests are timing-sensitive] -> Use latches rather than sleeps for synchronization and wide margins on assertions.

## Migration Plan

No data migration. Deployments that set no property keep a 1000-slot queue and see only the pool-sizing and rejection-handling changes. Rollback is a normal code revert; operators can approximate the old queueing behavior by selecting another `mtp3.executor.type`.

## Open Questions

- Which metric name and tags does the operations team want for the dropped counter? (Does not change the spec.)
