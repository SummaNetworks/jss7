# Design

## Context

`MAPProviderImpl.deliverDialogRelease(MAPDialog)` is `protected` and iterates `dialogListeners` (a `Collection<MAPDialogListener>`). The constructor `MAPProviderImpl(String, TCAPProvider)` only stores the TCAP provider and builds the MAP services, so it can be created with a `null` TCAP provider. Listeners are registered through the public `addMAPDialogListener`. This is enough to drive the real dispatch path without a TCAP/SCCP stack.

## Goals / Non-Goals

**Goals**
- Reproducible numbers for the contention on `dialogListeners` at 1-128 threads.
- Same benchmark runnable unchanged before and after `map-dialog-listeners-cow`.
- Zero impact on the default build.

**Non-Goals**
- End-to-end traffic simulation, CAP, or measuring other locks in the MTP3 -> MAP path.

## Decisions

1. **JMH 1.35 in a separate opt-in module `map/benchmarks`, registered in `map/pom.xml` under profile `jmh`.** JMH handles warm-up, forks, dead-code elimination and statistics, which a hand-made thread harness gets wrong. This follows the convention already used by `m3ua/benchmarks` (TXC-190): own POM, source/target 1.8, annotation processor via `annotationProcessorPaths`, uber-jar with the shade plugin.
2. **The benchmark is regular code (`src/main/java`) of its own module**, so `map-impl` never needs JMH and its surefire suites never see the class.
3. **Call the real method.** The benchmark class is in package `org.mobicents.protocols.ss7.map` (split package, same classpath), so it can call the protected `deliverDialogRelease` of a real `MAPProviderImpl`. The `MAPDialog` argument is a Mockito-free dynamic `java.lang.reflect.Proxy` (or `null`), since the registered listeners ignore it.
4. **Listeners are no-ops that feed a `Blackhole`-like sink** (a trivial counter-free body returning nothing; JMH `Blackhole` is passed through a `@State` field), so the JIT cannot remove the iteration.
5. **Thread counts via separate benchmark methods** with `@Threads(1|4|16|64|128)`, since `@Threads` is not a `@Param`. A `@Param` selects the number of registered listeners (default 3). The mixed scenario uses a `@Group` with one writer method (`@GroupThreads(1)`) and N reader threads.
6. **Run entry point**: the shaded `map/benchmarks/target/benchmarks.jar` (`java -jar benchmarks.jar <regex> <jmh options>`). Results are written as JSON/text where the caller asks (`-rf json -rff`), and a summary is copied by hand into `baseline.md`.

## Risks / Trade-offs

- A `null` TCAP provider works for `deliverDialogRelease`; if the constructor starts dereferencing it, the benchmark must pass a stub. Mitigation: the benchmark fails fast in `@Setup`.
- Numbers depend on the machine; the baseline records CPU count and JVM version, and the comparison must run on the same host.
- JMH `@Threads` contention results on a laptop will be milder than the lab's 183-272 blocked workers; the goal is the relative difference, not absolute parity.
