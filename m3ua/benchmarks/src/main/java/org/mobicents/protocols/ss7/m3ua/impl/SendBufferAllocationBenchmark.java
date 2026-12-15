package org.mobicents.protocols.ss7.m3ua.impl;

import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.Blackhole;

/**
 * Isolated comparison of the legacy txBufferThreaded (get() override, allocates a direct buffer per call) and the
 * fixed one (initialValue() override). Thread count is chosen on the command line with -t (1, 8, 32).
 *
 * @author ajimenez, created on 14/12/26.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class SendBufferAllocationBenchmark {

    private static final int MAX_M3UA_PACKET_SIZE = 1024;

    // Reproduced verbatim from the original AspFactoryImpl.
    private static final ThreadLocal<ByteBuffer> LEGACY = new ThreadLocal<ByteBuffer>() {
        @Override
        public ByteBuffer get() {
            ByteBuffer bb = ByteBuffer.allocateDirect(MAX_M3UA_PACKET_SIZE);
            bb.clear();
            bb.rewind();
            bb.flip();
            return bb;
        }
    };

    private static final ThreadLocal<ByteBuffer> FIXED = new ThreadLocal<ByteBuffer>() {
        @Override
        protected ByteBuffer initialValue() {
            return ByteBuffer.allocateDirect(MAX_M3UA_PACKET_SIZE);
        }
    };

    @Param({ "legacy", "fixed" })
    public String variant;

    private ThreadLocal<ByteBuffer> tl;

    @org.openjdk.jmh.annotations.Setup
    public void setup() {
        tl = "legacy".equals(variant) ? LEGACY : FIXED;
    }

    @Benchmark
    public void getAndWrite(Blackhole bh) {
        ByteBuffer b = tl.get();
        b.clear();
        b.putLong(42L);
        b.putInt(7);
        b.flip();
        bh.consume(b);
    }
}
