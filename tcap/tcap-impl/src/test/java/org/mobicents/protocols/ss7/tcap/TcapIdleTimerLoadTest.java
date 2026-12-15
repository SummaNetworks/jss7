package org.mobicents.protocols.ss7.tcap;

import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

import org.testng.annotations.Test;

/**
 * Microbenchmark of the TCAP dialog idle timer path ({@code DialogImpl.restartIdleTimer}, called once per TCAP message),
 * without SCCP/M3UA/network. Group "load": skipped by the default build.
 *
 * <pre>
 * mvn -pl tcap/tcap-impl -am test -Dgroups=load -Dtest=TcapIdleTimerLoadTest \
 *     -DfailIfNoTests=false -Dsurefire.failIfNoSpecifiedTests=false
 * </pre>
 *
 * System properties (all optional):
 * <ul>
 * <li>{@code tcap.bench.timer}: comma separated timer executors to compare, one run each. {@code pool4} = the provider's
 * today's {@code newScheduledThreadPool(4)} (default first); {@code shards:N} = N single-thread pools with remove-on-cancel,
 * dialogs assigned round-robin; {@code pool4roc} = the same pool of 4 with remove-on-cancel (only
 * {@code setRemoveOnCancelPolicy(true)}); {@code sweeper:TICK_MS} = MODEL of a sweeper (not real production code): a
 * message only does a volatile write on a per-dialog entry, one thread scans a ConcurrentHashMap of the entries every
 * TICK_MS and counts the expired ones. It measures the cost of the mechanism, not its correctness. Default
 * {@code pool4,shards:16}.
 * <p>
 * The REAL variants run the production code of {@code TCAPProviderImpl}/{@code DialogImpl}, with the timer options set
 * as the system properties of the provider and the dialogs created through the provider:
 * {@code shards-real:N} ({@code tcap.timer.shards=N}), {@code sweeper-real[:TICK_MS]} ({@code tcap.idle.sweeper=true},
 * tick default 1000) and {@code both-real:N[:TICK_MS]}. They also print the real sweeper scan time
 * ({@code scanMsAvg}/{@code scanMsMax}); {@code queueMax}/{@code queueEnd} are the pending tasks of the provider's
 * timer queue(s).</li>
 * <li>{@code tcap.bench.dialogs}: live dialogs (default 20000).</li>
 * <li>{@code tcap.bench.threads}: producer threads calling restartIdleTimer (default 8).</li>
 * <li>{@code tcap.bench.rate}: target total restarts/s; 0 = as fast as possible (default 0). A realistic value is
 * dialogs/s x messages per dialog, e.g. 4500 x 5 = 22500.</li>
 * <li>{@code tcap.bench.seconds}: measured duration (default 30). The queue garbage plateaus after one idle timeout, so
 * use at least 2 x idle.</li>
 * <li>{@code tcap.bench.warmup.seconds}: warm-up, excluded from the latency/throughput stats (default 3).</li>
 * <li>{@code tcap.bench.idle.ms}: dialog idle timeout (default 10000; production default is 60000).</li>
 * </ul>
 * One summary line per variant is printed, prefixed {@code TCAP-IDLE-BENCH}. It reports and only asserts that the run
 * completed; numbers depend on the hardware. Run the same command against another build (e.g. with the lazy idle timer)
 * to compare.
 *
 * @author ajimenez, created on 14/12/26.
 */
@Test(groups = "load")
public class TcapIdleTimerLoadTest {

    private static final int BUCKETS = 512;

    private static String prop(String name, String def) {
        return System.getProperty(name, def);
    }

    private static long longProp(String name, long def) {
        return Long.parseLong(prop(name, String.valueOf(def)));
    }

    /** Log-linear histogram (8 sub-buckets per power of two) of nanosecond values. One per thread, no sharing. */
    static final class Histogram {
        final long[] counts = new long[BUCKETS];
        long max;
        long total;

        static int index(long ns) {
            if (ns < 8) {
                return (int) ns;
            }
            int msb = 63 - Long.numberOfLeadingZeros(ns);
            return (msb - 2) * 8 + (int) ((ns >>> (msb - 3)) & 7);
        }

        static long lowerBound(int idx) {
            if (idx < 8) {
                return idx;
            }
            int msb = idx / 8 + 2;
            return (8L + (idx % 8)) << (msb - 3);
        }

        void record(long ns) {
            counts[index(ns)]++;
            total++;
            if (ns > max) {
                max = ns;
            }
        }

        void add(Histogram o) {
            for (int i = 0; i < BUCKETS; i++) {
                counts[i] += o.counts[i];
            }
            total += o.total;
            max = Math.max(max, o.max);
        }

        long percentile(double p) {
            if (total == 0) {
                return 0;
            }
            long target = (long) Math.ceil(total * p);
            long acc = 0;
            for (int i = 0; i < BUCKETS; i++) {
                acc += counts[i];
                if (acc >= target) {
                    return lowerBound(i);
                }
            }
            return max;
        }
    }

    /** The timer options of a REAL variant (null shards = pool, null sweeper = off). */
    private static final class RealOptions {
        String shards;
        String sweeper;
        String tick;

        static RealOptions parse(String variant) {
            String[] p = variant.split(":");
            RealOptions o = new RealOptions();
            if (p[0].equals("shards-real")) {
                o.shards = p[1];
            } else if (p[0].equals("sweeper-real")) {
                o.sweeper = "true";
                o.tick = p.length > 1 ? p[1] : null;
            } else if (p[0].equals("both-real")) {
                o.shards = p[1];
                o.sweeper = "true";
                o.tick = p.length > 2 ? p[2] : null;
            } else {
                return null;
            }
            return o;
        }
    }

    /** The timer executor(s) of one run. */
    private static final class Timers {
        final String name;
        final ScheduledThreadPoolExecutor[] pools;

        Timers(String name) {
            this.name = name;
            if (name.equals("pool4")) {
                pools = new ScheduledThreadPoolExecutor[] { (ScheduledThreadPoolExecutor) Executors.newScheduledThreadPool(4) };
            } else if (name.equals("pool4roc")) {
                ScheduledThreadPoolExecutor e = new ScheduledThreadPoolExecutor(4);
                e.setRemoveOnCancelPolicy(true);
                pools = new ScheduledThreadPoolExecutor[] { e };
            } else if (name.startsWith("sweeper:") || RealOptions.parse(name) != null) {
                pools = new ScheduledThreadPoolExecutor[0];
            } else if (name.startsWith("shards:")) {
                int n = Integer.parseInt(name.substring("shards:".length()));
                if (n < 1) {
                    throw new IllegalArgumentException("shards:N needs N >= 1");
                }
                pools = new ScheduledThreadPoolExecutor[n];
                for (int i = 0; i < n; i++) {
                    pools[i] = new ScheduledThreadPoolExecutor(1);
                    pools[i].setRemoveOnCancelPolicy(true);
                }
            } else {
                throw new IllegalArgumentException("Unknown tcap.bench.timer variant: " + name);
            }
        }

        ScheduledExecutorService forDialog(int i) {
            return pools.length == 0 ? null : pools[i % pools.length];
        }

        int queueSize() {
            int n = 0;
            for (ThreadPoolExecutor p : pools) {
                n += p.getQueue().size();
            }
            return n;
        }

        void shutdown() {
            for (ThreadPoolExecutor p : pools) {
                p.shutdownNow();
            }
        }
    }

    /** Per-dialog entry of the sweeper model. */
    private static final class Entry {
        volatile long last;
    }

    /** What a message does to the idle timer. */
    private interface Restarter {
        void restart(int i);
    }

    /** Model of a sweeper thread: scans the entries every tick and counts the expired ones. */
    private static final class Sweeper extends Thread {
        final java.util.concurrent.ConcurrentHashMap<Long, Entry> map;
        final long tickMs;
        final long idleNs;
        volatile boolean stop;
        volatile boolean measuring;
        long scans;
        long scanNsTotal;
        long scanNsMax;
        long expired;

        Sweeper(java.util.concurrent.ConcurrentHashMap<Long, Entry> map, long tickMs, long idleMs) {
            super("tcap-idle-bench-sweeper");
            this.map = map;
            this.tickMs = tickMs;
            this.idleNs = idleMs * 1_000_000L;
            setDaemon(true);
        }

        @Override
        public void run() {
            while (!stop) {
                long s = System.nanoTime();
                long exp = 0;
                for (Entry e : map.values()) {
                    if (s - e.last >= idleNs) {
                        exp++;
                    }
                }
                long took = System.nanoTime() - s;
                if (measuring) {
                    scans++;
                    scanNsTotal += took;
                    scanNsMax = Math.max(scanNsMax, took);
                    expired += exp;
                }
                LockSupport.parkNanos(tickMs * 1_000_000L);
            }
        }
    }

    @Test
    public void idleTimerRestartLoad() throws Exception {
        final int dialogs = (int) longProp("tcap.bench.dialogs", 20000);
        final int threads = (int) longProp("tcap.bench.threads", 8);
        final long rate = longProp("tcap.bench.rate", 0);
        final long seconds = longProp("tcap.bench.seconds", 30);
        final long warmup = longProp("tcap.bench.warmup.seconds", 3);
        final long idleMs = longProp("tcap.bench.idle.ms", 10000);

        for (String variant : prop("tcap.bench.timer", "pool4,shards:16").split(",")) {
            runVariant(variant.trim(), dialogs, threads, rate, seconds, warmup, idleMs);
        }
    }

    private void runVariant(String variant, final int dialogs, final int threads, final long rate, long seconds, long warmup,
            long idleMs) throws Exception {
        RealOptions real = RealOptions.parse(variant);
        TcapIdleTimerFixture fixture = real == null ? new TcapIdleTimerFixture(197, idleMs) : new TcapIdleTimerFixture(197,
                idleMs, real.shards, real.sweeper, real.tick);
        Timers timers = new Timers(variant);
        try {
            final Restarter restarter;
            Sweeper sweeper = null;
            if (real != null) {
                final DialogImpl[] ds = new DialogImpl[dialogs];
                for (int i = 0; i < dialogs; i++) {
                    ds[i] = fixture.newRegisteredDialog();
                }
                restarter = new Restarter() {
                    public void restart(int i) {
                        TcapIdleTimerFixture.restartIdleTimer(ds[i]);
                    }
                };
            } else if (variant.startsWith("sweeper:")) {
                final Entry[] es = new Entry[dialogs];
                java.util.concurrent.ConcurrentHashMap<Long, Entry> map = new java.util.concurrent.ConcurrentHashMap<Long, Entry>(
                        1000, 0.75f, 100);
                for (int i = 0; i < dialogs; i++) {
                    es[i] = new Entry();
                    es[i].last = System.nanoTime();
                    map.put(i + 1L, es[i]);
                }
                restarter = new Restarter() {
                    public void restart(int i) {
                        es[i].last = System.nanoTime();
                    }
                };
                sweeper = new Sweeper(map, Long.parseLong(variant.substring("sweeper:".length())), idleMs);
                sweeper.start();
            } else {
                final DialogImpl[] ds = new DialogImpl[dialogs];
                for (int i = 0; i < dialogs; i++) {
                    ds[i] = fixture.newDialog(i + 1L, timers.forDialog(i));
                }
                restarter = new Restarter() {
                    public void restart(int i) {
                        TcapIdleTimerFixture.restartIdleTimer(ds[i]);
                    }
                };
            }

            final AtomicBoolean measuring = new AtomicBoolean(false);
            final AtomicBoolean stop = new AtomicBoolean(false);
            final CountDownLatch done = new CountDownLatch(threads);
            final Histogram[] hist = new Histogram[threads];
            final long[] restarts = new long[threads];
            final long perThreadIntervalNs = rate > 0 ? 1_000_000_000L * threads / rate : 0;

            List<Thread> producers = new ArrayList<Thread>();
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                hist[t] = new Histogram();
                Thread th = new Thread("tcap-idle-bench-" + t) {
                    @Override
                    public void run() {
                        try {
                            int i = tid;
                            long next = System.nanoTime();
                            while (!stop.get()) {
                                if (perThreadIntervalNs > 0) {
                                    next += perThreadIntervalNs;
                                    long wait = next - System.nanoTime();
                                    if (wait > 0) {
                                        LockSupport.parkNanos(wait);
                                    }
                                }
                                long s = System.nanoTime();
                                restarter.restart(i);
                                long e = System.nanoTime();
                                if (measuring.get()) {
                                    hist[tid].record(e - s);
                                    restarts[tid]++;
                                }
                                i += threads;
                                if (i >= dialogs) {
                                    i = tid;
                                }
                            }
                        } finally {
                            done.countDown();
                        }
                    }
                };
                th.setDaemon(true);
                producers.add(th);
            }
            for (Thread th : producers) {
                th.start();
            }

            // warm-up, then measured window with a 1 s sampler of the timer queue size(s)
            Thread.sleep(warmup * 1000);
            int timeoutsBefore = fixture.timeoutCount.get();
            measuring.set(true);
            if (sweeper != null) {
                sweeper.measuring = true;
            }
            TCAPProviderImpl provider = fixture.provider();
            long scans0 = provider.getSweepScans();
            long scanNs0 = provider.getSweepNanosTotal();
            long t0 = System.nanoTime();
            long queueMax = 0;
            for (long s = 0; s < seconds; s++) {
                Thread.sleep(1000);
                queueMax = Math.max(queueMax, real != null ? provider.getTimerQueueSize() : timers.queueSize());
            }
            measuring.set(false);
            if (sweeper != null) {
                sweeper.measuring = false;
                sweeper.stop = true;
            }
            long elapsedNs = System.nanoTime() - t0;
            stop.set(true);
            assertTrue(done.await(30, java.util.concurrent.TimeUnit.SECONDS), "producers did not stop");

            int queueEnd = real != null ? provider.getTimerQueueSize() : timers.queueSize();
            // garbage still referenced by the timer queue(s) counts here, it is what the cancelled tasks retain
            System.gc();
            Runtime rt = Runtime.getRuntime();
            long heapMb = (rt.totalMemory() - rt.freeMemory()) >> 20;
            int timeouts = fixture.timeoutCount.get() - timeoutsBefore;
            String sweep = "";
            if (sweeper != null) {
                sweeper.join(5000);
                timeouts = (int) sweeper.expired;
                sweep = String.format(" scanMsAvg=%.2f scanMsMax=%.2f", sweeper.scans == 0 ? 0 : sweeper.scanNsTotal / 1e6
                        / sweeper.scans, sweeper.scanNsMax / 1e6);
            }

            if (real != null && real.sweeper != null) {
                long scans = provider.getSweepScans() - scans0;
                sweep = String.format(" scanMsAvg=%.2f scanMsMax=%.2f scans=%d", scans == 0 ? 0 : (provider.getSweepNanosTotal()
                        - scanNs0) / 1e6 / scans, provider.getSweepNanosMax() / 1e6, scans);
            }

            Histogram all = new Histogram();
            long total = 0;
            for (int t = 0; t < threads; t++) {
                all.add(hist[t]);
                total += restarts[t];
            }
            System.out.println(String.format(
                    "TCAP-IDLE-BENCH variant=%s dialogs=%d threads=%d rate=%d idleMs=%d seconds=%d restarts=%d "
                            + "restartsPerSec=%d p50us=%.1f p99us=%.1f p999us=%.1f maxus=%.1f queueMax=%d queueEnd=%d "
                            + "heapMB=%d timeouts=%d%s",
                    variant, dialogs, threads, rate, idleMs, seconds, total, (long) (total * 1e9 / elapsedNs),
                    all.percentile(0.50) / 1000.0, all.percentile(0.99) / 1000.0, all.percentile(0.999) / 1000.0,
                    all.max / 1000.0, queueMax, queueEnd, heapMb, timeouts, sweep));
            assertTrue(total > 0, "no restarts were measured");
        } finally {
            timers.shutdown();
            fixture.stop();
        }
    }
}
