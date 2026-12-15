# Proposal

## Why

In the lab, `MAPProviderImpl` showed 183-272 MTP3 workers blocked in `deliverDialogRelease` at 7,000 + 3,500 req/s, because every `deliver*` method iterates `dialogListeners`, a `FastList.shared()` that takes one global monitor per iteration. A fix is planned (see `map-dialog-listeners-cow`), but there is no repeatable, in-repo way to measure the contention or to prove the fix helps. Without a baseline captured **before** touching the code, the improvement can only be argued from lab runs that are hard to reproduce.

## What Changes

- Add a **JMH** (Java Microbenchmark Harness) benchmark that calls the real dispatch path of `MAPProviderImpl` (`deliverDialogRelease`) from N concurrent threads with a small fixed set of registered listeners. This reproduces the "many MTP3 workers iterate the same listener collection" pattern.
- Measure dispatch throughput and average time per call at several thread counts (1, 4, 16, 64, 128), plus a mixed scenario in which one extra thread keeps calling `addMAPDialogListener` / `removeMAPDialogListener`, to confirm registration cost stays irrelevant.
- Run it against the current code (`FastList.shared()`) and record the baseline numbers in this change, so `map-dialog-listeners-cow` can compare against them.
- The benchmark lives in a new opt-in module `map/benchmarks`, registered in `map/pom.xml` only under the non-default profile `jmh` (same convention as `m3ua/benchmarks` from TXC-190). It is not built and adds no dependency in the default build or in `mvn install`. It is packaged as an executable uber-jar (`benchmarks.jar`).
- JMH requires Java 8. The root POM already compiles with `compile.source` = `1.8` and the new module pins source/target `1.8` in its own POM. (`AGENTS.md` still says 1.7; that note is outdated. `m3ua/impl` is still pinned to 1.7 and is not touched.)
- No production code is modified.

## Capabilities

### New Capabilities
<!-- None: tooling only. No spec-level behavior changes. -->

### Modified Capabilities
<!-- None. The change sets `skip_specs: true`. -->

## Impact

- Code: new module `map/benchmarks` with `MapDialogListenersBenchmark` in `src/main/java/org/mobicents/protocols/ss7/map/` (same package as `MAPProviderImpl`, so it can call the protected `deliverDialogRelease` directly).
- Build: new `map/benchmarks/pom.xml` (JMH 1.35 with annotation processor, source/target 1.8, shade plugin) and a `jmh` profile in `map/pom.xml` that adds the module. `map/map-impl/pom.xml` is not modified.
- Output: baseline results recorded in `baseline.md` inside this change.
- Out of scope: changing `dialogListeners`, benchmarking `CAPProviderImpl`, end-to-end load tests with real SCCP/TCAP traffic (the lab run remains the final acceptance).
