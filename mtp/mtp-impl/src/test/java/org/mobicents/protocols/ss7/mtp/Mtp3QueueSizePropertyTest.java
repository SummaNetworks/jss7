package org.mobicents.protocols.ss7.mtp;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.util.concurrent.ThreadPoolExecutor;

import org.testng.annotations.AfterMethod;
import org.testng.annotations.Test;

/**
 * Tests the configurable delivery queue capacity, and that an invalid value does not prevent startup.
 *
 * @author ajimenez, created on 14/12/26.
 */
public class Mtp3QueueSizePropertyTest {

    private TestMtp3UserPart userPart;

    @AfterMethod
    public void tearDown() throws Exception {
        if (userPart != null) {
            userPart.stop();
            userPart = null;
        }
        TestMtp3UserPart.clearProperties();
    }

    @Test
    public void unsetUsesDefault() {
        assertEquals(Mtp3UserPartBaseImpl.parseQueueSize(null), 1000);
    }

    @Test
    public void validValueIsUsed() {
        assertEquals(Mtp3UserPartBaseImpl.parseQueueSize("5000"), 5000);
        assertEquals(Mtp3UserPartBaseImpl.parseQueueSize(" 7 "), 7);
    }

    @Test
    public void zeroAndNegativeUseDefault() {
        assertEquals(Mtp3UserPartBaseImpl.parseQueueSize("0"), 1000);
        assertEquals(Mtp3UserPartBaseImpl.parseQueueSize("-5"), 1000);
    }

    @Test
    public void nonNumericUsesDefault() {
        assertEquals(Mtp3UserPartBaseImpl.parseQueueSize("abc"), 1000);
        assertEquals(Mtp3UserPartBaseImpl.parseQueueSize(""), 1000);
        assertEquals(Mtp3UserPartBaseImpl.parseQueueSize("99999999999"), 1000);
    }

    @Test
    public void invalidValueLogsWarningNamingTheValue() {
        LogCapture capture = LogCapture.attach(Mtp3UserPartBaseImpl.class);
        try {
            Mtp3UserPartBaseImpl.parseQueueSize("abc");
        } finally {
            capture.detach();
        }
        assertEquals(capture.count("WARN", "abc"), 1);
    }

    @Test
    public void startSucceedsWithZeroAndUsesDefaultCapacity() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(2, "0");
        ThreadPoolExecutor executor = (ThreadPoolExecutor) userPart.getMsgDeliveryExecutor();
        assertEquals(executor.getQueue().remainingCapacity(), 1000);
    }

    @Test
    public void startUsesConfiguredCapacity() throws Exception {
        userPart = TestMtp3UserPart.startCachedLq(2, "5000");
        ThreadPoolExecutor executor = (ThreadPoolExecutor) userPart.getMsgDeliveryExecutor();
        assertEquals(executor.getQueue().remainingCapacity(), 5000);
        assertTrue(userPart.isStarted);
    }
}
