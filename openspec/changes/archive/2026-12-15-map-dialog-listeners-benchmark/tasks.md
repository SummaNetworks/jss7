# Tasks

## 1. Build setup

- [x] 1.1 Confirm the root POM compiles with `compile.source` 1.8 (already the case on this branch) and pin source/target 1.8 in the new module; do not change `m3ua/impl`.
- [x] 1.2 Create module `map/benchmarks` (own `pom.xml`, JMH 1.35 with annotation processor, uber-jar via shade) and register it in `map/pom.xml` only under the non-default profile `jmh`. `map/map-impl/pom.xml` stays unchanged.
- [x] 1.3 Verify the default build does not include the module or resolve JMH.

## 2. Benchmark

- [x] 2.1 Create `MapDialogListenersBenchmark` in `map/benchmarks/src/main/java/org/mobicents/protocols/ss7/map/` with `@State(Scope.Benchmark)` setup that builds a `MAPProviderImpl` and registers the no-op listeners.
- [x] 2.2 Add read-only dispatch benchmarks at 1, 4, 16, 64 and 128 threads.
- [x] 2.3 Add the mixed `@Group` scenario with one thread registering and unregistering a listener.

## 3. Baseline

- [x] 3.1 Run the benchmark on the unmodified code and save the output.
- [x] 3.2 Write `baseline.md` in this change with host info (CPU count, JVM), command used and the results table.
- [x] 3.3 Document the run command in `baseline.md` so `map-dialog-listeners-cow` can repeat it.
