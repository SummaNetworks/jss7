# Proposal

## Why

On every TCAP message `DialogImpl.restartIdleTimer` cancels the dialog idle timer and schedules a new one on the provider's shared `ScheduledThreadPoolExecutor(4)`; the invoke timers use the same pool. Cancelled tasks stay in its queue until they expire (up to 60 s) and every schedule/cancel takes the queue's one lock. The measurements of `tcap-idle-timer-load-test` (`baseline.md`, Java 8, 22,500 restarts/s, 60 s idle) show about 1.35 M cancelled tasks (128 MB) in the queue and a p99 of 5.6 us per restart; the same run with 16 single-thread queues with remove-on-cancel gives a 10,000-entry queue (36 MB) and a p99 of 1.0 us, and a model of a sweeper gives a p99 of 0.2 us. Which mechanism to keep is not decided: the candidates need to exist for real, behind switches, so they can be compared on the real stack (`map/load`) and rolled back by configuration.

## What Changes

Two **independent, opt-in** system properties, read once when the TCAP provider starts. With both unset the runtime behavior is identical to today.

- `tcap.timer.shards=N` (N >= 1): the provider's timers (dialog idle timers and invoke timers) run on N single-thread timer queues with remove-on-cancel, each dialog/invoke picking one at random, instead of the shared pool of 4. Unset, `0` or invalid = today's pool.
- `tcap.idle.sweeper=true`: a structured dialog arms no idle timer; each TCAP message only records the time of the last activity. One dedicated thread scans the provider's dialog map every tick (`tcap.idle.sweeper.tick.ms`, default 1000) and hands the dialogs idle for at least the dialog idle timeout to an executor, which runs the existing timeout flow (listener notification, keep-alive handshake, release). Unset or `false` = today's per-dialog timers.

The four combinations are valid: default, shards only, sweeper only, and sweeper + shards (the only one where neither timer type uses the contended queue).

- Invalid property values fall back to the defaults with a warning; they never prevent the provider from starting.
- Extend the correctness tests and the benchmark of `tcap-idle-timer-load-test` to run the combinations.
- Out of scope: persistent/management configuration (stack XML attribute, `TCAPStack` API, JMX/CLI), the lazy re-arm, hashed-wheel timers, preview-mode dialogs, and the ANSI TCAP stack (`tcap-ansi`).

## Capabilities

### New Capabilities
- `tcap-dialog-idle-timeout`: when a structured TCAP dialog is reported as timed out for lack of activity, and the opt-in sweeper mode with its configuration and failure behavior. No existing spec covers it.
- `tcap-timer-executors`: the opt-in sharded timer queues: configuration, that cancelled timers do not accumulate, that timer semantics are kept, and shutdown.

### Modified Capabilities
<!-- None: the default behavior is unchanged. -->

## Impact

- `tcap/tcap-impl`: `TCAPProviderImpl` (properties, shards, sweeper, `stop()`), `DialogImpl` (sweeper mode), test sources.
- Depends on the fixture and benchmark of the `tcap-idle-timer-load-test` change (now archived).
- No API, wire-format, XML configuration or dependency changes. With the properties unset nothing changes.
- With the options on: sharding uses N timer threads instead of 4 (a slow timeout listener stalls 1/N of the timers) and also moves the invoke timers; the sweeper reports timeouts up to one tick later and may run notifications on a different thread.
