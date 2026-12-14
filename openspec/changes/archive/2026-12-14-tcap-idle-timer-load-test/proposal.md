# Proposal

## Why

On every TCAP message `DialogImpl.restartIdleTimer` cancels the idle timer and schedules a new one on the provider's single `ScheduledThreadPoolExecutor(4)`. Cancelled tasks stay in its queue until they expire (up to 60 s) and every schedule/cancel of every dialog takes the queue's one lock: about 3,990 s blocked per minute at 4,500 dialogs/s. A lab patch (lazy idle timer + sharded timer queues with remove-on-cancel) moved the MAP limit from ~4,300 to ~4,700 dialogs/s, but there is no repeatable test that measures the problem or the effect of each candidate fix, so the choice of fix (lazy re-arm, shards, sweeper, ...) cannot be made on evidence.

## What Changes

- Add an in-JVM microbenchmark/load test for the TCAP dialog idle timer path, in the existing `load` TestNG group (skipped by the default build), following `Mtp3DeliveryQueueLoadTest`.
- The test drives many dialogs from many threads through `restartIdleTimer` and reports throughput, p50/p99 latency of the call, timer-queue size and heap, and checks that quiet dialogs still time out and busy dialogs do not.
- The test lets the timer executor be chosen per run, so today's single pool and the sharded variant can be compared without production changes.
- No production code changes.

## Capabilities

### New Capabilities
<!-- None: test tooling only, no spec-level behavior changes. -->

### Modified Capabilities
<!-- None. The change sets `skip_specs: true`. -->

## Impact

- New test class(es) under `tcap/tcap-impl/src/test/java/org/mobicents/protocols/ss7/tcap/`.
- Possibly a small test helper to build a provider/stack without a real SCCP stack (see design).
- No change to the default build, runtime behavior, APIs or dependencies.
- Out of scope: implementing any fix (lazy timer, shards, sweeper), the invoke timers in `InvokeImpl`, `PrevewDialogData`, and the end-to-end `map/load` run (done manually before/after).
