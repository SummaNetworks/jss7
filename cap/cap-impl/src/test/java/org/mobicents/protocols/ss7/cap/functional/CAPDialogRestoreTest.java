package org.mobicents.protocols.ss7.cap.functional;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.mobicents.protocols.ss7.cap.CAPDialogImpl;
import org.mobicents.protocols.ss7.cap.CAPDialogRestorer;
import org.mobicents.protocols.ss7.cap.CAPDialogSnapshot;
import org.mobicents.protocols.ss7.cap.CAPProviderImpl;
import org.mobicents.protocols.ss7.cap.api.CAPApplicationContext;
import org.mobicents.protocols.ss7.cap.api.dialog.CAPDialogState;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.impl.SccpHarness;
import org.mobicents.protocols.ss7.sccp.impl.parameter.SccpAddressImpl;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.tcap.DialogImpl;
import org.mobicents.protocols.ss7.tcap.DialogSnapshot;
import org.mobicents.protocols.ss7.tcap.TCAPProviderImpl;
import org.mobicents.protocols.ss7.tcap.TCAPProviderImpl.DialogReplicator;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

/**
 * A dialogue lost by one instance is adopted by TCAP from a snapshot and the CAP dialogue is rebuilt before the
 * message that triggered the adoption is processed.
 */
public class CAPDialogRestoreTest extends SccpHarness {

    private static final long WAIT = 700;

    private CAPStackImplWrapper stack1;
    private CAPStackImplWrapper stack2;
    private SccpAddress peer1Address;
    private SccpAddress peer2Address;

    @Override
    protected int getSSN() {
        return 146;
    }

    @BeforeMethod
    public void setUp() throws Exception {
        this.sccpStack1Name = "CAPDialogRestoreSccpStack1";
        this.sccpStack2Name = "CAPDialogRestoreSccpStack2";
        super.setUp();

        peer1Address = new SccpAddressImpl(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, null, 1, 146);
        peer2Address = new SccpAddressImpl(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, null, 2, 146);

        this.stack1 = new CAPStackImplWrapper(this.sccpProvider1, 146);
        this.stack2 = new CAPStackImplWrapper(this.sccpProvider2, 146);
        this.stack1.start();
        this.stack2.start();
    }

    @AfterMethod
    public void tearDown() {
        this.stack1.stop();
        this.stack2.stop();
        super.tearDown();
    }

    /** What an SCP would hold in its cache: the latest TCAP snapshot and CAP snapshot per dialogue. */
    private static class Cache implements DialogReplicator, CAPDialogRestorer {
        final ConcurrentMap<Long, DialogSnapshot> tcap = new ConcurrentHashMap<Long, DialogSnapshot>();
        final ConcurrentMap<Long, CAPDialogSnapshot> cap = new ConcurrentHashMap<Long, CAPDialogSnapshot>();
        final AtomicInteger replicateCalls = new AtomicInteger();
        final AtomicInteger capLookups = new AtomicInteger();
        volatile boolean lost;
        volatile boolean capSnapshotAvailable = true;
        TCAPProviderImpl provider;

        public DialogImpl replicate(long transactionId, SccpAddress localAddress, SccpAddress remoteAddress) {
            replicateCalls.incrementAndGet();
            DialogSnapshot s = lost ? tcap.get(transactionId) : null;
            if (s == null) {
                return null;
            }
            try {
                return provider.restoreDialog(s);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        public void refreshDialog(DialogImpl dialog) {
        }

        public void refreshCache(DialogImpl dialog) {
            tcap.put(dialog.getLocalDialogId(), dialog.snapshot());
        }

        public CAPDialogSnapshot getSnapshot(long localDialogId) {
            capLookups.incrementAndGet();
            return capSnapshotAvailable ? cap.get(localDialogId) : null;
        }
    }

    private static CAPDialogSnapshot roundTrip(CAPDialogSnapshot s) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ObjectOutputStream oos = new ObjectOutputStream(baos);
        oos.writeObject(s);
        oos.close();
        return (CAPDialogSnapshot) new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray())).readObject();
    }

    private static boolean received(EventTestHarness h, EventType type) {
        for (TestEvent te : h.observerdEvents) {
            if (te.getEventType() == type && !te.isSent()) {
                return true;
            }
        }
        return false;
    }

    private Cache installCache(CAPStackImplWrapper stack) {
        CAPProviderImpl cap = (CAPProviderImpl) stack.getCAPProvider();
        Cache cache = new Cache();
        cache.provider = (TCAPProviderImpl) cap.getTCAPProvider();
        cache.provider.setDialogReplicator(cache);
        cap.setDialogRestorer(cache);
        return cache;
    }

    @Test(groups = { "functional.flow" })
    public void capDialogIsRestoredBeforeContinueIsProcessed() throws Exception {
        Cache cache = installCache(stack2);

        Client client = new Client(stack1, null, peer1Address, peer2Address);
        Server server = new Server(stack2, null, peer2Address, peer1Address);

        client.sendInitialDp(CAPApplicationContext.CapV3_gsmSSF_scfGeneric);
        Thread.sleep(WAIT);
        assertTrue(received(server, EventType.InitialDpRequest));

        server.sendAccept(); // CAP InitialReceived -> Active, TCAP Continue (refreshCache runs here)
        Thread.sleep(WAIT);

        CAPDialogImpl srv = (CAPDialogImpl) server.serverCscDialog;
        long id = srv.getLocalDialogId();
        assertEquals(srv.getState(), CAPDialogState.Active);

        CAPDialogSnapshot capSnap = roundTrip(srv.snapshot());
        assertEquals(capSnap.getLocalDialogId(), id);
        assertEquals(capSnap.getState(), CAPDialogState.Active);
        assertEquals(capSnap.getService(), CAPDialogSnapshot.SERVICE_CIRCUIT_SWITCHED_CALL);
        assertEquals(CAPApplicationContext.getInstance(capSnap.getApplicationContextOid()),
                CAPApplicationContext.CapV3_gsmSSF_scfGeneric);
        cache.cap.put(id, capSnap);
        assertNotNull(cache.tcap.get(id));

        // the instance holding the dialogue is lost: nothing of it is left locally, nothing was sent to the peer
        srv.release();
        CAPProviderImpl capProvider2 = (CAPProviderImpl) stack2.getCAPProvider();
        assertNull(capProvider2.getCAPDialog(id));
        cache.lost = true;

        // the SSF keeps talking on the same dialogue
        client.clientCscDialog.addActivityTestRequest(500);
        client.clientCscDialog.send();
        Thread.sleep(WAIT);

        assertEquals(cache.replicateCalls.get(), 1);
        assertEquals(cache.capLookups.get(), 1);
        CAPDialogImpl restored = (CAPDialogImpl) capProvider2.getCAPDialog(id);
        assertNotNull(restored, "CAP dialogue must exist after the adoption");
        assertEquals(restored.getState(), CAPDialogState.Active);
        assertEquals(restored.getApplicationContext(), CAPApplicationContext.CapV3_gsmSSF_scfGeneric);
        // processContinue ran against the restored dialogue: the component reached the service listener
        assertTrue(received(server, EventType.ActivityTestRequest), "restored dialogue must process the Continue");
        assertTrue(!received(client, EventType.DialogUserAbort) && !received(client, EventType.DialogProviderAbort),
                "peer must not be aborted");
    }

    @Test(groups = { "functional.flow" })
    public void withoutCapSnapshotTheContinueIsAbortedAsBefore() throws Exception {
        Cache cache = installCache(stack2);

        Client client = new Client(stack1, null, peer1Address, peer2Address);
        Server server = new Server(stack2, null, peer2Address, peer1Address);

        client.sendInitialDp(CAPApplicationContext.CapV3_gsmSSF_scfGeneric);
        Thread.sleep(WAIT);
        server.sendAccept();
        Thread.sleep(WAIT);

        long id = server.serverCscDialog.getLocalDialogId();
        server.serverCscDialog.release();
        cache.lost = true;
        cache.capSnapshotAvailable = false; // TCAP state exists, CAP state does not

        client.clientCscDialog.addActivityTestRequest(500);
        client.clientCscDialog.send();
        Thread.sleep(WAIT);

        assertEquals(cache.capLookups.get(), 1);
        assertNull(((CAPProviderImpl) stack2.getCAPProvider()).getCAPDialog(id));
        assertTrue(!received(server, EventType.ActivityTestRequest));
        assertTrue(received(client, EventType.DialogUserAbort), "unchanged behaviour: abnormal_processing abort");
    }
}
