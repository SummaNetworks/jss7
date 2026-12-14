# Tasks

## 1. Benchmark module

- [x] 1.1 Create module `m3ua/benchmarks` (own `pom.xml`, JMH 1.35 with annotation processor, Java 8+ source level, uber-jar via shade) and register it in `m3ua/pom.xml` only under a non-default profile `jmh`. Verify `mvn -pl m3ua/impl -am -DskipTests install` is unaffected and `mvn -Pjmh -pl m3ua/benchmarks -am -DskipTests package` produces `benchmarks.jar`.
- [x] 1.2 Write `SendBufferAllocationBenchmark` (`@Param({"legacy","fixed"})`, `@Threads` run at 1, 8 and 32, `Blackhole`, writes into the buffer after `clear()`). The legacy variant reproduces the current `get()` override verbatim. Verify with `-prof gc` that `legacy` reports non-zero `gc.alloc.rate.norm` and `fixed` reports ~0 B/op.
- [x] 1.3 Write `AspFactoryWriteBenchmark` in package `org.mobicents.protocols.ss7.m3ua.impl`, with a stub `Association` whose `send` is a no-op, a small `PayloadData` and one near 1000 bytes. Verify it runs against the unmodified code without errors.

## 2. Baseline (before the change)

- [x] 2.1 With `AspFactoryImpl` unmodified, run both benchmarks (JMH: 3 forks, 5 warmup and 10 measurement iterations of 1 s; `SendBufferAllocationBenchmark` also with `-jvmArgs -XX:MaxDirectMemorySize=64m`). Verify raw JMH output is saved under `openspec/changes/m3ua-per-thread-send-buffer/results/before-*.txt`.
- [x] 2.2 Record the baseline table in section 5 of this file (JDK version, CPU count, parameters, score +- error, B/op per benchmark and thread count).

## 3. Fix

- [x] 3.1 In `AspFactoryImpl`, replace the `get()` override of `txBufferThreaded` with `protected ByteBuffer initialValue()` returning `ByteBuffer.allocateDirect(MAX_M3UA_PACKET_SIZE)`; add a comment that the buffer must not escape `write()`. Verify `mvn -pl m3ua/impl -am -DskipTests install` compiles.
- [x] 3.2 Re-audit every use of `txBufferThreaded` (`grep -rn txBufferThreaded --include=*.java .`) and confirm only `write()` uses it, that it calls `clear()` before `encode()`, and that nothing keeps the buffer after return. Verify and note the grep result in section 5.
- [x] 3.3 Add a unit test in `m3ua-impl` covering the spec scenarios: a large message followed by a small one yields exactly the second encoding, and two threads sending concurrently produce uncorrupted frames (capture frames via a stub `Association`). Verify with `mvn -pl m3ua/impl test -Dtest=<new test>`.
- [x] 3.4 Run the full `m3ua-impl` test suite. Verify it passes with no new failures.

## 4. After the change

- [x] 4.1 Re-run the same benchmarks with identical parameters on the fixed code. Verify raw output is saved as `results/after-*.txt`.
- [x] 4.2 Record the after table and the before/after ratio per benchmark and thread count in section 5, with a short interpretation (does `fixed`/after scale with threads, B/op, any difference with small `MaxDirectMemorySize`). Verify the numbers in the tables match the saved raw files.

## 5. Results

### Environment and parameters

- Build: JDK 8 (`/usr/lib/jvm/jdk8u242-b08`), Maven 3.6.3, offline. JDK 21 cannot compile `m3ua-impl` (source/target 1.7 are rejected), so the whole build is done with JDK 8. Benchmark module compiled at 1.8.
- Benchmark runtime JVM: OpenJDK 21.0.10 (`bellsoft-liberica-vm-core-openjdk21`), G1, default heap; JMH 1.35. Machine: Linux 5.15, 12 logical CPUs, shared dev machine. Another session's JMH run was finished before the baseline started (verified no other JMH/fork processes running); nothing else was controlled.
- JMH parameters, identical before and after: `-f 3 -wi 5 -w 1 -i 10 -r 1 -prof gc` (Mode.AverageTime, ns/op, 30 samples per row), `-t 1|8|32`. `SendBufferAllocationBenchmark` additionally with `-jvmArgs -XX:MaxDirectMemorySize=64m`. `AspFactoryWriteBenchmark` `@Param userDataSize` = 100 and 950 (frame about 130 and 980 bytes, below the 1024 limit).
- Raw output: `results/before-*.txt` and `results/after-*.txt` (script used: same command line for both, only the prefix changes).
- `AspFactoryWriteBenchmark` builds a real `AspFactoryImpl("bench", 16, 1, false)` and sets its `protected association` field to a `java.lang.reflect.Proxy` implementing `Association` (every method returns a default, `send` does nothing). State is `Scope.Thread` (own factory and own message per thread). Deviation: the first baseline run used a single message shared across threads; one `BufferOverflowException` was logged at 32 threads because `M3UAMessageImpl/ParameterImpl` encoding mutates state in the message (`ParameterImpl.length`), so sharing one message between threads is a benchmark data race, unrelated to the tx buffer. That run was discarded, the benchmark made per-thread, and the baseline repeated from scratch. No exceptions in any of the final raw files (`grep Exception` is empty).

### Isolated allocation benchmark (`SendBufferAllocationBenchmark`)

The `legacy` and `fixed` variants are local copies inside the benchmark, so they do not depend on `AspFactoryImpl`; the before and after runs are the same code and only show run-to-run repeatability. Score is ns/op (lower is better).

| threads | direct mem | legacy before | legacy after | fixed before | fixed after | legacy/fixed (before) |
|---|---|---|---|---|---|---|
| 1 | default | 1026 +- 283 | 1129 +- 263 | 6.80 +- 0.19 | 6.80 +- 0.20 | 151x |
| 8 | default | 7992 +- 6462 | 7917 +- 6017 | 11.23 +- 0.28 | 14.21 +- 2.38 | 712x |
| 32 | default | 46636 +- 51593 | 36195 +- 15562 | 44.8 +- 1.2 | 59.8 +- 4.9 | 1041x |
| 1 | 64m | 1329 +- 28 | 1350 +- 32 | 6.62 +- 0.09 | 6.78 +- 0.13 | 201x |
| 8 | 64m | 12167 +- 846 | 13590 +- 935 | 12.33 +- 1.72 | 13.32 +- 0.80 | 987x |
| 32 | 64m | 52963 +- 8850 | 60495 +- 3639 | 48.8 +- 4.6 | 49.7 +- 2.0 | 1086x |

`gc.alloc.rate.norm`: `legacy` 138-167 B/op in every run (the heap-side `DirectByteBuffer` and `Cleaner` objects; the 1024 bytes of native memory are not counted by `-prof gc`), `fixed` 0.00-0.02 B/op. So the profile confirms that `fixed` does not allocate and `legacy` does (no escape-analysis elimination).

### Real `AspFactoryImpl.write()` (`AspFactoryWriteBenchmark`), the actual before/after

ns/op, lower is better. Before = unmodified `AspFactoryImpl` (`get()` override), after = `initialValue()` override.

| threads | userDataSize | before | after | ratio before/after | B/op before | B/op after |
|---|---|---|---|---|---|---|
| 1 | 100 | 871 +- 124 | 97.9 +- 1.6 | 8.9x | 458 | 321 |
| 1 | 950 | 1066 +- 122 | 262.6 +- 10.9 | 4.1x | 2169 | 2028 |
| 8 | 100 | 4651 +- 432 | 240.7 +- 10.4 | 19.3x | 462 | 321 |
| 8 | 950 | 4832 +- 153 | 1124 +- 15 | 4.3x | 2165 | 2026 |
| 32 | 100 | 21539 +- 3959 | 948.9 +- 26.2 | 22.7x | 478 | 321 |
| 32 | 950 | 20169 +- 851 | 5394 +- 314 | 3.7x | 2167 | 2029 |

Scores are per-thread latency per op under N threads (average time), so they grow with thread count on both sides; with 12 logical CPUs, 32 threads are oversubscribed.

### Interpretation

- The mechanism is confirmed. Per call, a direct allocation costs about 1 us single-threaded and grows steeply with threads (8 and 32 threads: roughly 8 us and 36-60 us per call for `legacy`), consistent with contention on JVM-wide locks (`Bits.reserveMemory`, Cleaner registration). A thread-local reused buffer costs a few ns and scales with cores, not with a global lock.
- On the real `write()` the fix gives 4x to 23x lower latency in this microbenchmark. The 100-byte case benefits most because the rest of `write()` is cheap; the 950-byte case spends most of its time in message encoding, the `byte[]` copy and `PayloadData` creation (about 2 KB/op of heap allocation that this change does not touch), so the ratio is smaller. After the fix, the remaining cost at 32 threads/950 B (5.4 us) is mostly encoding and garbage, not the direct buffer.
- `-XX:MaxDirectMemorySize=64m` did not show a clear extra penalty for `legacy` in this setup (differences vs default memory are within or near the large error margins; legacy at 32 threads was noisy in the default runs: 46636 +- 51593 ns). The explicit `System.gc()` path was therefore not demonstrated here: 1 KB buffers freed by Cleaner after young collections never approached 64 MB. `fixed` is unaffected.
- Noise: the `legacy` scores at 8 and 32 threads with default memory have error margins of 75-110% of the score (GC and Cleaner timing); compare with the tight 64m runs. The ratios above are large enough that the conclusion does not depend on that noise, but exact figures should not be quoted as such.
- These numbers do not reproduce the 234-335 blocked threads of the ticket nor an end-to-end MAP load gain; they are evidence of the mechanism only. The MAP load test remains the manual follow-up. Memory cost of the fix: one 1 KB direct buffer per sending thread for the thread lifetime.

### Re-run on a quiet machine (supersedes the tables above for quoting)

The first runs were taken while other heavy tasks were running on the same machine. Baseline and after were repeated back to back with identical parameters (`-f 3 -wi 5 -w 1 -i 10 -r 1 -prof gc`, `-t 1|8|32`; allocation benchmark also with `-XX:MaxDirectMemorySize=64m`), JDK 21.0.10 runtime, jar rebuilt with JDK 8 from the unmodified and from the fixed `AspFactoryImpl` respectively. Load average was about 0.5 before the "after" run and the machine was otherwise idle (an IDE indexing spike was seen just before the baseline and had ended). Raw files: `results/rerun-before-*.txt` and `results/rerun-after-*.txt` (no exceptions in any of them).

Real `AspFactoryImpl.write()` (ns/op, lower is better):

| threads | userDataSize | before | after | ratio | B/op before | B/op after |
|---|---|---|---|---|---|---|
| 1 | 100 | 839 +- 119 | 88.5 +- 1.6 | 9.5x | 458 | 321 |
| 1 | 950 | 1029 +- 119 | 217.1 +- 2.1 | 4.7x | 2168 | 2028 |
| 8 | 100 | 4517 +- 410 | 217.1 +- 13.5 | 20.8x | 457 | 320 |
| 8 | 950 | 4430 +- 256 | 1072 +- 8 | 4.1x | 2162 | 2025 |
| 32 | 100 | 16902 +- 1107 | 740.0 +- 16.7 | 22.8x | 462 | 320 |
| 32 | 950 | 16922 +- 1243 | 4452 +- 45 | 3.8x | 2166 | 2025 |

Isolated allocation benchmark (the `legacy` and `fixed` variants are local copies, so before and after of the same variant only show repeatability), ns/op:

| threads | direct mem | legacy (before run) | legacy (after run) | fixed (before run) | fixed (after run) |
|---|---|---|---|---|---|
| 1 | default | 1359 +- 1300 | 142112 +- 516688 (outlier) | 6.44 +- 0.09 | 6.48 +- 0.13 |
| 8 | default | 8242 +- 6112 | 20750 +- 47204 | 11.71 +- 0.60 | 10.65 +- 0.21 |
| 32 | default | 46190 +- 51164 | 33360 +- 23010 | 42.8 +- 4.6 | 39.7 +- 0.6 |
| 1 | 64m | 1335 +- 38 | 1322 +- 24 | 6.36 +- 0.07 | 6.29 +- 0.05 |
| 8 | 64m | 13526 +- 950 | 11739 +- 777 | 11.71 +- 0.42 | 10.70 +- 0.17 |
| 32 | 64m | 47638 +- 2668 | 46802 +- 1946 | 36.95 +- 0.96 | 40.11 +- 1.10 |

Notes on the re-run:
- The real `write()` results are consistent with the first pass (4x to 23x lower latency after the fix, larger gain at more threads and for the small message) and have tighter margins after the fix. The first-pass 32-thread baseline was about 20% slower than in the re-run, which suggests the first pass was affected by the other load.
- `legacy` with default direct memory is unstable by nature (margins of 75-110% or more of the score; in the "after" run at 1 thread a single fork produced an outlier of 142 us/op, error 516 us). That is a property of the legacy variant, not of the fix, and those rows should not be quoted as figures. The `legacy` rows with `MaxDirectMemorySize=64m` are stable and reproducible (e.g. 8 threads: 13.5 us and 11.7 us; 32 threads: 47.6 us and 46.8 us).
- `gc.alloc.rate.norm`: `legacy` 141-159 B/op, `fixed` 0.00-0.01 B/op in every run; `write()` drops from about 458 to 320 B/op (100 B message) and from about 2168 to 2027 B/op (950 B message) after the fix.
- Same limits as before: evidence of the mechanism, not a reproduction of the 234-335 blocked threads, and the `System.gc()` path was not demonstrated. The MAP load test remains a manual follow-up.

### Audit of `txBufferThreaded` (task 3.2)

`grep -rn txBufferThreaded --include='*.java' .` after the fix returns only: the declaration (`AspFactoryImpl.java:112`), the single use `txBufferThreaded.get()` in `write()` (line 479), and a comment in the benchmark. `write()` calls `txBuffer.clear()` before `encode()`, then `flip()` and copies into a new `byte[]`; the buffer is not stored, returned or passed to `PayloadData` (which receives the `byte[]`). Field is now also `final`.

### Tests (tasks 3.3 and 3.4)

New `AspFactorySendBufferTest` (3 tests: large-then-small message, first frame unchanged by later sends, 8 threads x 2000 sends with per-thread messages and exact frame comparison), registered in `m3ua/impl/testng-methods.xml` (the module runs suites listed in the testng XML files). `mvn -pl m3ua/impl test -Dtest=AspFactorySendBufferTest`: 3 run, 0 failures. Full `mvn -pl m3ua/impl test`: 87 run, 0 failures, 0 errors, BUILD SUCCESS. Note: these tests also pass on the old code (the old `get()` also returned a fresh buffer), so they guard the spec behavior rather than detect the old bug.

## Workflow follow-up

- Manual, outside this change: MAP functional suite including the largest messages (ISD with a full profile) under load, and packet captures showing no corrupt M3UA frames.
- Archive the change with `openspec archive m3ua-per-thread-send-buffer` once verified.
