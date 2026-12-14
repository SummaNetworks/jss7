# Design

## Context

`AspFactoryImpl.write(M3UAMessage)` encodes into `txBufferThreaded.get()`, flips, copies to a new `byte[]`, wraps it in a `PayloadData` and calls `association.send`. It is the only reference to `txBufferThreaded` (verified with grep across the repository; no subclasses of `AspFactoryImpl`, no other `ThreadLocal` or `allocateDirect` in `m3ua`, `sccp`, `mtp`). Roughly fifteen call sites (state machines, `AsImpl`, SNM/ASPTM handlers) reach it only through `write()`.

The project compiles at source 1.7 and the local JDK is 21; JMH 1.35 is available in `~/.m2`.

## Goals / Non-Goals

**Goals:**
- Allocate the direct buffer once per thread.
- Keep the observable bytes on the wire identical.
- Produce comparable before/after JMH numbers.

**Non-Goals:**
- Changing `MAX_M3UA_PACKET_SIZE` or handling messages larger than the buffer.
- Eliminating the `byte[]` copy or the direct buffer altogether.

## Decisions

1. **Override `initialValue()` and drop the `get()` override.** The `clear/rewind/flip` sequence of the old `get()` is not needed: `write()` calls `clear()` itself. `initialValue()` returns a freshly allocated buffer. Alternative: use a plain heap `ByteBuffer`/`byte[]`, which removes the native allocation entirely, but it is a larger behavioral change and is out of scope.
2. **Keep the `clear()` in `write()` as the single point that guarantees isolation**, and add a short comment next to the thread-local stating that the buffer must not escape `write()`.
3. **JMH benchmarks in a separate opt-in module `m3ua/benchmarks`** (own `pom.xml`, source/target 1.8 or higher, JMH 1.35, annotation processor, shade/uber-jar or `exec`), registered in `m3ua/pom.xml` under a profile (for example `jmh`). Alternative: put them under `m3ua-impl/src/test`: rejected because that module compiles at 1.7 and would pull JMH into its test classpath.
4. **Two benchmarks.**
   - `SendBufferAllocationBenchmark`: `@Param({"legacy","fixed"})` selects a local copy of each thread-local variant (the legacy one is reproduced verbatim). Run with `@Threads` 1, 8, 32, `-prof gc`, and also with a small `-XX:MaxDirectMemorySize` (for example 64m) to expose the `System.gc()` path. The result is consumed through a `Blackhole`.
   - `AspFactoryWriteBenchmark`: builds a real `AspFactoryImpl` with a stub `Association` (no-op `send`) and a representative `PayloadData` (small and near-1024-byte variants) and measures `write()`. `write()` is `protected`, so the benchmark class lives in package `org.mobicents.protocols.ss7.m3ua.impl` inside the benchmark module. It is run twice: on the unmodified code (baseline, run before the fix is applied) and after the fix.
5. **Run order.** Benchmarks are written first, run against the unmodified code, then the fix is applied and they are run again. Results go into `tasks.md` with JDK, CPU count, JMH parameters and the score and error of each run.

## Risks / Trade-offs

- [The microbenchmark does not reproduce the 300 blocked threads of the ticket] → Report the numbers as evidence of the mechanism (allocation per op, scaling with threads), not of the end-to-end gain; the MAP load test remains a manual follow-up.
- [JIT escape analysis removes the allocation in the isolated benchmark] → Consume the buffer with `Blackhole` and write to it; verify with `-prof gc` that the legacy variant reports non-zero bytes/op.
- [One 1 KB direct buffer per thread lives as long as the thread] → Acceptable: 1 KB times number of sending threads; short-lived threads are not a pattern in this stack. Noted in the proposal.
- [Message larger than 1024 bytes raises `BufferOverflowException`, caught and logged in `write()`] → Pre-existing, not changed; the large-message benchmark variant stays below the limit.
- [Benchmark numbers on a shared dev machine are noisy] → Use several forks and report the error margin; compare ratios, not absolute values.
