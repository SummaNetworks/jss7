package org.mobicents.protocols.ss7.m3ua.impl;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.ss7.m3ua.impl.message.MessageFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.impl.message.transfer.PayloadDataImpl;
import org.mobicents.protocols.ss7.m3ua.impl.parameter.ParameterFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.message.MessageClass;
import org.mobicents.protocols.ss7.m3ua.message.MessageType;
import org.testng.annotations.Test;

/**
 * TXC-190: the per-thread transmit buffer used by AspFactoryImpl.write() must not leak bytes between messages and must
 * not be shared between threads.
 *
 * @author ajimenez, created on 14/12/26.
 */
public class AspFactorySendBufferTest {

    private final ParameterFactoryImpl parmFactory = new ParameterFactoryImpl();
    private final MessageFactoryImpl messageFactory = new MessageFactoryImpl();

    private PayloadDataImpl message(int size, byte fill) {
        byte[] user = new byte[size];
        Arrays.fill(user, fill);
        PayloadDataImpl msg = (PayloadDataImpl) messageFactory.createMessage(MessageClass.TRANSFER_MESSAGES,
                MessageType.PAYLOAD);
        msg.setData(parmFactory.createProtocolData(1408, 14150, 3, 1, 0, 3, user));
        return msg;
    }

    private byte[] expected(PayloadDataImpl msg) {
        ByteBuffer bb = ByteBuffer.allocate(AspFactoryImpl.MAX_M3UA_PACKET_SIZE);
        msg.encode(bb);
        bb.flip();
        byte[] b = new byte[bb.limit()];
        bb.get(b);
        return b;
    }

    private AspFactoryImpl factory(final List<byte[]> frames) {
        AspFactoryImpl f = new AspFactoryImpl("test", 16, 1L, false);
        f.association = (Association) Proxy.newProxyInstance(Association.class.getClassLoader(),
                new Class<?>[] { Association.class }, new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if ("send".equals(method.getName())) {
                            frames.add(((org.mobicents.protocols.api.PayloadData) args[0]).getData());
                        }
                        Class<?> r = method.getReturnType();
                        if (r == boolean.class) {
                            return Boolean.FALSE;
                        }
                        if (r == int.class) {
                            return 0;
                        }
                        if (r == long.class) {
                            return 0L;
                        }
                        return null;
                    }
                });
        return f;
    }

    @Test
    public void largeMessageThenSmallOneHasNoResidualBytes() {
        List<byte[]> frames = Collections.synchronizedList(new ArrayList<byte[]>());
        AspFactoryImpl f = factory(frames);
        PayloadDataImpl large = message(900, (byte) 0x7E);
        PayloadDataImpl small = message(4, (byte) 0x11);

        f.write(large);
        f.write(small);

        assertEquals(frames.size(), 2);
        assertEquals(frames.get(0), expected(large));
        assertEquals(frames.get(1), expected(small));
        assertTrue(frames.get(1).length < frames.get(0).length);
    }

    @Test
    public void firstFrameIsNotChangedBySubsequentSends() {
        List<byte[]> frames = Collections.synchronizedList(new ArrayList<byte[]>());
        AspFactoryImpl f = factory(frames);
        PayloadDataImpl first = message(500, (byte) 0x22);
        byte[] expectedFirst = expected(first);

        f.write(first);
        byte[] sent = frames.get(0);
        f.write(message(500, (byte) 0x33));

        assertEquals(sent, expectedFirst);
    }

    @Test
    public void concurrentSendersProduceUncorruptedFrames() throws Exception {
        final int threads = 8;
        final int perThread = 2000;
        final List<byte[]> frames = Collections.synchronizedList(new ArrayList<byte[]>());
        final AspFactoryImpl f = factory(frames);
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(threads);
        final AtomicReference<Throwable> error = new AtomicReference<Throwable>();

        // Each thread sends messages with its own fill byte and its own size; every frame must match exactly.
        // Message objects hold mutable encoding state, so each thread gets its own instance (the factory is shared).
        final PayloadDataImpl[] msgs = new PayloadDataImpl[threads];
        final byte[][] exp = new byte[threads][];
        for (int i = 0; i < threads; i++) {
            msgs[i] = message(50 + i * 100, (byte) (0x40 + i));
            exp[i] = expected(msgs[i]);
        }

        for (int i = 0; i < threads; i++) {
            final int idx = i;
            new Thread() {
                @Override
                public void run() {
                    try {
                        start.await();
                        for (int n = 0; n < perThread; n++) {
                            f.write(msgs[idx]);
                        }
                    } catch (Throwable t) {
                        error.set(t);
                    } finally {
                        done.countDown();
                    }
                }
            }.start();
        }
        start.countDown();
        done.await();

        assertEquals(error.get(), null);
        assertEquals(frames.size(), threads * perThread);
        for (byte[] frame : frames) {
            boolean matched = false;
            for (int i = 0; i < threads && !matched; i++) {
                matched = Arrays.equals(frame, exp[i]);
            }
            assertTrue(matched, "corrupted frame detected");
        }
    }
}
