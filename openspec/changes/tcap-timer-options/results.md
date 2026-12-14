# Results of the real timer options (task 6.2)

Date: 2026-12-14. Branch `7.0.0-SUMMA-1.3.x`, production code of this change (not injected executors, not the model).
Environment: Java 8 (AdoptOpenJDK 1.8.0_242), Intel i7-9750H (12 threads), 31 GB RAM, default heap, other desktop load present, one run per variant, all variants in one JVM (`TcapIdleTimerLoadTest` runs them one after another). Raw logs: `/tmp/claude-1000/s/612142518185/scratchpad/bench/{main.log,sweeper200k.log,env.txt}` (scratch area, copy them if they must be kept).

Commands (variants as documented in the Javadoc of `TcapIdleTimerLoadTest`):

```
mvn -o -pl tcap/tcap-impl -am test -Dgroups=load -Dtest=TcapIdleTimerLoadTest -DfailIfNoTests=false -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtcap.bench.timer=pool4,shards-real:1,shards-real:2,shards-real:4,shards-real:8,shards-real:16,shards-real:32,sweeper-real:1000,both-real:16:1000 \
  -Dtcap.bench.dialogs=10000 -Dtcap.bench.rate=22500 -Dtcap.bench.idle.ms=60000 -Dtcap.bench.seconds=150
# scan cost with many dialogs
  -Dtcap.bench.timer=sweeper-real:1000 -Dtcap.bench.dialogs=200000 -Dtcap.bench.rate=22500 -Dtcap.bench.idle.ms=60000 -Dtcap.bench.seconds=60
```

22,500 restarts/s paced (about 4,500 dialogs/s x 5 messages), 8 producer threads, 60 s idle timeout, 150 s measured, 3 s warm-up. Every run reported `timeouts=0` and all of them reached 22,500 restarts/s.

## Summary lines (10,000 dialogs)

| variant | p50 us | p99 us | p99.9 us | max us | timer queue (max / end) | heap after GC (MB) | sweeper scan avg / max (ms) |
|---|---|---|---|---|---|---|---|
| `pool4` (default, properties unset) | 0.5 | 4.1 | 65.5 | 32267 | 1,354,431 / 1,349,984 | 129 | - |
| `shards-real:1` | 0.9 | 6.1 | 20.5 | 8080 | 10,000 / 10,000 | 37 | - |
| `shards-real:2` | 0.9 | 4.6 | 18.4 | 7993 | 10,000 / 10,000 | 29 | - |
| `shards-real:4` | 1.0 | 4.1 | 11.3 | 30257 | 10,000 / 10,000 | 29 | - |
| `shards-real:8` | 1.0 | 2.3 | 8.2 | 8330 | 10,000 / 10,000 | 29 | - |
| `shards-real:16` | 1.0 | 2.3 | 8.2 | 19848 | 10,000 / 10,000 | 29 | - |
| `shards-real:32` | 1.0 | 2.0 | 4.6 | 6376 | 10,000 / 10,000 | 29 | - |
| `sweeper-real:1000` (sweeper only) | 0.3 | 0.6 | 1.0 | 4782 | 0 / 0 | 28 | 0.38 / 3.13 (150 scans) |
| `both-real:16:1000` (sweeper + 16 shards) | 0.3 | 0.6 | 1.2 | 17620 | 0 / 0 | 28 | 0.35 / 0.68 (149 scans) |

Scan cost with 200,000 dialogs (`sweeper-real:1000`, 60 s measured): p50 0.2 us, p99 0.6 us, p99.9 1.0 us, max 169 us, scan 7.11 ms average / 21.75 ms maximum (59 scans), heap after GC 524 MB (200,000 real `DialogImpl` objects), `timeouts=0`.

## Reading

- The garbage is reproduced and removed as in `baseline.md`: default pool, 1.35 M cancelled tasks in the queue (129 MB); every sharded variant keeps exactly the live timers (10,000); the sweeper has no queue at all.
- p99 of the restart: sharding brings it from 4.1 us (default pool; 5.6 us in `baseline.md`, single noisy runs on a shared desktop, so only the ranking is meaningful) down to 2.3 us at N=8 and 16 and 2.0 us at N=32; N=1 and N=2 are not better than the default pool at p99 (6.1 and 4.6 us), only their tail (p99.9 20.5 and 18.4 us vs 65.5 us) and the garbage improve. Going from 16 to 32 shards gains little at p99 (2.3 -> 2.0 us) and costs 16 more threads; 8 to 16 gives the same p99 here.
- The sweeper wins on the message path: p99 0.6 us and p99.9 1.0 us, no timer work at all (the tail beyond p99.9, `max`, is scheduling noise of the shared machine in every variant). Sweeper + shards has the same message-path numbers as sweeper alone (the shards only carry invoke timers and timeout notifications, which this benchmark does not generate); the difference between the two is outside this benchmark (invoke timers: `map/load`).
- Real scan cost vs the model of `baseline.md`: 7.1 ms at 200,000 dialogs (about 35 ns per dialog) against 2.1 ms for the model (about 10 ns), as predicted in design.md (the real scan dereferences a large `DialogImpl`). 21.75 ms worst case at 200,000 live dialogs, once a second, on one dedicated thread that no message path waits for. At 10,000 dialogs 0.35 - 0.38 ms average.
- Comparison with the injected-executor variant of `baseline.md` (`shards:16`, p99 1.0 us): the real `shards-real:16` gives 2.3 us here. The cause was not investigated (single noisy runs, different machine load, dialogs created through the provider here).
- Not attributed to the sweeper: the invoke timers of sweeper-only mode still use the default pool and are not exercised by this benchmark (it has no invokes). The sweeper numbers above are only the idle-timer cost.
- These are single runs on a shared desktop; use them to rank the options, and decide with `map/load` (workflow follow-up).
