# Proposal

## Why

TXC-190. In `AspFactoryImpl` the `txBufferThreaded` thread-local overrides `ThreadLocal.get()` instead of `initialValue()`. The override never consults the per-thread map, so every call allocates a new direct `ByteBuffer` (`allocateDirect(1024)`). `write()` calls it once per M3UA message sent. Each direct allocation takes JVM-wide locks (Cleaner registration, direct-memory accounting) and can trigger `System.gc()` when the direct-memory limit is near. Under load, 234-335 threads were observed blocked on that lock (figure from the ticket, not reproduced here).

## What Changes

- Replace the `get()` override of `txBufferThreaded` with an `initialValue()` override, so the direct buffer is allocated once per thread and reused.
- Audit every use of `txBufferThreaded` and confirm: the buffer is cleared before encoding, is not retained after `write()` returns, and is not shared between messages of the same thread. Today `write()` is the only user (it clears the buffer and copies to a `byte[]` before sending).
- Add two JMH benchmarks, run before and after the change, with results recorded in `tasks.md`:
  1. an isolated allocation benchmark comparing the old (`get()` override) and new (`initialValue()`) thread-local variants at 1, 8 and 32 threads, with GC allocation profiling;
  2. a benchmark of the real `AspFactoryImpl.write()` with a stub `Association`, run against the unmodified code (baseline) and against the fixed code.
- Place the benchmarks in a new opt-in Maven module so the default build and the Java 1.7 source level of `m3ua-impl` are unaffected.

## Capabilities

### New Capabilities
- `m3ua-send-buffer`: How the M3UA layer encodes outgoing messages into a per-thread transmit buffer: reuse of the buffer across messages, isolation between messages, and the guarantee that no reference to it outlives a send.

### Modified Capabilities
<!-- None: openspec/specs/ only contains mtp3-message-delivery. -->

## Impact

- Code: `m3ua/impl/src/main/java/org/mobicents/protocols/ss7/m3ua/impl/AspFactoryImpl.java` (lines ~108-117, a few lines).
- New module: `m3ua/benchmarks` (JMH 1.35 is already in the local Maven repository), activated by a profile; not part of the default reactor build.
- No API, configuration or wire-format change. Memory: one 1 KB direct buffer per sending thread, held for the lifetime of the thread.
- Out of scope: the 1024-byte `MAX_M3UA_PACKET_SIZE` limit, removing the intermediate `byte[]` copy in `write()`, and the end-to-end MAP load test requested by the ticket (needs a load environment; listed as a manual follow-up).
