package org.mobicents.protocols.ss7.tcap;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.mobicents.protocols.ss7.sccp.SccpListener;
import org.mobicents.protocols.ss7.sccp.message.SccpNoticeMessage;
import org.mobicents.protocols.ss7.sccp.parameter.ReturnCause;
import org.mobicents.protocols.ss7.tcap.api.TCAPSendException;
import org.mobicents.protocols.ss7.tcap.api.tc.component.InvokeClass;
import org.mobicents.protocols.ss7.tcap.api.tc.component.OperationState;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.Dialog;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndRequest;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TerminationType;
import org.mobicents.protocols.ss7.tcap.asn.InvokeImpl;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

/**
 * Tests of the timer options of {@link TCAPProviderImpl}: {@code tcap.timer.shards}, {@code tcap.idle.sweeper} and
 * {@code tcap.idle.sweeper.tick.ms}. They set JVM system properties while the provider starts, so they must not run in
 * parallel with other stack tests: group "load" (skipped by the default build), run with
 * {@code mvn -pl tcap/tcap-impl -am test -Dgroups=load -Dtest=TcapTimerOptionsTest}.
 *
 * @author ajimenez, created on 14/12/26.
 */
@Test(groups = "load")
public class TcapTimerOptionsTest {

    private static final int SSN = 199;
    private static final long EARLY_SLACK_MS = 20;

    /** default, shards, sweeper, sweeper + shards. The sweeper ones use a tick of 100 ms. */
    private static final String[][] COMBOS = { { "default", null, null, "" }, { "shards16", "16", null, "" },
            { "sweeper", null, "true", "100" }, { "sweeper+shards16", "16", "true", "100" } };

    private final List<TcapIdleTimerFixture> fixtures = new ArrayList<TcapIdleTimerFixture>();

    private TcapIdleTimerFixture fixture(long idleMs, String shards, String sweeper, String tick) throws Exception {
        TcapIdleTimerFixture f = new TcapIdleTimerFixture(SSN, idleMs, shards, sweeper, "".equals(tick) ? null : tick);
        fixtures.add(f);
        return f;
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        for (TcapIdleTimerFixture f : fixtures) {
            try {
                f.stop();
            } catch (RuntimeException e) {
                // already stopped by the test
            }
        }
        fixtures.clear();
    }

    // ---------------------------------------------------------------- helpers

    private static Set<Thread> liveThreads() {
        return new HashSet<Thread>(Thread.getAllStackTraces().keySet());
    }

    /** Live threads whose name starts with prefix and that are not in {@code before}. */
    private static List<Thread> newThreads(Set<Thread> before, String prefix) {
        List<Thread> res = new ArrayList<Thread>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.isAlive() && t.getName().startsWith(prefix) && !before.contains(t)) {
                res.add(t);
            }
        }
        return res;
    }

    private static boolean allDead(List<Thread> threads, long maxMs) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxMs);
        while (true) {
            boolean alive = false;
            for (Thread t : threads) {
                alive |= t.isAlive();
            }
            if (!alive) {
                return true;
            }
            if (System.nanoTime() > end) {
                return false;
            }
            Thread.sleep(10);
        }
    }

    private static Object field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }

    private static long msSince(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static void sleep(long ms) throws InterruptedException {
        Thread.sleep(ms);
    }

    private static int timeouts(TcapIdleTimerFixture f, Dialog d) {
        java.util.concurrent.atomic.AtomicInteger n = f.timeoutsPerDialog.get(d.getLocalDialogId());
        return n == null ? 0 : n.get();
    }

    private static boolean await(java.util.concurrent.Callable<Boolean> c, long maxMs) throws Exception {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxMs);
        while (System.nanoTime() < end) {
            if (c.call()) {
                return true;
            }
            Thread.sleep(5);
        }
        return c.call();
    }

    /** Collects the WARN+ messages of TCAPProviderImpl. */
    private static final class Capture extends AbstractAppender {
        final List<String> messages = new CopyOnWriteArrayList<String>();

        Capture() {
            super("tcap-timer-options-capture", (Filter) null, null);
        }

        @Override
        public void append(LogEvent event) {
            messages.add(event.getLevel() + " " + event.getMessage().getFormattedMessage());
        }

        boolean mentions(String text) {
            for (String m : messages) {
                if (m.startsWith("WARN") && m.contains(text)) {
                    return true;
                }
            }
            return false;
        }
    }

    private static Capture startCapture() {
        LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
        Configuration cfg = ctx.getConfiguration();
        Capture cap = new Capture();
        cap.start();
        LoggerConfig lc = new LoggerConfig(TCAPProviderImpl.class.getName(), Level.WARN, true);
        lc.addAppender(cap, null, null);
        cfg.addLogger(TCAPProviderImpl.class.getName(), lc);
        ctx.updateLoggers();
        return cap;
    }

    private static void stopCapture(Capture cap) {
        LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
        ctx.getConfiguration().removeLogger(TCAPProviderImpl.class.getName());
        ctx.updateLoggers();
        cap.stop();
    }

    // ---------------------------------------------------------------- 1. configuration

    @Test
    public void allPropertiesUnsetKeepsTheClassicTimers() throws Exception {
        Set<Thread> before = liveThreads();
        TcapIdleTimerFixture f = fixture(60000, null, null, null);
        TCAPProviderImpl p = f.provider();

        assertEquals(p.getTimerShards(), 0);
        assertFalse(p.isSweeperMode());
        assertEquals(p.getSweeperTickMs(), 1000L);
        assertTrue(p._EXECUTOR instanceof ScheduledThreadPoolExecutor);
        ScheduledThreadPoolExecutor pool = (ScheduledThreadPoolExecutor) p._EXECUTOR;
        assertEquals(pool.getCorePoolSize(), 4);
        assertFalse(pool.getRemoveOnCancelPolicy());
        assertSame(p.timerExecutor(), p._EXECUTOR);
        assertEquals(newThreads(before, "Tcap-Timer-").size(), 0);
        assertEquals(newThreads(before, "Tcap-Idle-Sweeper").size(), 0);
    }

    @Test
    public void invalidValuesFallBackToTheDefaultsWithAWarning() throws Exception {
        for (String bad : new String[] { "abc", "-3" }) {
            Capture cap = startCapture();
            try {
                TcapIdleTimerFixture f = fixture(60000, bad, null, null);
                assertEquals(f.provider().getTimerShards(), 0, "shards=" + bad);
                assertTrue(cap.mentions("'" + bad + "'"), "no warning naming " + bad + ": " + cap.messages);
                f.stop();
            } finally {
                stopCapture(cap);
            }
        }
        for (String bad : new String[] { "0", "-5", "abc" }) {
            Capture cap = startCapture();
            try {
                TcapIdleTimerFixture f = fixture(60000, null, "true", bad);
                assertEquals(f.provider().getSweeperTickMs(), 1000L, "tick=" + bad);
                assertTrue(f.provider().isSweeperMode());
                assertTrue(cap.mentions("'" + bad + "'"), "no warning naming " + bad + ": " + cap.messages);
                f.stop();
            } finally {
                stopCapture(cap);
            }
        }
        // shards=0 means off, silently; any sweeper value but true means off
        TcapIdleTimerFixture f = fixture(60000, "0", "yes", "250");
        assertEquals(f.provider().getTimerShards(), 0);
        assertFalse(f.provider().isSweeperMode());
        assertEquals(f.provider().getSweeperTickMs(), 250L);
    }

    // ---------------------------------------------------------------- 2. shards

    @Test
    public void shardsCreateNamedDaemonThreads() throws Exception {
        Set<Thread> before = liveThreads();
        TcapIdleTimerFixture f = fixture(60000, "16", null, null);
        TCAPProviderImpl p = f.provider();

        assertEquals(p.getTimerShards(), 16);
        List<Thread> threads = newThreads(before, "Tcap-Timer-");
        assertEquals(threads.size(), 16);
        for (Thread t : threads) {
            assertTrue(t.isDaemon());
        }
        ScheduledThreadPoolExecutor[] shards = (ScheduledThreadPoolExecutor[]) field(p, "shards");
        assertEquals(shards.length, 16);
        assertSame(p._EXECUTOR, shards[0]);
        for (ScheduledThreadPoolExecutor e : shards) {
            assertTrue(e.getRemoveOnCancelPolicy());
            assertEquals(e.getCorePoolSize(), 1);
        }
        assertEquals(newThreads(before, "Tcap-Idle-Sweeper").size(), 0);
    }

    @Test
    public void dialogBuiltOutsideTheProviderUsesTheShardsAndSpreads() throws Exception {
        TcapIdleTimerFixture f = fixture(60000, "16", null, null);
        TCAPProviderImpl p = f.provider();
        Set<Object> used = new HashSet<Object>();
        for (long i = 1; i <= 400; i++) {
            // what a replicator does: the provider's default executor, that is shard 0
            DialogImpl d = f.newDialog(i, p._EXECUTOR);
            used.add(field(d, "executor"));
        }
        ScheduledThreadPoolExecutor[] shards = (ScheduledThreadPoolExecutor[]) field(p, "shards");
        assertTrue(used.size() >= 8, "dialogs were not spread over the shards: " + used.size());
        for (Object e : used) {
            boolean isShard = false;
            for (ScheduledThreadPoolExecutor s : shards) {
                isShard |= s == e;
            }
            assertTrue(isShard);
        }
        // and without shards the executor given is kept
        TcapIdleTimerFixture g = fixture(60000, null, null, null);
        DialogImpl d = g.newDialog(1L, g.provider()._EXECUTOR);
        assertSame(field(d, "executor"), g.provider()._EXECUTOR);
    }

    @Test
    public void cancelledTimersDoNotAccumulateOnShards() throws Exception {
        final int dialogs = 200;
        TcapIdleTimerFixture f = fixture(60000, "16", null, null);
        DialogImpl[] ds = new DialogImpl[dialogs];
        for (int i = 0; i < dialogs; i++) {
            ds[i] = f.newRegisteredDialog();
        }
        for (int round = 0; round < 50; round++) {
            for (DialogImpl d : ds) {
                TcapIdleTimerFixture.restartIdleTimer(d);
            }
        }
        assertEquals(f.provider().getTimerQueueSize(), dialogs);
    }

    @Test
    public void invokeTimerRunsOnAShardAfterTheTimeout() throws Exception {
        TcapIdleTimerFixture f = fixture(60000, "16", null, null);
        final AtomicReference<String> thread = new AtomicReference<String>();
        final CountDownLatch fired = new CountDownLatch(1);
        final long[] firedAt = new long[1];
        long t0 = System.nanoTime();
        f.provider().createOperationTimer(new Runnable() {
            public void run() {
                firedAt[0] = System.nanoTime();
                thread.set(Thread.currentThread().getName());
                fired.countDown();
            }
        }, 300);
        assertTrue(fired.await(3, TimeUnit.SECONDS));
        long elapsed = TimeUnit.NANOSECONDS.toMillis(firedAt[0] - t0);
        assertTrue(elapsed >= 300 - EARLY_SLACK_MS && elapsed < 1000, "invoke timer fired after " + elapsed + " ms");
        assertTrue(thread.get().startsWith("Tcap-Timer-"), thread.get());
    }

    @Test
    public void stopLeavesNoShardThreadAndRestartCreatesFreshOnes() throws Exception {
        Set<Thread> before = liveThreads();
        TcapIdleTimerFixture f = fixture(60000, "16", null, null);
        for (int i = 0; i < 100; i++) {
            f.newRegisteredDialog(); // 100 pending 60 s idle timers
        }
        List<Thread> first = newThreads(before, "Tcap-Timer-");
        assertEquals(first.size(), 16);

        f.stack().stop();
        assertTrue(allDead(first, 3000), "shard threads still running after stop");

        // a plain start now (properties unset) uses the shared pool again
        f.stack().start();
        assertEquals(f.provider().getTimerShards(), 0);
    }

    @Test
    public void restartedProviderTimersWork() throws Exception {
        Set<Thread> before = liveThreads();
        TcapIdleTimerFixture f = fixture(60000, "16", null, null);
        List<Thread> first = newThreads(before, "Tcap-Timer-");
        Set<Thread> beforeRestart = liveThreads();
        f.restart();
        assertTrue(allDead(first, 3000));
        assertEquals(f.provider().getTimerShards(), 16);
        assertEquals(newThreads(beforeRestart, "Tcap-Timer-").size(), 16);
        final CountDownLatch fired = new CountDownLatch(1);
        f.provider().createOperationTimer(new Runnable() {
            public void run() {
                fired.countDown();
            }
        }, 100);
        assertTrue(fired.await(3, TimeUnit.SECONDS));
    }

    // ---------------------------------------------------------------- 3. sweeper lifecycle

    @Test
    public void sweeperThreadLifecycle() throws Exception {
        Set<Thread> before = liveThreads();
        TcapIdleTimerFixture off = fixture(500, null, null, null);
        assertEquals(newThreads(before, "Tcap-Idle-Sweeper").size(), 0);
        off.stop();

        TcapIdleTimerFixture f = fixture(500, null, "true", "100");
        List<Thread> first = newThreads(before, "Tcap-Idle-Sweeper");
        assertEquals(first.size(), 1);
        assertTrue(first.get(0).isDaemon());
        assertTrue(f.provider().isSweeperMode());
        assertEquals(f.provider().getSweeperTickMs(), 100L);

        // a handoff in progress (listener busy) while the provider stops
        final CountDownLatch inListener = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        f.timeoutAction = new TcapIdleTimerFixture.TimeoutAction() {
            public void onTimeout(Dialog d) {
                inListener.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        f.newRegisteredDialog();
        assertTrue(inListener.await(3, TimeUnit.SECONDS));
        f.stack().stop();
        release.countDown();
        assertTrue(allDead(first, 3000), "sweeper thread still running after stop");

        Set<Thread> beforeRestart = liveThreads();
        f.restart();
        List<Thread> second = newThreads(beforeRestart, "Tcap-Idle-Sweeper");
        assertEquals(second.size(), 1);
        assertFalse(second.get(0) == first.get(0));
    }

    @Test
    public void sweeperArmsNoTimerPerMessage() throws Exception {
        for (String[] c : new String[][] { { null, "true" }, { "16", "true" } }) {
            TcapIdleTimerFixture f = fixture(60000, c[0], c[1], null);
            final int dialogs = 100;
            DialogImpl[] ds = new DialogImpl[dialogs];
            for (int i = 0; i < dialogs; i++) {
                ds[i] = f.newRegisteredDialog();
            }
            for (int round = 0; round < 100; round++) {
                for (DialogImpl d : ds) {
                    TcapIdleTimerFixture.restartIdleTimer(d);
                }
            }
            assertEquals(f.provider().getTimerQueueSize(), 0, "idle timers queued with shards=" + c[0]);
            f.stop();
        }
    }

    @Test
    public void noSecondTimeoutWhileTheFirstIsHandled() throws Exception {
        TcapIdleTimerFixture f = fixture(300, null, "true", "50");
        final CountDownLatch inListener = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        f.timeoutAction = new TcapIdleTimerFixture.TimeoutAction() {
            public void onTimeout(Dialog d) {
                inListener.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        DialogImpl d = f.newRegisteredDialog();
        assertTrue(inListener.await(3, TimeUnit.SECONDS));
        sleep(500); // ten ticks while the listener is busy
        assertEquals(timeouts(f, d), 1);
        release.countDown();
        sleep(500);
        assertEquals(timeouts(f, d), 1);
    }

    @Test
    public void unstructuredAndPreviewDialogsAreNeverTouched() throws Exception {
        TcapIdleTimerFixture f = fixture(300, null, "true", "50");
        TCAPProviderImpl p = f.provider();

        Dialog unstructured = p.getNewUnstructuredDialog(new org.mobicents.protocols.ss7.sccp.impl.parameter.SccpAddressImpl(
                org.mobicents.protocols.ss7.indicator.RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, null, 1, 8), null);
        // a structured dialog built in preview mode (not in the dialog map)
        DialogImpl preview = new DialogImpl(null, null, 777L, true, p._EXECUTOR, p, 0, true);
        TcapIdleTimerFixture.restartIdleTimer(preview);
        // and one built from a PrevewDialogData
        DialogImpl preview2 = new DialogImpl(null, null, 0, p._EXECUTOR, p, new PrevewDialogData(p, 778L), false);
        TcapIdleTimerFixture.restartIdleTimer(preview2);

        sleep(900);
        assertEquals(f.timeoutCount.get(), 0);
        assertEquals(field(unstructured, "sweepState"), 0);
        assertEquals(field(preview, "sweepState"), 0);
        assertEquals(field(preview2, "sweepState"), 0);
        assertFalse(unstructured.isStructured() && field(unstructured, "sweeperMode").equals(Boolean.TRUE));
        assertEquals(field(preview, "sweeperMode"), Boolean.FALSE);
        assertEquals(field(preview2, "sweeperMode"), Boolean.FALSE);
    }

    // ---------------------------------------------------------------- 4. timeout flow in every mode

    @Test
    public void listenerThatKeepsTheDialogAliveSeesAnotherTimeoutAfterAnotherIdlePeriod() throws Exception {
        final long idle = 500;
        for (String[] c : COMBOS) {
            TcapIdleTimerFixture f = fixture(idle, c[1], c[2], c[3]);
            f.timeoutAction = new TcapIdleTimerFixture.TimeoutAction() {
                public void onTimeout(Dialog d) {
                    d.keepAlive();
                }
            };
            long t0 = System.nanoTime();
            DialogImpl d = f.newRegisteredDialog();
            assertTrue(await(count(f, d, 1), idle + 1500), c[0] + ": no first timeout");
            long first = f.timeouts.get(d.getLocalDialogId());
            assertTrue(TimeUnit.NANOSECONDS.toMillis(first - t0) >= idle - EARLY_SLACK_MS, c[0]);
            assertTrue(f.provider().getCurrentDialogsCount() == 1, c[0] + ": the dialog must stay alive");
            assertTrue(await(count(f, d, 2), idle + 1500), c[0] + ": no second timeout");
            long gap = TimeUnit.NANOSECONDS.toMillis(f.timeouts.get(d.getLocalDialogId()) - first);
            assertTrue(gap >= idle - EARLY_SLACK_MS, c[0] + ": second timeout only " + gap + " ms after the first");
            f.stop();
        }
    }

    private static java.util.concurrent.Callable<Boolean> invokeCount(final TcapIdleTimerFixture f, final int n) {
        return new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return f.invokeTimeoutCount.get() >= n;
            }
        };
    }

    private static java.util.concurrent.Callable<Boolean> count(final TcapIdleTimerFixture f, final Dialog d, final int n) {
        return new java.util.concurrent.Callable<Boolean>() {
            public Boolean call() {
                return timeouts(f, d) >= n;
            }
        };
    }

    @Test
    public void listenerThatDoesNothingGetsTheDialogReleased() throws Exception {
        final long idle = 400;
        for (String[] c : COMBOS) {
            TcapIdleTimerFixture f = fixture(idle, c[1], c[2], c[3]);
            f.stack().setStatisticsEnabled(true);
            DialogImpl d = f.newRegisteredDialog();
            assertTrue(await(count(f, d, 1), idle + 1500), c[0]);
            sleep(100);
            assertEquals(f.provider().getCurrentDialogsCount(), 0L, c[0] + ": dialog not released");
            assertEquals(d.getState(), TRPseudoState.Expunged, c[0]);
            sleep(idle + 300);
            assertEquals(timeouts(f, d), 1, c[0] + ": second timeout");
            f.stop();
        }
    }

    /** An invoke sent on the dialog whose operation timer is running (state Sent), like after a TC-BEGIN/CONTINUE. */
    private static InvokeImpl pendingInvoke(TcapIdleTimerFixture f, DialogImpl d, long timeoutMs) throws Exception {
        Long id = d.getNewInvokeId();
        InvokeImpl inv = new InvokeImpl(InvokeClass.Class1);
        inv.setInvokeId(id);
        inv.setProvider(f.provider());
        inv.setDialog(d);
        inv.setTimeout(timeoutMs);
        Method index = DialogImpl.class.getDeclaredMethod("getIndexFromInvokeId", Long.class);
        index.setAccessible(true);
        d.operationsSent[(Integer) index.invoke(null, id)] = inv;
        inv.setState(OperationState.Sent);
        return inv;
    }

    /**
     * The operation timer of an invoke (shards or shared pool) and the idle timeout of the same dialog (sweeper or idle
     * timer) run at once. Three cases: the invoke expires first, both expire at about the same time, the dialog is
     * released before the invoke would expire. Whatever the order, each dialog is reported once, no invoke is reported
     * twice, every dialog is released and nothing is left pending.
     */
    @Test
    public void invokeTimeoutAndIdleTimeoutOfTheSameDialogDoNotInterfere() throws Exception {
        final long idle = 600;
        final int n = 30;
        for (String[] c : COMBOS) {
            // 1. the invoke expires first: both are reported, once each
            TcapIdleTimerFixture f = fixture(idle, c[1], c[2], c[3]);
            DialogImpl d = f.newRegisteredDialog();
            long t0 = System.nanoTime();
            pendingInvoke(f, d, 200);
            assertTrue(await(invokeCount(f, 1), 1500), c[0] + ": invoke timeout not reported");
            assertTrue(msSince(t0) >= 200 - EARLY_SLACK_MS, c[0]);
            assertEquals(timeouts(f, d), 0, c[0] + ": dialog timed out before its idle timeout");
            assertTrue(await(count(f, d, 1), idle + 1500), c[0] + ": dialog timeout not reported");
            sleep(idle + 200);
            assertEquals(timeouts(f, d), 1, c[0] + ": second dialog timeout");
            assertEquals(f.invokeTimeoutCount.get(), 1, c[0] + ": second invoke timeout");
            assertEquals(f.provider().getCurrentDialogsCount(), 0L, c[0] + ": dialog not released");
            f.stop();

            // 2. both expire at about the same time, many dialogs at once
            f = fixture(idle, c[1], c[2], c[3]);
            List<DialogImpl> ds = new ArrayList<DialogImpl>();
            for (int i = 0; i < n; i++) {
                DialogImpl di = f.newRegisteredDialog();
                pendingInvoke(f, di, idle);
                ds.add(di);
            }
            final TcapIdleTimerFixture f2 = f;
            assertTrue(await(new java.util.concurrent.Callable<Boolean>() {
                public Boolean call() throws Exception {
                    return f2.timeoutCount.get() >= n;
                }
            }, idle + 3000), c[0] + ": not every dialog timed out");
            sleep(idle + 300);
            for (DialogImpl di : ds) {
                assertEquals(timeouts(f, di), 1, c[0] + ": dialog reported " + timeouts(f, di) + " times");
                assertEquals(di.getState(), TRPseudoState.Expunged, c[0]);
            }
            assertTrue(f.invokeTimeoutCount.get() <= n, c[0] + ": invoke timeouts " + f.invokeTimeoutCount.get());
            assertEquals(f.provider().getCurrentDialogsCount(), 0L, c[0] + ": dialogs not released");
            if (c[1] != null) {
                assertEquals(f.provider().getTimerQueueSize(), 0, c[0] + ": timers left in the shards");
            }
            f.stop();

            // 3. the dialog is released before the invoke would expire: releasing cancels the operation timer
            f = fixture(idle, c[1], c[2], c[3]);
            d = f.newRegisteredDialog();
            pendingInvoke(f, d, idle * 3);
            assertTrue(await(count(f, d, 1), idle + 1500), c[0]);
            sleep(idle * 3);
            assertEquals(f.invokeTimeoutCount.get(), 0, c[0] + ": invoke reported after its dialog was released");
            assertEquals(timeouts(f, d), 1, c[0]);
            f.stop();
        }
    }

    @Test
    public void statisticsCountersAreTheSameInEveryMode() throws Exception {
        final long idle = 400;
        for (String[] c : COMBOS) {
            TcapIdleTimerFixture f = fixture(idle, c[1], c[2], c[3]);
            f.stack().setStatisticsEnabled(true);
            final int n = 5;
            List<DialogImpl> ds = new ArrayList<DialogImpl>();
            for (int i = 0; i < n; i++) {
                ds.add(f.newRegisteredDialog());
            }
            assertTrue(await(new java.util.concurrent.Callable<Boolean>() {
                public Boolean call() throws Exception {
                    return f.timeoutCount.get() >= n;
                }
            }, idle + 2000), c[0]);
            sleep(200);
            assertEquals(f.stack().getCounterProviderImpl().getDialogTimeoutCount(), (long) n, c[0]);
            assertEquals(f.stack().getCounterProviderImpl().getDialogReleaseCount(), (long) n, c[0]);
            f.stop();
        }
    }

    @Test
    public void listenerThatThrowsDoesNotStopOtherDialogsOrLaterScans() throws Exception {
        final long idle = 400;
        for (String[] c : COMBOS) {
            TcapIdleTimerFixture f = fixture(idle, c[1], c[2], c[3]);
            final Long[] victim = new Long[1];
            f.timeoutAction = new TcapIdleTimerFixture.TimeoutAction() {
                public void onTimeout(Dialog d) {
                    if (d.getLocalDialogId().equals(victim[0])) {
                        throw new IllegalStateException("listener failure (expected by the test)");
                    }
                }
            };
            DialogImpl a = f.newRegisteredDialog();
            victim[0] = a.getLocalDialogId();
            DialogImpl b = f.newRegisteredDialog();
            assertTrue(await(count(f, a, 1), idle + 1500), c[0]);
            assertTrue(await(count(f, b, 1), idle + 1500), c[0] + ": the other dialog was not reported");
            DialogImpl later = f.newRegisteredDialog();
            assertTrue(await(count(f, later, 1), idle + 1500), c[0] + ": a later dialog was not reported");
            f.stop();
        }
    }

    @Test
    public void listenerThatReleasesOrEndsTheDialogGetsNoSecondTimeout() throws Exception {
        final long idle = 400;
        for (String[] c : COMBOS) {
            boolean sweeper = c[2] != null;
            for (final String how : new String[] { "release", "end" }) {
                TcapIdleTimerFixture f = fixture(idle, c[1], c[2], c[3]);
                final TCAPProviderImpl p = f.provider();
                f.timeoutAction = new TcapIdleTimerFixture.TimeoutAction() {
                    public void onTimeout(Dialog d) {
                        if (how.equals("release")) {
                            d.release();
                        } else {
                            try {
                                ((DialogImpl) d).setState(TRPseudoState.InitialReceived);
                                TCEndRequest end = p.getDialogPrimitiveFactory().createEnd(d);
                                end.setTermination(TerminationType.PreArranged);
                                d.send(end);
                            } catch (TCAPSendException e) {
                                // the stub SCCP provider cannot send; the dialog is released anyway
                            }
                        }
                    }
                };
                DialogImpl d = f.newRegisteredDialog();
                assertTrue(await(count(f, d, 1), idle + 1500), c[0] + "/" + how);
                sleep(100);
                assertEquals(p.getCurrentDialogsCount(), 0L, c[0] + "/" + how);
                if (sweeper) {
                    sleep(idle + 400);
                    assertEquals(timeouts(f, d), 1, c[0] + "/" + how + ": second timeout");
                    // the sweeper is alive: a new dialog is still reported
                    f.timeoutAction = null;
                    DialogImpl d2 = f.newRegisteredDialog();
                    assertTrue(await(count(f, d2, 1), idle + 1500), c[0] + "/" + how + ": sweeper stopped");
                }
                f.stop();
            }
        }
    }

    @Test
    public void stoppedButUnreleasedDialogIsNeverReported() throws Exception {
        final long idle = 400;
        for (String[] c : COMBOS) {
            TcapIdleTimerFixture f = fixture(idle, c[1], c[2], c[3]);
            DialogImpl d = f.newRegisteredDialog();
            TcapIdleTimerFixture.stopIdleTimer(d);
            sleep(idle + 600);
            assertEquals(timeouts(f, d), 0, c[0]);
            assertEquals(f.provider().getCurrentDialogsCount(), 1L, c[0]);
            // a message re-arms it, as before
            TcapIdleTimerFixture.restartIdleTimer(d);
            assertTrue(await(count(f, d, 1), idle + 1500), c[0] + ": a restart must re-arm the timer");
            f.stop();
        }
    }

    // ---------------------------------------------------------------- 5. registration paths

    /**
     * Dialogs the {@code DialogReplicator} builds outside the provider are put in the dialog map by the receive paths;
     * this drives the SccpNoticeMessage one (the Continue/End/Abort ones have the same replicate-then-put code).
     */
    @Test
    public void replicatedDialogIsRegisteredAndTimesOut() throws Exception {
        final long idle = 400;
        TcapIdleTimerFixture f = fixture(idle, null, "true", "100");
        final TCAPProviderImpl p = f.provider();
        final DialogImpl[] created = new DialogImpl[1];
        p.setDialogReplicator(new TCAPProviderImpl.DialogReplicator() {
            public DialogImpl replicate(long transactionId, org.mobicents.protocols.ss7.sccp.parameter.SccpAddress local,
                    org.mobicents.protocols.ss7.sccp.parameter.SccpAddress remote) {
                DialogImpl d = new DialogImpl(local, remote, transactionId, true, p._EXECUTOR, p, 0, false);
                d.setState(TRPseudoState.Active);
                created[0] = d;
                return d;
            }

            public void refreshDialog(DialogImpl dialog) {
            }

            public void refreshCache(DialogImpl dialog) {
            }
        });

        final ReturnCause rc = (ReturnCause) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] { ReturnCause.class }, new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        return method.getReturnType() == int.class ? Integer.valueOf(0) : null;
                    }
                });
        final byte[] data = new byte[] { 0x65, 0x06, 0x48, 0x04, 0, 0, 0x03, (byte) 0xE9 }; // otid = 1001
        SccpNoticeMessage notice = (SccpNoticeMessage) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] { SccpNoticeMessage.class }, new InvocationHandler() {
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String n = method.getName();
                        if (n.equals("getData")) {
                            return data;
                        }
                        if (n.equals("getReturnCause")) {
                            return rc;
                        }
                        return null;
                    }
                });
        ((SccpListener) p).onNotice(notice);

        assertNotNull(created[0], "the replicator was not asked");
        assertEquals(p.getCurrentDialogsCount(), 1L, "the replicated dialog is not in the dialog map");
        assertTrue(await(count(f, created[0], 1), idle + 1500), "the replicated dialog never timed out");
    }
}
