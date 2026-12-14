# Baseline on the unchanged production code (task 4.1)

Date: 2026-12-14. Branch `7.0.0-SUMMA-1.3.x`, no production changes.
Environment: Intel i7-9750H (12 threads), 31 GB RAM, default heap, other desktop load present, one run per variant. Two JDKs: Java 8 (AdoptOpenJDK 1.8.0_242, the project's target, **reference**) and OpenJDK 21.0.10 (first run, kept for comparison).

Command:

```
mvn -pl tcap/tcap-impl -am test -Dgroups=load -Dtest=TcapIdleTimerLoadTest \
    -DfailIfNoTests=false -Dsurefire.failIfNoSpecifiedTests=false \
    -Dtcap.bench.dialogs=10000 -Dtcap.bench.rate=22500 -Dtcap.bench.idle.ms=60000 -Dtcap.bench.seconds=150
```

22,500 restarts/s is about 4,500 dialogs/s x 5 messages. 150 s measured (2.5 x the 60 s idle timeout), 3 s warm-up, 8 producer threads.

## Paced run (realistic rate), Java 8 (reference)

| variant | restarts/s | p50 us | p99 us | p99.9 us | max us | timer queue (max / end) | heap after GC (MB) | timeouts |
|---|---|---|---|---|---|---|---|---|
| `pool4` (today) | 22500 | 0.4 | 5.6 | 65.5 | 32412 | 1,350,008 / 1,349,977 | 128 | 0 |
| `shards:16` + remove-on-cancel | 22500 | 0.5 | 1.0 | 3.3 | 4678 | 10,000 / 10,000 | 36 | 0 |

The three correctness tests also pass on Java 8.

## Options 4 and 2, Java 8, same paced run (22,500 restarts/s, 60 s idle, 150 s)

`pool4roc` = today's pool of 4 with only `setRemoveOnCancelPolicy(true)` (option 4). `sweeper:1000` = **model** of option 2, not production code: a message does one volatile write on a per-dialog entry and one thread scans a `ConcurrentHashMap` of the entries every 1000 ms. It measures the cost of the mechanism only; it does not exercise the real `DialogImpl`, the keep-alive handshake or the release of dialogs, and its heap is not comparable (no `DialogImpl` objects).

| variant (Java 8) | dialogs | p50 us | p99 us | p99.9 us | max us | timer queue (max) | heap after GC (MB) | sweeper scan avg / max (ms) | expired |
|---|---|---|---|---|---|---|---|---|---|
| `pool4` (today) | 10,000 | 0.4 | 5.6 | 65.5 | 32412 | 1,350,008 | 128 | - | 0 |
| `pool4roc` | 10,000 | 0.8 | 6.7 | 24.6 | 7479 | 10,000 | 29 | - | 0 |
| `shards:16` + roc | 10,000 | 0.5 | 1.0 | 3.3 | 4678 | 10,000 | 36 | - | 0 |
| `sweeper:1000` (model) | 10,000 | 0.1 | 0.2 | 0.5 | 253 | 0 | 3 | 0.13 / 1.87 | 0 |
| `sweeper:1000` (model) | 200,000 (60 s run) | 0.1 | 0.4 | 0.6 | 35 | 0 | 24 | 2.10 / 3.72 | 0 |

Reading:

- Option 4 alone removes the garbage (queue back to the live timers, heap 128 -> 29 MB) but not the contention: p99 stays at 6.7 us (5.6 us before) because every schedule and cancel still takes the one queue lock; only the tail beyond p99 improves (p99.9 65.5 -> 24.6 us). Sharding is what brings p99 down (1.0 us).
- The sweeper model has no shared structure on the message path (p99 0.2 us, no queue). Its cost moves to the scan: about 10 ns per live dialog per tick (0.13 ms at 10,000, 2.1 ms at 200,000), on one thread once a second. Timeouts would be late by up to one tick.
- These are single runs on a shared desktop. The numbers rank the mechanisms; they do not say that the real sweeper will behave like the model.

## Paced run (realistic rate), JDK 21

| variant | restarts/s | p50 us | p99 us | p99.9 us | max us | timer queue (max / end) | heap after GC (MB) | timeouts |
|---|---|---|---|---|---|---|---|---|
| `pool4` (today) | 22500 | 0.4 | 4.6 | 57.3 | 15625 | 1,353,428 / 1,349,972 | 140 | 0 |
| `shards:16` + remove-on-cancel | 22500 | 0.7 | 1.5 | 13.3 | 2878 | 10,000 / 10,000 | 39 | 0 |

## Smoke run, saturation, JDK 21 only (not a baseline: 12 s, 5 s idle, 5,000 dialogs, unthrottled)

| variant | restarts/s | p99 us | timer queue (max) | heap after GC (MB) |
|---|---|---|---|---|
| `pool4` | 1.38 M | 114.7 | 15.4 M | 1176 |
| `shards:16` | 12.3 M | 0.8 | 4,999 | 26 |

## Reading

- The garbage is reproduced exactly: with `pool4` the queue plateaus at about rate x idle timeout (22,500 x 60 s = 1.35 M entries, observed 1.35 M on both JDKs; heap 128 vs 36 MB on Java 8); with remove-on-cancel it holds only the live timers (10,000 = one per dialog).
- The lock contention is only clearly visible when the queue is pushed: at the realistic rate on this 12-thread machine the per-call cost is still small (Java 8: p99 5.6 us vs 1.0 us, p99.9 65.5 us vs 3.3 us; JDK 21 shows the same shape); unthrottled (JDK 21 only, not rerun on Java 8), `pool4` reaches 1.4 M restarts/s against 12.3 M. The 3,990 s/min blocked time of the real system comes with the rest of the stack (message processing threads, SCCP, GC pressure from the garbage) and is not reproduced here; the microbenchmark ranks the variants, `map/load` confirms the number.
- The lazy idle timer is not measured yet: it needs the production patch (compare by running the same command against that build).
- Single runs on a shared desktop: treat differences of the order of tens of percent as noise; repeat before drawing conclusions on close results.
