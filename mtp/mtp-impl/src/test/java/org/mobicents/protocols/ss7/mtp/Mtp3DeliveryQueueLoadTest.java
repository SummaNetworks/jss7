package org.mobicents.protocols.ss7.mtp;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

/**
 * Load tests for the CACHED_LQ delivery executor. Group "load": skipped by the default build, run with
 * {@code mvn test -Dgroups=load}. Duration of the sustained test: {@code -Dmtp3.load.seconds=N} (default 5).
 *
 * @author ajimenez, created on 14/12/26.
 */
@Test(groups = "load")
public class Mtp3DeliveryQueueLoadTest {

    private static final int THREADS = 4;
    private static final int QUEUE = 100;
    private static final int PRODUCERS = 8;
    private static final int PER_PRODUCER = 5000;

    private TestMtp3UserPart userPart;
    private CountDownLatch gate;

    @AfterMethod(alwaysRun = true)
    public void tearDown() throws Exception {
        if (gate != null) {
            gate.countDown();
            gate = null;
        }
        if (userPart != null) {
            userPart.stop();
            userPart = null;
        }
        TestMtp3UserPart.clearProperties();
    }

    private ThreadPoolExecutor pool() {
        return (ThreadPoolExecutor) userPart.getMsgDeliveryExecutor();
    }

    /** Result of a saturation phase. */
    private static class Saturation {
        int submitted;
        int producerErrors;
        int maxPoolSize;
        int maxQueueSize;
    }

    /** Blocks every worker and floods the user part from several producers. Returns after producers finish. */
    private Saturation saturate(final TestMtp3UserPart.CountingListener listener) throws Exception {
        final Saturation result = new Saturation();
        final AtomicInteger errors = new AtomicInteger();
        final AtomicBoolean running = new AtomicBoolean(true);

        Thread sampler = new Thread("load-sampler") {
            @Override
            public void run() {
                while (running.get()) {
                    result.maxPoolSize = Math.max(result.maxPoolSize, pool().getPoolSize());
                    result.maxQueueSize = Math.max(result.maxQueueSize, pool().getQueue().size());
                    Thread.yield();
                }
            }
        };
        sampler.start();

        final CountDownLatch start = new CountDownLatch(1);
        Thread[] producers = new Thread[PRODUCERS];
        for (int p = 0; p < PRODUCERS; p++) {
            producers[p] = new Thread("load-producer-" + p) {
                @Override
                public void run() {
                    try {
                        start.await();
                        for (int i = 0; i < PER_PRODUCER; i++) {
                            try {
                                userPart.submit();
                            } catch (Throwable t) {
                                errors.incrementAndGet();
                            }
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
            };
            producers[p].start();
        }
        start.countDown();
        for (Thread producer : producers) {
            producer.join();
        }
        running.set(false);
        sampler.join();

        result.submitted = PRODUCERS * PER_PRODUCER;
        result.producerErrors = errors.get();
        return result;
    }

    /** 4.1 - far more messages than N + queue while workers are blocked. */
    @Test
    public void saturationNeverThrowsAndAccountsForEveryMessage() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(THREADS, String.valueOf(QUEUE));
        gate = new CountDownLatch(1);
        TestMtp3UserPart.CountingListener listener = new TestMtp3UserPart.CountingListener(gate, 0);
        userPart.addMtp3UserPartListener(listener);

        Saturation s = saturate(listener);

        assertEquals(s.producerErrors, 0, "no producer may see an exception");
        assertTrue(s.maxPoolSize <= THREADS, "pool grew above N: " + s.maxPoolSize);
        assertTrue(s.maxQueueSize <= QUEUE, "queue above capacity: " + s.maxQueueSize);
        int accepted = THREADS + QUEUE;
        assertEquals(userPart.getRejectedMessageCount(), s.submitted - accepted);

        gate.countDown();
        assertTrue(listener.awaitDelivered(accepted, 10000));
        assertEquals(listener.delivered.get() + userPart.getRejectedMessageCount(), s.submitted);
    }

    /** 4.2 - after saturation and drain, a batch below capacity is delivered completely. */
    @Test
    public void recoversAfterSaturation() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(THREADS, String.valueOf(QUEUE));
        gate = new CountDownLatch(1);
        TestMtp3UserPart.CountingListener listener = new TestMtp3UserPart.CountingListener(gate, 0);
        userPart.addMtp3UserPartListener(listener);

        saturate(listener);
        gate.countDown();
        int accepted = THREADS + QUEUE;
        assertTrue(listener.awaitDelivered(accepted, 10000));
        long droppedBefore = userPart.getRejectedMessageCount();

        int batch = QUEUE / 2;
        for (int i = 0; i < batch; i++) {
            userPart.submit();
        }
        assertTrue(listener.awaitDelivered(accepted + batch, 10000));
        assertEquals(userPart.getRejectedMessageCount(), droppedBefore, "no new drops after recovery");
    }

    /** 4.3 - sustained load below capacity: the new sizing reaches N threads and drops nothing. */
    @Test
    public void sustainedLoadBelowCapacityDropsNothingAndUsesAllThreads() throws Exception {
        final int n = 8;
        final int seconds = Integer.getInteger("mtp3.load.seconds", 5);
        final long workNanos = TimeUnit.MILLISECONDS.toNanos(1);
        final long intervalNanos = TimeUnit.MICROSECONDS.toNanos(500); // 2000 msg/s vs ~4000/s for N/2 threads

        // old configuration: core N/2, max N, queue 1000 (replicated here, it no longer exists in production)
        final AtomicInteger oldDone = new AtomicInteger();
        ThreadPoolExecutor oldPool = new ThreadPoolExecutor(n / 2, n, 60, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(1000));
        // new configuration: the production executor
        userPart = TestMtp3UserPart.startCachedLq(n, "1000");
        TestMtp3UserPart.CountingListener listener = new TestMtp3UserPart.CountingListener(null, workNanos);
        userPart.addMtp3UserPartListener(listener);

        Runnable oldTask = new Runnable() {
            @Override
            public void run() {
                LockSupport.parkNanos(workNanos);
                oldDone.incrementAndGet();
            }
        };

        long total = TimeUnit.SECONDS.toNanos(seconds) / intervalNanos;
        long begin = System.nanoTime();
        for (long i = 0; i < total; i++) {
            long target = begin + i * intervalNanos;
            long wait;
            while ((wait = target - System.nanoTime()) > 0) {
                LockSupport.parkNanos(wait);
            }
            oldPool.execute(oldTask);
            userPart.submit();
        }

        assertTrue(listener.awaitDelivered((int) total, 10000), "delivered " + listener.delivered.get() + "/" + total);
        int newLargest = pool().getLargestPoolSize();
        int oldLargest = oldPool.getLargestPoolSize();
        oldPool.shutdown();
        System.out.println("[load] " + total + " msgs in " + seconds + "s: old(N/2..N) largest pool=" + oldLargest
                + ", new(N..N) largest pool=" + newLargest);

        assertEquals(userPart.getRejectedMessageCount(), 0);
        assertEquals(newLargest, n, "new sizing should reach N threads");
        assertEquals(oldLargest, n / 2, "old sizing never leaves core while the queue does not fill");
    }
}
