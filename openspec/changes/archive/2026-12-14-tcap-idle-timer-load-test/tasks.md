# Tasks

## 1. Spike: build dialogs in isolation

- [x] 1.1 Find the lightest way to construct a `TCAPProviderImpl`/`TCAPStackImpl` and `DialogImpl` in a test without a real SCCP stack (stub `SccpProvider` or the existing wrappers) and verify with a throwaway test that `restartIdleTimer` can be invoked by reflection and that `provider.timeout(d)` fires after the idle timeout. Record the chosen approach in design.md; if a production seam is needed, stop and raise it instead of adding it.

## 2. Benchmark harness

- [x] 2.1 Add the `load`-group TestNG class with the executor selection (`pool4` and `shards:N` with remove-on-cancel), N dialogs and M producer threads, warm-up, and configurable duration / idle timeout; verify it runs with `mvn -pl tcap/tcap-impl test -Dgroups=load -Dtest=<Class>` and is skipped by a plain `mvn -pl tcap/tcap-impl test`.
- [x] 2.2 Add the measurements (restarts/s, p50/p99/max latency, queue size per second, heap after GC) and the one-line summary output; verify a run prints a summary line for each executor variant.
- [x] 2.3 Document the properties and how to run it (class Javadoc, like `Mtp3DeliveryQueueLoadTest`); verify the documented command runs as written.

## 3. Correctness leg

- [x] 3.1 Add the tests for quiet dialog timeout, busy dialog no timeout, and timeout measured from the last activity; verify they pass on the current (unchanged) production code.
- [x] 3.2 Verify the tests detect a wrong timer, by checking that they fail against a temporary copy of the timer that does not restart on activity (do not commit that copy).

## 4. Baseline

- [x] 4.1 Run the benchmark on the current code for `pool4` and `shards:16`, for a full-fidelity 60 s idle timeout, and save the summary lines and environment (CPU, JVM, parameters) in the change folder as `baseline.md`; verify the `pool4` run reproduces the contention (high p99, queue growing to about rate x idle timeout).

## Workflow follow-up

- Use the baseline to decide between lazy re-arm, shards and a sweeper in a follow-up change.
- Confirm the chosen fix once with `map/load` (about 4,300 vs 4,700 dialogs/s).
- Archive the change after review.
