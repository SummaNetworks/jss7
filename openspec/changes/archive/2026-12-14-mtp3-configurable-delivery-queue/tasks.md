# Tasks

## 1. Queue capacity property

- [x] 1.1 Add a package-private static parser for `mtp3.executor.queue.size` in `Mtp3UserPartBaseImpl` (constant for the key, default 1000) that returns the default and logs a warning for missing-invalid values (`<= 0`, non-numeric). Verify with `Mtp3QueueSizePropertyTest` covering unset, valid, `0`, negative and non-numeric values.
- [x] 1.2 Use the parser in `buildCachedLQExecutor`, replacing the current `Integer.getInteger(...)` call. Verify with a test that `start()` with `mtp3.executor.type=CACHED_LQ` and `mtp3.executor.queue.size=0` succeeds and the queue capacity is 1000.
- [x] 1.3 Document `mtp3.executor.queue.size` (default, validation, sizing rule `rate x tolerable latency`) in the Javadoc next to the executor-type constants. Verify the Javadoc builds (`mvn -pl mtp/mtp-impl javadoc:javadoc` or equivalent) without new warnings.

## 2. Pool sizing

- [x] 2.1 Change `buildCachedLQExecutor` to `core = max = deliveryTransferMessageThreadCount` and call `allowCoreThreadTimeOut(true)`. Verify with a test asserting `getCorePoolSize() == getMaximumPoolSize() == N`, `allowsCoreThreadTimeOut()` is true, and queue capacity equals the configured size.
- [x] 2.2 Test the growth behavior: with workers blocked on a latch, submitting k < N tasks yields k threads and an empty queue; submitting N + m tasks yields N threads and m queued tasks. Verify the tests pass.
- [x] 2.3 Test idle shrink with a small keep-alive (package-private override or reflection on the executor) and verify the pool size returns to 0 and grows again on demand.

## 3. Rejection handling and metrics

- [x] 3.1 Implement the rejected-execution handler (package-private factory) that drops the message, increments an `AtomicLong` field, never throws, and logs at error level on the 1st drop and every 1000th with queue size and total. Verify with a unit test that saturates the pool and asserts no exception, the counter value, and log lines only for drops 1, 1000 and 2000 out of 2001 (log4j in-memory appender).
- [x] 3.2 Install the handler in `buildCachedLQExecutor`. Verify that calling `sendTransferMessageToLocalUser` on a saturated user part returns normally and does not throw to the caller.
- [x] 3.3 Register the dropped-message counter in `enableMetrics(MeterRegistry)` using a `SimpleMeterRegistry` in the test. Verify the registry value equals the number of drops, including drops that happened before `enableMetrics` was called.

## 4. Load tests

- [x] 4.1 Add a saturation load test (`Mtp3DeliveryQueueLoadTest`): several producer threads submit far more messages than `N + queueSize` while workers are blocked. Verify no producer sees an exception, thread count never exceeds N, queue size never exceeds capacity, and `executed + dropped == submitted` once workers are released.
- [x] 4.2 Add a recovery load test: after saturation and drain, submit a new batch below capacity. Verify every message is delivered and the dropped counter does not change.
- [x] 4.3 Add a sustained-throughput load test with fast workers and a bounded duration (for example 10 s) comparing the old (`N/2..N`) and new (`N..N`) configurations. Verify the new configuration reaches N threads and reports no drops at a rate below capacity.
- [x] 4.4 Tag the load tests (JUnit category or TestNG group `load`) and configure the module build so the default `mvn test` skips them and `mvn test -Dgroups=load` (or the equivalent property) runs them. Verify both commands behave as described.

## 5. Final verification

- [x] 5.1 Run the full `mtp-impl` unit test suite and the load tests together and verify they pass; run `openspec validate mtp3-configurable-delivery-queue --strict`.

## Workflow follow-up

- Archive the change after the project's review requirements are satisfied.
- Verify the archived result.
