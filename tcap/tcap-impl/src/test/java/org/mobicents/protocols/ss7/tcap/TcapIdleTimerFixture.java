package org.mobicents.protocols.ss7.tcap;

import java.io.File;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.SccpProvider;
import org.mobicents.protocols.ss7.sccp.impl.parameter.SccpAddressImpl;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.tcap.api.TCListener;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.Dialog;

/**
 * Builds a TCAP stack on a stub SCCP provider and lets a test create {@link DialogImpl} objects, either on an executor of
 * its choice or through the provider (so they are registered like in production), and call the (private)
 * {@code restartIdleTimer} on them. The timer options ({@code tcap.timer.shards}, {@code tcap.idle.sweeper},
 * {@code tcap.idle.sweeper.tick.ms}) are set around {@code start()} only and restored afterwards. No production code is
 * touched.
 *
 * @author ajimenez, created on 14/12/26.
 */
class TcapIdleTimerFixture {

    private static final MethodHandle RESTART_IDLE_TIMER = privateMethod("restartIdleTimer");
    private static final MethodHandle STOP_IDLE_TIMER = privateMethod("stopIdleTimer");

    private static MethodHandle privateMethod(String name) {
        try {
            Method m = DialogImpl.class.getDeclaredMethod(name);
            m.setAccessible(true);
            return MethodHandles.lookup().unreflect(m);
        } catch (Exception e) {
            throw new IllegalStateException("DialogImpl." + name + "() not found (renamed?): " + e, e);
        }
    }

    static final String SHARDS = "tcap.timer.shards";
    static final String SWEEPER = "tcap.idle.sweeper";
    static final String TICK = "tcap.idle.sweeper.tick.ms";

    /** What a test does when a dialog timeout is notified (after it is recorded). May throw. */
    interface TimeoutAction {
        void onTimeout(Dialog d);
    }

    private final TCAPStackImpl stack;
    private final TCAPProviderImpl provider;
    private final File persistDir;

    /** dialog id -> System.nanoTime() of the onDialogTimeout notification. */
    final ConcurrentHashMap<Long, Long> timeouts = new ConcurrentHashMap<Long, Long>();
    final AtomicInteger timeoutCount = new AtomicInteger();
    /** dialog id -> number of onDialogTimeout notifications. */
    final ConcurrentHashMap<Long, AtomicInteger> timeoutsPerDialog = new ConcurrentHashMap<Long, AtomicInteger>();
    volatile TimeoutAction timeoutAction;
    /** Number of onInvokeTimeout notifications and the System.nanoTime() of the last one. */
    final AtomicInteger invokeTimeoutCount = new AtomicInteger();
    volatile long invokeTimeoutAtNanos;

    private final String shards;
    private final String sweeper;
    private final String tick;
    private final SccpAddress address = new SccpAddressImpl(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, null, 1, 8);

    TcapIdleTimerFixture(int ssn, long idleTimeoutMs) throws Exception {
        this(ssn, idleTimeoutMs, null, null, null);
    }

    /** A null option is left unset while the provider starts. */
    TcapIdleTimerFixture(int ssn, long idleTimeoutMs, String shards, String sweeper, String tickMs) throws Exception {
        this.shards = shards;
        this.sweeper = sweeper;
        this.tick = tickMs;
        SccpProvider sccp = (SccpProvider) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] { SccpProvider.class }, new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        return defaultValue(method.getReturnType());
                    }
                });
        this.persistDir = Files.createTempDirectory("tcap-idle-bench").toFile();
        this.stack = new TCAPStackImpl("TcapIdleTimerFixture" + ssn, sccp, ssn);
        this.stack.setPersistDir(this.persistDir.getAbsolutePath());
        startStack();
        // the dialog idle timeout can not be lower than the invoke timeout
        this.stack.setInvokeTimeout(Math.min(this.stack.getInvokeTimeout(), idleTimeoutMs));
        this.stack.setDialogIdleTimeout(idleTimeoutMs);
        this.provider = (TCAPProviderImpl) this.stack.getProvider();

        this.provider.addTCListener((TCListener) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] { TCListener.class }, new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        if (method.getName().equals("onInvokeTimeout")) {
                            invokeTimeoutAtNanos = System.nanoTime();
                            invokeTimeoutCount.incrementAndGet();
                        }
                        if (method.getName().equals("onDialogTimeout")) {
                            Dialog d = (Dialog) args[0];
                            AtomicInteger n = timeoutsPerDialog.get(d.getLocalDialogId());
                            if (n == null) {
                                AtomicInteger prev = timeoutsPerDialog.putIfAbsent(d.getLocalDialogId(), n = new AtomicInteger());
                                if (prev != null) {
                                    n = prev;
                                }
                            }
                            n.incrementAndGet();
                            timeouts.put(d.getLocalDialogId(), System.nanoTime());
                            timeoutCount.incrementAndGet();
                            TimeoutAction a = timeoutAction;
                            if (a != null) {
                                a.onTimeout(d);
                            }
                        }
                        return defaultValue(method.getReturnType());
                    }
                }));
    }

    /** Creates a structured dialog whose idle timer runs on {@code executor}. The timer is armed by the constructor. */
    DialogImpl newDialog(long id, ScheduledExecutorService executor) {
        return new DialogImpl(null, null, id, true, executor, this.provider, 0, false);
    }

    TCAPProviderImpl provider() {
        return this.provider;
    }

    TCAPStackImpl stack() {
        return this.stack;
    }

    /** Creates a structured dialog through the provider (registered in its dialog map, like a MAP/CAP user does). */
    DialogImpl newRegisteredDialog() {
        try {
            return (DialogImpl) this.provider.getNewDialog(this.address, null);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Stops the stack and starts it again, with the same options. */
    void restart() throws Exception {
        this.stack.stop();
        startStack();
    }

    /** Starts the stack with the options of this fixture set as system properties, restoring them afterwards. */
    private void startStack() throws Exception {
        String[] names = { SHARDS, SWEEPER, TICK };
        String[] values = { shards, sweeper, tick };
        String[] old = new String[names.length];
        for (int i = 0; i < names.length; i++) {
            old[i] = System.getProperty(names[i]);
            if (values[i] == null) {
                System.clearProperty(names[i]);
            } else {
                System.setProperty(names[i], values[i]);
            }
        }
        try {
            this.stack.start();
        } finally {
            for (int i = 0; i < names.length; i++) {
                if (old[i] == null) {
                    System.clearProperty(names[i]);
                } else {
                    System.setProperty(names[i], old[i]);
                }
            }
        }
    }

    static void stopIdleTimer(DialogImpl d) {
        try {
            STOP_IDLE_TIMER.invoke(d);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    static void restartIdleTimer(DialogImpl d) {
        try {
            RESTART_IDLE_TIMER.invoke(d);
        } catch (RuntimeException e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    private boolean stopped;

    /** Idempotent. */
    void stop() {
        if (this.stopped) {
            return;
        }
        this.stopped = true;
        try {
            this.stack.stop();
        } finally {
            File[] files = this.persistDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
            this.persistDir.delete();
        }
    }

    private static Object defaultValue(Class<?> t) {
        if (!t.isPrimitive() || t == void.class) {
            return null;
        }
        if (t == boolean.class) {
            return Boolean.FALSE;
        }
        if (t == long.class) {
            return 0L;
        }
        if (t == int.class) {
            return 0;
        }
        if (t == short.class) {
            return (short) 0;
        }
        if (t == byte.class) {
            return (byte) 0;
        }
        if (t == char.class) {
            return (char) 0;
        }
        if (t == float.class) {
            return 0f;
        }
        return 0d;
    }
}
