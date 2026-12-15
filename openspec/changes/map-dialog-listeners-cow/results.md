# Results: `CopyOnWriteArrayList` vs `FastList.shared()`

Same benchmark, host, JVM and command as `map-dialog-listeners-benchmark/baseline.md` (i7-9750H, 6 cores / 12 threads, JDK 8u242, JMH 1.35, 2 forks, 3 listeners). Raw data: `after.json` (this change) and `../map-dialog-listeners-benchmark/baseline.json`.

## Dispatch throughput (ops/us, higher is better)

Listener with no work (`workTokens=0`):

| Threads | Before | After | Speed-up |
|---|---|---|---|
| 1 | 26.7 | 133.7 | 5.0x |
| 4 | 12.1 | 479.5 | 39.5x |
| 16 | 10.8 | 678.4 | 62.8x |
| 64 | 15.3 | 898.6 | 58.7x |
| 128 | 13.8 | 963.3 | 69.9x |

Listener with a small amount of work (`workTokens=20`), closer to a real listener:

| Threads | Before | After | Speed-up |
|---|---|---|---|
| 1 | 8.36 | 12.53 | 1.5x |
| 4 | 5.65 | 43.05 | 7.6x |
| 16 | 5.60 | 73.51 | 13.1x |
| 64 | 5.81 | 73.78 | 12.7x |
| 128 | 5.47 | 79.70 | 14.6x |

Mixed scenario (16 dispatch threads + 1 thread registering/unregistering a listener), dispatch part:

| workTokens | Before | After | Speed-up |
|---|---|---|---|
| 0 | 11.68 | 286.06 | 24.5x |
| 20 | 4.52 | 52.52 | 11.6x |

The register/unregister thread also did not get slower (0.53 -> 2.38 and 2.03 -> 2.70 ops/us), so write cost is not a concern.

## Reading

- Before, total throughput **fell** from 1 to 4 threads and stayed flat up to 128: one global monitor serialised every dispatch. After, it grows with the thread count (about 7x from 1 to 128 threads on a 6-core/12-thread CPU) and no longer collapses.
- With work inside the listeners, the gain at 16+ threads is about 13x-15x. With empty listeners it is larger (60x-70x) because the old cost was pure locking.
- The single-thread case also improves (1.5x-5x): taking the monitor has a cost even without contention.
- Caveat: this is a microbenchmark on a laptop. The lab figure that matters (workers blocked in `deliverDialogRelease` at 7,000 + 3,500 req/s) can only be confirmed there; the speed-ups above are not a prediction of end-to-end gain.
- Machine state: other heavy tasks were stopped. The load average read at the end of this run (about 25) is not comparable with the baseline's (about 5): it counts runnable threads, and with the lock gone the 128 benchmark threads are runnable instead of blocked.

## Test suite

`mvn -o -pl map/map-impl -am test -Dtest='org.mobicents.protocols.ss7.map.**.*Test' -DfailIfNoTests=false`: 888 tests, 29 failures, **identical with and without this change** (same classes and counts; list in `preexisting-test-failures.txt`). They are ASN.1 encode/decode tests plus two in `MAPFunctionalTest` (`testAnyTimeSubscriptionInterrogation`, `testCheckImei`). The other functional tests, which exercise listener registration and dialog events, pass.
