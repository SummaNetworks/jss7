# Proposal

## Why

The `CACHED_LQ` executor in `Mtp3UserPartBaseImpl` (`buildCachedLQExecutor`) hard-codes a 1000-slot queue and uses `corePoolSize = N/2`, `maximumPoolSize = N`. With a `ThreadPoolExecutor`, threads above `corePoolSize` are only created once the queue is full, so enlarging the queue would leave half of the configured threads unused and increase delivery latency. When the queue and pool are both saturated, the default `AbortPolicy` throws `RejectedExecutionException` into the caller (the M3UA/SCTP reader thread), which `sendTransferMessageToLocalUser` does not catch. The queue size must be tunable per deployment, and saturation must be handled in a controlled, observable way.

## What Changes

- Make the `CACHED_LQ` queue capacity configurable through the `mtp3.executor.queue.size` system property (default `1000`).
- Validate the property: a missing, non-numeric, zero or negative value falls back to the default and logs a warning, so `start()` never fails because of a bad value (`Integer.getInteger` alone returns `0`/negative values, and `new LinkedBlockingQueue<>(0)` throws `IllegalArgumentException`).
- Change the pool sizing of the `CACHED_LQ` executor to `corePoolSize = maximumPoolSize = N` with `allowCoreThreadTimeOut(true)`, so the pool grows to N threads before queueing and shrinks when idle.
- Install a custom `RejectedExecutionHandler` that drops the message, never throws into the caller, keeps a counter of dropped messages, and logs at error level rate-limited (first drop, then every 1000th).
- Expose the dropped-message counter through Micrometer when `enableMetrics(MeterRegistry)` is called.
- Add unit tests (property validation, pool sizing, rejection behavior) and load tests (saturation, drop accounting, recovery).

## Capabilities

### New Capabilities
- `mtp3-message-delivery`: How `Mtp3UserPartBaseImpl` delivers incoming MTP3 transfer messages to local users through the `CACHED_LQ` executor: queue capacity configuration, thread pool sizing, and saturation (rejection) behavior.

### Modified Capabilities
<!-- None: there are no existing specs under openspec/specs/. -->

## Impact

- Code: `mtp/mtp-impl/src/main/java/org/mobicents/protocols/ss7/mtp/Mtp3UserPartBaseImpl.java` (`buildCachedLQExecutor`, `enableMetrics`).
- Tests: new test classes under `mtp/mtp-impl/src/test/java/org/mobicents/protocols/ss7/mtp/` (the module already depends on JUnit and TestNG).
- Configuration: new documented behavior for `mtp3.executor.queue.size`; no new dependencies (Micrometer is already used).
- Behavior change (**BREAKING** for `CACHED_LQ` users only): under saturation, messages are now dropped with a log and a counter instead of raising `RejectedExecutionException` to the network thread. Other executor types (`FIXED`, `FORK_JOIN`, `CACHED_SQ`) are not changed.
- Out of scope: `SLS`-based ordering, back-pressure strategies such as `CallerRunsPolicy`, and changes to the other executor types.
