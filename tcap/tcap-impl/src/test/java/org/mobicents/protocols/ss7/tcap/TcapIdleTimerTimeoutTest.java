package org.mobicents.protocols.ss7.tcap;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

import java.util.concurrent.TimeUnit;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Factory;
import org.testng.annotations.Test;

/**
 * Correctness of the dialog idle timer, independent of how it is implemented (cancel + reschedule, lazy re-arm, ...):
 * a dialog times out no earlier than the idle timeout after its last activity, and never while it has activity.
 * It runs in the four combinations of the timer options (default, {@code tcap.timer.shards=16},
 * {@code tcap.idle.sweeper=true}, both) with the dialogs created through the provider, and with a short sweeper tick.
 * Group "load": skipped by the default build, run with {@code mvn -pl tcap/tcap-impl test -Dgroups=load
 * -Dtest=TcapIdleTimerTimeoutTest}.
 *
 * @author ajimenez, created on 14/12/26.
 */
@Test(groups = "load")
public class TcapIdleTimerTimeoutTest {

    private static final long IDLE_MS = 1000;
    /** Tolerance for timer scheduling, in ms. */
    private static final long EARLY_SLACK_MS = 20;
    private static final long LATE_MAX_MS = 1500;

    private final String name;
    private final String shards;
    private final String sweeper;
    private final String tick;
    /** Max delay after the idle timeout in this configuration. */
    private final long lateMaxMs;

    private TcapIdleTimerFixture fixture;

    @Factory
    public static Object[] combinations() {
        return new Object[] {
                new TcapIdleTimerTimeoutTest("default", null, null, null),
                new TcapIdleTimerTimeoutTest("shards16", "16", null, null),
                new TcapIdleTimerTimeoutTest("sweeper", null, "true", null),
                new TcapIdleTimerTimeoutTest("sweeper+shards16", "16", "true", null),
                new TcapIdleTimerTimeoutTest("sweeper-tick200", null, "true", "200") };
    }

    TcapIdleTimerTimeoutTest(String name, String shards, String sweeper, String tick) {
        this.name = name;
        this.shards = shards;
        this.sweeper = sweeper;
        this.tick = tick;
        // sweeper: one tick late at most (default tick 1000, plus a margin); short tick: tight bound
        this.lateMaxMs = "200".equals(tick) ? 200 + 300 : LATE_MAX_MS;
    }

    @Override
    public String toString() {
        return "TcapIdleTimerTimeoutTest[" + name + "]";
    }

    @BeforeMethod
    public void setUp() throws Exception {
        fixture = new TcapIdleTimerFixture(198, IDLE_MS, shards, sweeper, tick);
    }

    @AfterMethod(alwaysRun = true)
    public void tearDown() {
        if (fixture != null) {
            fixture.stop();
        }
    }

    private Long awaitTimeout(long id, long maxMs) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxMs);
        while (System.nanoTime() < end) {
            Long t = fixture.timeouts.get(id);
            if (t != null) {
                return t;
            }
            Thread.sleep(5);
        }
        return fixture.timeouts.get(id);
    }

    private static long ms(long nanos) {
        return TimeUnit.NANOSECONDS.toMillis(nanos);
    }

    @Test
    public void quietDialogTimesOutAfterIdleTimeout() throws Exception {
        long t0 = System.nanoTime();
        DialogImpl d = fixture.newRegisteredDialog();
        long id = d.getLocalDialogId();

        Long fired = awaitTimeout(id, IDLE_MS + lateMaxMs);
        assertNotNull(fired, "a quiet dialog must time out");
        long elapsed = ms(fired - t0);
        assertTrue(elapsed >= IDLE_MS - EARLY_SLACK_MS, "timed out too early: " + elapsed + " ms");
        assertTrue(elapsed <= IDLE_MS + lateMaxMs, "timed out too late: " + elapsed + " ms");
        assertEquals(fixture.timeoutCount.get(), 1);
    }

    @Test
    public void busyDialogDoesNotTimeOut() throws Exception {
        DialogImpl d = fixture.newRegisteredDialog();

        // activity every IDLE/5 during 3 x IDLE
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(3 * IDLE_MS);
        while (System.nanoTime() < end) {
            TcapIdleTimerFixture.restartIdleTimer(d);
            Thread.sleep(IDLE_MS / 5);
            assertEquals(fixture.timeoutCount.get(), 0, "a dialog with activity must not time out");
        }
    }

    @Test
    public void timeoutIsMeasuredFromLastActivity() throws Exception {
        DialogImpl d = fixture.newRegisteredDialog();
        long id = d.getLocalDialogId();

        // activity during 1.5 x IDLE (longer than the first timer), then silence
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(IDLE_MS * 3 / 2);
        long lastActivity = System.nanoTime();
        while (System.nanoTime() < end) {
            TcapIdleTimerFixture.restartIdleTimer(d);
            lastActivity = System.nanoTime();
            Thread.sleep(IDLE_MS / 5);
        }
        assertEquals(fixture.timeoutCount.get(), 0, "must not time out while it has activity");

        Long fired = awaitTimeout(id, IDLE_MS + lateMaxMs);
        assertNotNull(fired, "must time out after the activity stops");
        long sinceLast = ms(fired - lastActivity);
        assertTrue(sinceLast >= IDLE_MS - EARLY_SLACK_MS, "timed out only " + sinceLast + " ms after the last activity");
        assertTrue(sinceLast <= IDLE_MS + lateMaxMs, "timed out too late: " + sinceLast + " ms after the last activity");
    }
}
