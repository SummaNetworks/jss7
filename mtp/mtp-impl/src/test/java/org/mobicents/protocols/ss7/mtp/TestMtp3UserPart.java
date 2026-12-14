package org.mobicents.protocols.ss7.mtp;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test support: a minimal concrete {@link Mtp3UserPartBaseImpl} plus a listener whose delivery can be blocked.
 *
 * @author ajimenez, created on 14/12/26.
 */
class TestMtp3UserPart extends Mtp3UserPartBaseImpl {

    TestMtp3UserPart() {
        super(null);
    }

    @Override
    public void sendMessage(Mtp3TransferPrimitive msg) throws IOException {
        // not needed by the tests
    }

    /** Starts a CACHED_LQ user part; queueSize == null leaves mtp3.executor.queue.size undefined. */
    static TestMtp3UserPart startCachedLq(int threads, String queueSize) throws Exception {
        System.setProperty(MTP_3_EXECUTOR_TYPE_PROPERTY_KEY, "CACHED_LQ");
        if (queueSize == null) {
            System.clearProperty(MTP_3_EXECUTOR_QUEUE_SIZE_PROPERTY_KEY);
        } else {
            System.setProperty(MTP_3_EXECUTOR_QUEUE_SIZE_PROPERTY_KEY, queueSize);
        }
        TestMtp3UserPart userPart = new TestMtp3UserPart();
        userPart.setDeliveryMessageThreadCount(threads);
        userPart.start();
        return userPart;
    }

    static void clearProperties() {
        System.clearProperty(MTP_3_EXECUTOR_TYPE_PROPERTY_KEY);
        System.clearProperty(MTP_3_EXECUTOR_QUEUE_SIZE_PROPERTY_KEY);
    }

    Mtp3TransferPrimitive newMessage() {
        return getMtp3TransferPrimitiveFactory().createMtp3TransferPrimitive(3, 0, 0, 1, 2, 0, new byte[] { 1 });
    }

    /** Submits one message the same way the network layer does. */
    void submit() {
        sendTransferMessageToLocalUser(newMessage(), 0);
    }

    /** Counts deliveries; blocks every delivery until released when a gate is given. */
    static class CountingListener implements Mtp3UserPartListener {
        final AtomicInteger started = new AtomicInteger();
        final AtomicInteger delivered = new AtomicInteger();
        private final CountDownLatch gate;
        private final long workNanos;

        CountingListener(CountDownLatch gate, long workNanos) {
            this.gate = gate;
            this.workNanos = workNanos;
        }

        @Override
        public void onMtp3TransferMessage(Mtp3TransferPrimitive msg) {
            started.incrementAndGet();
            try {
                if (gate != null) {
                    gate.await();
                }
                if (workNanos > 0) {
                    java.util.concurrent.locks.LockSupport.parkNanos(workNanos);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            delivered.incrementAndGet();
        }

        @Override
        public void onMtp3PauseMessage(Mtp3PausePrimitive msg) {
        }

        @Override
        public void onMtp3ResumeMessage(Mtp3ResumePrimitive msg) {
        }

        @Override
        public void onMtp3StatusMessage(Mtp3StatusPrimitive msg) {
        }

        boolean awaitDelivered(int expected, long timeoutMs) throws InterruptedException {
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (delivered.get() < expected && System.nanoTime() < end) {
                Thread.sleep(5);
            }
            return delivered.get() >= expected;
        }
    }
}
