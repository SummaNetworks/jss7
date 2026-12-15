# Baseline: MAP dialog listeners dispatch (`FastList.shared()`)

Captured on the **unmodified** `MAPProviderImpl` (branch `worktree-txc-189`, based on `dc12a3fcb`), before `map-dialog-listeners-cow`.

## Environment

- Host: Intel Core i7-9750H @ 2.60GHz (6 cores / 12 threads), Linux 5.15.
- JVM: OpenJDK 64-Bit Server VM 1.8.0_242 (AdoptOpenJDK 8u242-b08), no extra VM options.
- JMH 1.35, throughput mode, 2 forks, 3 warm-up iterations of 2 s, 5 measurement iterations of 3 s.
- Parameters: 3 registered listeners; `workTokens` 0 (empty listener) and 20 (`Blackhole.consumeCPU(20)` per listener call).
- Machine state: other heavy tasks stopped by the user before the run; only the IDE and browser were idle in the background. Load average was about 5 at start and about 5 at the end (it includes the benchmark's own threads). An earlier run made with other heavy tasks active was discarded; its numbers matched this one within error.
- Total run time: 8 min 42 s.

## Results (ops/us, higher is better; score +- error, n=10)

`dispatch_Nt` = N threads calling `deliverDialogRelease` on the same provider.

| Threads | workTokens=0 | workTokens=20 |
|---|---|---|
| 1 | 26.716 +- 1.552 | 8.355 +- 0.228 |
| 4 | 12.144 +- 0.227 | 5.649 +- 0.264 |
| 16 | 10.806 +- 1.160 | 5.598 +- 0.117 |
| 64 | 15.317 +- 1.338 | 5.806 +- 0.104 |
| 128 | 13.786 +- 1.965 | 5.471 +- 0.308 |

Mixed scenario `mixed16` (16 dispatch threads + 1 thread doing `addMAPDialogListener` + `removeMAPDialogListener`):

| Metric | workTokens=0 | workTokens=20 |
|---|---|---|
| group total | 12.213 +- 1.453 | 6.548 +- 0.766 |
| dispatch (16 threads) | 11.684 +- 1.691 | 4.519 +- 0.846 |
| register+unregister (1 thread) | 0.530 +- 0.252 | 2.029 +- 1.586 |

## Reading

- Total throughput does not scale with threads: going from 1 to 4 threads **halves** it (26.7 -> 12.1 with empty listeners; 8.4 -> 5.6 with work) and it never recovers up to 128 threads. This is the expected signature of one global monitor taken per iteration.
- Registration cost is irrelevant at this rate (the mixed scenario does not change the dispatch figure much).
- A laptop with 12 hardware threads shows a milder collapse than the lab (183-272 blocked workers). Use these numbers for the relative comparison on the same host, not as absolute targets.

## How to repeat

From the repository root, on a quiet machine, with the same JDK (JDK 8; `m3ua/impl` does not compile at source 1.7 on JDK 21):

```
export JAVA_HOME=/usr/lib/jvm/jdk8u242-b08
mvn -o -pl map/benchmarks -am -Pjmh package -DskipTests
$JAVA_HOME/bin/java -jar map/benchmarks/target/benchmarks.jar MapDialogListenersBenchmark \
    -bm thrpt -f 2 -rf json -rff /tmp/result.json
```

Add `-f 1 -wi 1 -i 1 -w 1 -r 1` for a quick smoke run. (The baseline numbers above were taken with the same benchmark class run from a classpath before it was moved into the `map/benchmarks` module; a smoke run of the uber-jar gave consistent figures.) Raw output of this baseline: `baseline.json` in this folder.
