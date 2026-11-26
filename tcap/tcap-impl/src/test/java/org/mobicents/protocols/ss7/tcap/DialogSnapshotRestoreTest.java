package org.mobicents.protocols.ss7.tcap;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.mobicents.protocols.ss7.indicator.NatureOfAddress;
import org.mobicents.protocols.ss7.indicator.NumberingPlan;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.impl.SccpHarness;
import org.mobicents.protocols.ss7.sccp.parameter.EncodingScheme;
import org.mobicents.protocols.ss7.sccp.parameter.GlobalTitle;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;
import org.mobicents.protocols.ss7.tcap.TCAPProviderImpl.DialogReplicator;
import org.mobicents.protocols.ss7.tcap.api.DialogRestoreListener;
import org.mobicents.protocols.ss7.tcap.api.TCAPSendException;
import org.mobicents.protocols.ss7.tcap.api.TCListener;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.Dialog;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCBeginIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCContinueIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCEndIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCNoticeIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCPAbortIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCUniIndication;
import org.mobicents.protocols.ss7.tcap.api.tc.dialog.events.TCUserAbortIndication;
import org.mobicents.protocols.ss7.tcap.asn.Utils;
import org.mobicents.protocols.ss7.tcap.asn.comp.Invoke;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

/**
 * Snapshot / restore, replicator contract (refreshCache ordering, putIfAbsent adoption), fence and id allocation.
 */
public class DialogSnapshotRestoreTest extends SccpHarness {

    private static final long WAIT = 500;

    private TCAPStackImpl tcapStack1;
    private TCAPStackImpl tcapStack2;
    private SccpAddress peer1Address;
    private SccpAddress peer2Address;
    private Client client;
    private Server server;

    @BeforeClass
    public void setUpClass() {
        this.sccpStack1Name = "DialogSnapshotSccpStack1";
        this.sccpStack2Name = "DialogSnapshotSccpStack2";
    }

    @BeforeMethod
    public void setUp() throws Exception {
        super.setUp();

        peer1Address = super.parameterFactory.createSccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, null, 1, 8);
        peer2Address = super.parameterFactory.createSccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, null, 2, 8);

        this.tcapStack1 = new TCAPStackImpl("DialogSnapshotTest", this.sccpProvider1, 8);
        this.tcapStack2 = new TCAPStackImpl("DialogSnapshotTest", this.sccpProvider2, 8);
        this.tcapStack1.start();
        this.tcapStack2.start();
        this.tcapStack1.setDoNotSendProtocolVersion(false);
        this.tcapStack2.setDoNotSendProtocolVersion(false);
        this.tcapStack1.setInvokeTimeout(0);
        this.tcapStack2.setInvokeTimeout(0);

        this.client = new Client(this.tcapStack1, super.parameterFactory, peer1Address, peer2Address);
        this.server = new Server(this.tcapStack2, super.parameterFactory, peer2Address, peer1Address);
    }

    @AfterMethod
    public void tearDown() {
        this.tcapStack1.stop();
        this.tcapStack2.stop();
        super.tearDown();
    }

    private TCAPProviderImpl provider1() {
        return (TCAPProviderImpl) this.tcapStack1.getProvider();
    }

    private TCAPProviderImpl provider2() {
        return (TCAPProviderImpl) this.tcapStack2.getProvider();
    }

    // ------------------------------------------------------------------ codec

    @Test(groups = { "functional.flow" })
    public void sccpAddressCodecRoundTrip() throws Exception {
        List<SccpAddress> addresses = new ArrayList<SccpAddress>();
        addresses.add(peer1Address);

        GlobalTitle gt1 = parameterFactory.createGlobalTitle("5551234", NatureOfAddress.INTERNATIONAL);
        GlobalTitle gt2 = parameterFactory.createGlobalTitle("5551234", 7);
        EncodingScheme es = parameterFactory.createEncodingScheme((byte) 1);
        GlobalTitle gt3 = parameterFactory.createGlobalTitle("5551234", 3, NumberingPlan.ISDN_TELEPHONY, es);
        GlobalTitle gt4 = parameterFactory.createGlobalTitle("5551234", 3, NumberingPlan.ISDN_MOBILE, es,
                NatureOfAddress.NATIONAL);
        for (GlobalTitle gt : new GlobalTitle[] { gt1, gt2, gt3, gt4 }) {
            addresses.add(parameterFactory.createSccpAddress(RoutingIndicator.ROUTING_BASED_ON_GLOBAL_TITLE, gt, 0, 8));
            addresses.add(parameterFactory.createSccpAddress(RoutingIndicator.ROUTING_BASED_ON_DPC_AND_SSN, gt, 77, 146));
        }

        for (SccpAddress a : addresses) {
            SccpAddress back = SccpAddressCodec.decode(SccpAddressCodec.encode(a), parameterFactory);
            assertEquals(back, a, "round trip of " + a);
        }
        assertNull(SccpAddressCodec.encode(null));
        assertNull(SccpAddressCodec.decode(null, parameterFactory));
    }

    // ------------------------------------------- refreshCache sees post-send state

    private static class CapturingReplicator implements DialogReplicator {
        final List<DialogSnapshot> refreshCache = new CopyOnWriteArrayList<DialogSnapshot>();
        final AtomicInteger refreshDialog = new AtomicInteger();
        final AtomicInteger replicate = new AtomicInteger();
        volatile DialogSnapshot toRestore;
        volatile TCAPProviderImpl provider;

        public DialogImpl replicate(long transactionId, SccpAddress localAddress, SccpAddress remoteAddress) {
            replicate.incrementAndGet();
            DialogSnapshot s = toRestore;
            if (s == null || s.getLocalTransactionId() != transactionId) {
                return null;
            }
            try {
                return provider.restoreDialog(s);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        public void refreshDialog(DialogImpl dialog) {
            refreshDialog.incrementAndGet();
        }

        public void refreshCache(DialogImpl dialog) {
            refreshCache.add(dialog.snapshot());
        }
    }

    @Test(groups = { "functional.flow" })
    public void refreshCacheSnapshotReflectsStateAfterSend() throws Exception {
        CapturingReplicator rep1 = new CapturingReplicator();
        CapturingReplicator rep2 = new CapturingReplicator();
        provider1().setDialogReplicator(rep1);
        provider2().setDialogReplicator(rep2);

        client.startClientDialog();
        client.sendBegin(); // two invokes, ids consumed before the send
        client.waitFor(WAIT);

        // Begin: state InitialSent (not Idle), 2 invoke ids consumed, ACN already known
        assertEquals(rep1.refreshCache.size(), 1);
        DialogSnapshot begin = rep1.refreshCache.get(0);
        assertEquals(begin.getState(), TRPseudoState.InitialSent);
        assertEquals(begin.getFreeCount(), 254);
        assertNotNull(begin.getLastAcnOid());
        assertNull(begin.getRemoteTransactionId());
        assertEquals(begin.getLocalTransactionId(), (long) client.dialog.getLocalDialogId());

        server.sendContinue(); // InitialReceived -> Active
        client.waitFor(WAIT);

        // first Continue of the answering side: already Active, its invoke id consumed, remote tx id known
        assertEquals(rep2.refreshCache.size(), 1);
        DialogSnapshot cont = rep2.refreshCache.get(0);
        assertEquals(cont.getState(), TRPseudoState.Active);
        assertEquals(cont.getFreeCount(), 255);
        assertNotNull(cont.getRemoteTransactionId());
        assertEquals(Utils.decodeTransactionId(cont.getRemoteTransactionId()), (long) client.dialog.getLocalDialogId());
        assertNotNull(cont.getLastAcnOid());

        client.sendContinue(); // later Continue, state unchanged
        client.waitFor(WAIT);
        assertEquals(rep1.refreshCache.size(), 2);
        assertEquals(rep1.refreshCache.get(1).getState(), TRPseudoState.Active);

        // inbound messages for held dialogues use refreshDialog only, never replicate
        assertTrue(rep1.refreshDialog.get() >= 1);
        assertEquals(rep1.replicate.get(), 0);
        assertEquals(rep2.replicate.get(), 0);

        // snapshot is plain serialisable data
        DialogSnapshot back = serializeRoundTrip(cont);
        assertEquals(back.getState(), cont.getState());
        assertEquals(back.getLocalTransactionId(), cont.getLocalTransactionId());
        assertEquals(back.getFreeCount(), cont.getFreeCount());
    }

    private static DialogSnapshot serializeRoundTrip(DialogSnapshot s) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        ObjectOutputStream oos = new ObjectOutputStream(baos);
        oos.writeObject(s);
        oos.close();
        return (DialogSnapshot) new ObjectInputStream(new ByteArrayInputStream(baos.toByteArray())).readObject();
    }

    // ------------------------------------------------------------ restore flow

    private static class OrderListener implements TCListener, DialogRestoreListener {
        final List<String> events = Collections.synchronizedList(new ArrayList<String>());
        final List<Dialog> restored = Collections.synchronizedList(new ArrayList<Dialog>());

        public void onDialogRestored(Dialog d) {
            restored.add(d);
            events.add("restored");
        }

        public void onTCContinue(TCContinueIndication ind) {
            events.add("continue");
        }

        public void onTCEnd(TCEndIndication ind) {
            events.add("end");
        }

        public void onTCPAbort(TCPAbortIndication ind) {
            events.add("pabort");
        }

        public void onTCUserAbort(TCUserAbortIndication ind) {
            events.add("uabort");
        }

        public void onTCBegin(TCBeginIndication ind) {
        }

        public void onTCUni(TCUniIndication ind) {
        }

        public void onTCNotice(TCNoticeIndication ind) {
        }

        public void onDialogReleased(Dialog d) {
            events.add("released");
        }

        public void onInvokeTimeout(Invoke tcInvokeRequest) {
        }

        public void onDialogTimeout(Dialog d) {
        }
    }

    @Test(groups = { "functional.flow" })
    public void restoredDialogIsAdoptedAndContinues() throws Exception {
        CapturingReplicator rep2 = new CapturingReplicator();
        rep2.provider = provider2();
        provider2().setDialogReplicator(rep2);
        OrderListener order = new OrderListener();
        provider2().addTCListener(order);

        client.startClientDialog();
        client.sendBegin();
        client.waitFor(WAIT);
        server.sendContinue();
        client.waitFor(WAIT);
        assertEquals(rep2.refreshCache.size(), 1);
        DialogSnapshot snap = serializeRoundTrip(rep2.refreshCache.get(0));
        long id = snap.getLocalTransactionId();

        // The instance holding the dialogue is "lost": forget it without telling the peer.
        server.dialog.release();
        order.events.clear();
        rep2.toRestore = snap;

        // peer keeps talking: unknown locally -> replicate -> adopted -> onDialogRestored -> delivered
        client.sendContinue();
        client.waitFor(WAIT);

        assertEquals(rep2.replicate.get(), 1);
        assertEquals(order.restored.size(), 1);
        assertEquals(order.events, java.util.Arrays.asList("restored", "continue"),
                "restore callback must precede delivery of the message");

        DialogImpl adopted = (DialogImpl) order.restored.get(0);
        assertEquals((long) adopted.getLocalDialogId(), id);
        assertEquals(adopted.getState(), TRPseudoState.Active);
        assertEquals(adopted.getRemoteDialogId(), Long.valueOf(client.dialog.getLocalDialogId()));
        assertEquals(adopted.getLocalAddress(), peer2Address);
        assertEquals(adopted.getRemoteAddress(), peer1Address);
        assertNotNull(adopted.getApplicationContextName());
        assertEquals(adopted.getApplicationContextName().getOid(), snap.getLastAcnOid());

        // no TC-ABORT came back to the peer
        for (TestEvent te : client.getObserverdEvents()) {
            assertFalse(te.getEventType() == EventType.PAbort || te.getEventType() == EventType.UAbort, "peer was aborted");
        }

        // the next message hits the local map: no second replicate
        client.sendContinue();
        client.waitFor(WAIT);
        assertEquals(rep2.replicate.get(), 1);
        assertEquals(order.restored.size(), 1);

        // the invoke-id space was carried over: ids consumed before the loss stay taken
        assertEquals(adopted.snapshot().getFreeCount(), snap.getFreeCount());
        assertEquals(snap.getFreeCount(), 255);
    }

    @Test(groups = { "functional.flow" })
    public void lateResultForDroppedInvokeDoesNotKillRestoredDialog() throws Exception {
        CapturingReplicator rep2 = new CapturingReplicator();
        rep2.provider = provider2();
        provider2().setDialogReplicator(rep2);
        OrderListener order = new OrderListener();
        provider2().addTCListener(order);

        final List<Invoke> invokesFromServer = new ArrayList<Invoke>();
        Client c = new Client(this.tcapStack1, super.parameterFactory, peer1Address, peer2Address) {
            @Override
            public void onTCContinue(TCContinueIndication ind) {
                super.onTCContinue(ind);
                for (org.mobicents.protocols.ss7.tcap.asn.comp.Component comp : ind.getComponents()) {
                    if (comp instanceof Invoke) {
                        invokesFromServer.add((Invoke) comp);
                    }
                }
            }
        };
        this.tcapStack1.getProvider().addTCListener(c);
        this.client = c;
        c.startClientDialog();
        c.sendBegin();
        c.waitFor(WAIT);
        server.sendContinue(); // server leaves one Class1 invoke pending in operationsSent[]
        c.waitFor(WAIT);
        assertEquals(invokesFromServer.size(), 1);

        DialogSnapshot snap = rep2.refreshCache.get(0);
        server.dialog.release();
        order.events.clear();
        rep2.toRestore = snap;

        // peer answers the invoke the lost instance had pending: the restored dialogue has no such invoke
        org.mobicents.protocols.ss7.tcap.asn.comp.ReturnResultLast rrl = c.tcapProvider.getComponentPrimitiveFactory()
                .createTCResultLastRequest();
        rrl.setInvokeId(invokesFromServer.get(0).getInvokeId());
        c.dialog.sendComponent(rrl);
        c.sendContinue();
        c.waitFor(WAIT * 2);

        // it was adopted, delivered to the user and not aborted
        assertEquals(order.restored.size(), 1);
        assertEquals(((DialogImpl) order.restored.get(0)).getState(), TRPseudoState.Active);
        assertFalse(order.events.contains("pabort"));
        assertFalse(order.events.contains("uabort"));
        assertFalse(order.events.contains("released"));
        assertTrue(order.events.contains("continue"));
    }

    @Test(groups = { "functional.flow" })
    public void unknownDialogWithoutSnapshotIsStillAborted() throws Exception {
        CapturingReplicator rep2 = new CapturingReplicator();
        rep2.provider = provider2();
        provider2().setDialogReplicator(rep2); // toRestore stays null -> replicate returns null
        client.startClientDialog();
        client.sendBegin();
        client.waitFor(WAIT);
        server.sendContinue();
        client.waitFor(WAIT);
        server.dialog.release();

        client.sendContinue();
        client.waitFor(WAIT);
        assertEquals(rep2.replicate.get(), 1);
        boolean aborted = false;
        for (TestEvent te : client.getObserverdEvents()) {
            if (te.getEventType() == EventType.PAbort) {
                aborted = true;
            }
        }
        assertTrue(aborted, "unknown dialogue must still be answered with a TC-ABORT when nothing can be restored");
    }

    // ----------------------------------------------------- adoption race

    @Test(groups = { "functional.flow" })
    public void concurrentRestoreOfSameIdAdoptsExactlyOne() throws Exception {
        client.startClientDialog();
        client.sendBegin();
        client.waitFor(WAIT);
        server.sendContinue();
        client.waitFor(WAIT);
        final DialogSnapshot snap = serializeRoundTrip(server.dialog instanceof DialogImpl
                ? ((DialogImpl) server.dialog).snapshot() : null);
        server.dialog.release();

        final CyclicBarrier barrier = new CyclicBarrier(2);
        final List<DialogImpl> produced = Collections.synchronizedList(new ArrayList<DialogImpl>());
        provider2().setDialogReplicator(new DialogReplicator() {
            public DialogImpl replicate(long transactionId, SccpAddress l, SccpAddress r) {
                try {
                    DialogImpl d = provider2().restoreDialog(snap);
                    produced.add(d);
                    barrier.await(5, TimeUnit.SECONDS); // both threads hold a restored copy before publishing
                    return d;
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }

            public void refreshDialog(DialogImpl dialog) {
            }

            public void refreshCache(DialogImpl dialog) {
            }
        });
        OrderListener order = new OrderListener();
        provider2().addTCListener(order);

        ExecutorService ex = Executors.newFixedThreadPool(2);
        try {
            final long id = snap.getLocalTransactionId();
            Future<DialogImpl> f1 = ex.submit(new java.util.concurrent.Callable<DialogImpl>() {
                public DialogImpl call() {
                    return provider2().lookupOrAdopt(id, peer2Address, peer1Address);
                }
            });
            Future<DialogImpl> f2 = ex.submit(new java.util.concurrent.Callable<DialogImpl>() {
                public DialogImpl call() {
                    return provider2().lookupOrAdopt(id, peer2Address, peer1Address);
                }
            });
            DialogImpl d1 = f1.get(10, TimeUnit.SECONDS);
            DialogImpl d2 = f2.get(10, TimeUnit.SECONDS);

            assertEquals(produced.size(), 2, "both threads restored a copy");
            assertSame(d1, d2, "loser must use the winner");
            assertTrue(produced.contains(d1));
            assertEquals(order.restored.size(), 1, "only the winner is announced");
            assertFalse(order.events.contains("released"), "discarding the loser must not release anything");
            // the winner is the registered one and still alive
            assertSame(provider2().lookupOrAdopt(id, peer2Address, peer1Address), d1);
            assertEquals(d1.getState(), TRPseudoState.Active);
        } finally {
            ex.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ fence

    @Test(groups = { "functional.flow" })
    public void fencedInstanceDropsInboundWithoutAbort() throws Exception {
        client.startClientDialog();
        client.sendBegin();
        client.waitFor(WAIT);
        server.sendContinue();
        client.waitFor(WAIT);

        CapturingReplicator rep2 = new CapturingReplicator();
        provider2().setDialogReplicator(rep2);
        OrderListener order = new OrderListener();
        provider2().addTCListener(order);
        int clientEventsBefore = client.getObserverdEvents().size();

        provider2().setFenced(true);
        client.sendContinue(); // known dialogue: dropped
        client.waitFor(WAIT);
        assertTrue(order.events.isEmpty(), "fenced: nothing delivered, got " + order.events);
        assertEquals(rep2.refreshDialog.get(), 0);
        assertEquals(rep2.replicate.get(), 0);

        // a new Begin is dropped too, and an unknown-dialogue Continue gets no abort
        Client c2 = new Client(this.tcapStack1, super.parameterFactory, peer1Address, peer2Address);
        c2.startClientDialog();
        c2.sendBegin();
        c2.waitFor(WAIT);
        assertEquals(rep2.replicate.get(), 0);
        for (TestEvent te : client.getObserverdEvents()) {
            assertFalse(te.getEventType() == EventType.PAbort, "fenced instance must not abort");
        }
        for (TestEvent te : c2.getObserverdEvents()) {
            assertFalse(te.getEventType() == EventType.PAbort, "fenced instance must not abort");
        }
        assertEquals(client.getObserverdEvents().size(), clientEventsBefore + 1); // only its own sent Continue

        // unfence: normal service resumes
        provider2().setFenced(false);
        client.sendContinue();
        client.waitFor(WAIT);
        assertTrue(order.events.contains("continue"));
    }

    @Test(groups = { "functional.flow" })
    public void fencedSendFailsBeforeAnyStateChange() throws Exception {
        client.startClientDialog();
        DialogImpl d = (DialogImpl) client.dialog;
        assertEquals(d.getState(), TRPseudoState.Idle);

        provider1().setFenced(true);
        try {
            client.sendBegin();
            fail("send must fail while fenced");
        } catch (TCAPSendException expected) {
        }
        assertEquals(d.getState(), TRPseudoState.Idle, "state untouched by a refused send");

        provider1().setFenced(false);
        // the same dialogue can still send once unfenced
        client.sendBegin();
        assertEquals(d.getState(), TRPseudoState.InitialSent);
    }

    @Test(groups = { "functional.flow" })
    public void fencedIdleTimerDoesNotReleaseUntilUnfenced() throws Exception {
        this.tcapStack1.setDialogIdleTimeout(400);
        client.startClientDialog();
        DialogImpl d = (DialogImpl) client.dialog;
        OrderListener order = new OrderListener();
        provider1().addTCListener(order);

        provider1().setFenced(true);
        Thread.sleep(1500);
        assertTrue(d.getState() != TRPseudoState.Expunged, "fenced: idle timeout must not release the dialogue");
        assertFalse(order.events.contains("released"));

        provider1().setFenced(false);
        Thread.sleep(1500);
        assertEquals(d.getState(), TRPseudoState.Expunged, "after unfence the idle timer works again");
    }

    // ------------------------------------------------------------ id ranges

    @Test(groups = { "functional.flow" })
    public void idAllocationSkipsIdsStillOpenOnWrapAround() throws Exception {
        this.tcapStack1.setDialogIdRangeStart(1);
        this.tcapStack1.setDialogIdRangeEnd(10001);

        Dialog held = provider1().getNewDialog(peer1Address, peer2Address);
        long heldId = held.getLocalDialogId();

        // go around the whole range at least twice, closing everything but the held dialogue
        for (int i = 0; i < 25000; i++) {
            Dialog d = provider1().getNewDialog(peer1Address, peer2Address);
            assertTrue(d.getLocalDialogId() != heldId, "open id " + heldId + " reissued at iteration " + i);
            d.release();
        }
        // the held dialogue was never replaced in the map by a newer one
        assertEquals(((DialogImpl) held).getState(), TRPseudoState.Idle);
        try {
            provider1().getNewDialog(peer1Address, peer2Address, heldId);
            fail("held id must still be registered");
        } catch (Exception expected) {
        }
    }

    @Test(groups = { "functional.flow" })
    public void rangeOverrideWinsAndIsNeverPersisted() throws Exception {
        long cfgStart = this.tcapStack1.getDialogIdRangeStart();
        long cfgEnd = this.tcapStack1.getDialogIdRangeEnd();

        this.tcapStack1.setDialogIdRangeOverride(20000, 40000);
        assertEquals(this.tcapStack1.getDialogIdRangeStart(), 20000);
        assertEquals(this.tcapStack1.getDialogIdRangeEnd(), 40000);
        for (int i = 0; i < 50; i++) {
            Dialog d = provider1().getNewDialog(peer1Address, peer2Address);
            long id = d.getLocalDialogId();
            assertTrue(id >= 20000 && id < 40000, "id " + id + " outside override");
            d.release();
        }

        // another setter calls store(): the override must not leak into the file, and load() must not clear it
        this.tcapStack1.setDialogIdleTimeout(this.tcapStack1.getDialogIdleTimeout());
        this.tcapStack1.load();
        assertEquals(this.tcapStack1.getDialogIdRangeStart(), 20000);
        assertEquals(this.tcapStack1.getDialogIdRangeEnd(), 40000);

        this.tcapStack1.clearDialogIdRangeOverride();
        assertEquals(this.tcapStack1.getDialogIdRangeStart(), cfgStart);
        assertEquals(this.tcapStack1.getDialogIdRangeEnd(), cfgEnd);
        this.tcapStack1.load(); // reads what store() wrote
        assertEquals(this.tcapStack1.getDialogIdRangeStart(), cfgStart, "file holds configured values only");
        assertEquals(this.tcapStack1.getDialogIdRangeEnd(), cfgEnd);
    }

    @Test(groups = { "functional.flow" })
    public void rangeOverrideIsValidatedAsAPair() throws Exception {
        long[][] bad = { { 100, 100 }, { 200, 100 }, { 0, 20000 }, { 1, 5000 }, { 1, (long) Integer.MAX_VALUE + 1 } };
        for (long[] b : bad) {
            try {
                this.tcapStack1.setDialogIdRangeOverride(b[0], b[1]);
                fail("must reject " + b[0] + ".." + b[1]);
            } catch (IllegalArgumentException expected) {
            }
        }
        // a rejected pair leaves the previous state untouched
        assertEquals(this.tcapStack1.getDialogIdRangeStart(), 1);
    }

    @Test(groups = { "functional.flow" })
    public void exhaustedRangeFailsWithTCAPException() throws Exception {
        this.tcapStack1.setDialogIdRangeOverride(1, 10001);
        List<Dialog> open = new ArrayList<Dialog>();
        for (int i = 0; i < 10000; i++) {
            open.add(provider1().getNewDialog(peer1Address, peer2Address));
        }
        try {
            provider1().getNewDialog(peer1Address, peer2Address);
            fail("range is full");
        } catch (org.mobicents.protocols.ss7.tcap.api.TCAPException expected) {
        }
        // freeing a single id makes exactly that id available again
        long freed = open.get(7777).getLocalDialogId();
        open.get(7777).release();
        assertEquals((long) provider1().getNewDialog(peer1Address, peer2Address).getLocalDialogId(), freed);
    }

    // ------------------------------------------------------------ fence deadline

    @Test(groups = { "functional.flow" })
    public void fenceDeadlineFencesSendsAndInboundAndCanBeMovedOrCleared() throws Exception {
        // future deadline: not fenced
        provider1().setFenceDeadline(System.nanoTime() + TimeUnit.SECONDS.toNanos(60));
        assertFalse(provider1().isFenced());

        // deadline in the past: fenced, sends refused before any state change
        provider1().setFenceDeadline(System.nanoTime() - 1);
        assertTrue(provider1().isFenced());
        Client refused = new Client(this.tcapStack1, super.parameterFactory, peer1Address, peer2Address);
        refused.startClientDialog();
        try {
            refused.sendBegin();
            fail("send must fail after the deadline");
        } catch (TCAPSendException expected) {
        }
        assertEquals(((DialogImpl) refused.dialog).getState(), TRPseudoState.Idle);

        // lease renewed: deadline moved forward
        provider1().setFenceDeadline(System.nanoTime() + TimeUnit.SECONDS.toNanos(60));
        assertFalse(provider1().isFenced());
        client.startClientDialog();
        client.sendBegin();
        client.waitFor(WAIT);
        assertEquals(((DialogImpl) client.dialog).getState(), TRPseudoState.InitialSent);

        // inbound is dropped on the receiving side once its deadline has passed: no listener, no replicator
        CapturingReplicator rep2 = new CapturingReplicator();
        provider2().setDialogReplicator(rep2);
        OrderListener order = new OrderListener();
        provider2().addTCListener(order);
        server.sendContinue();
        client.waitFor(WAIT);
        provider2().setFenceDeadline(System.nanoTime() - 1);
        int refreshBefore = rep2.refreshDialog.get();
        int replicateBefore = rep2.replicate.get();
        client.sendContinue();
        client.waitFor(WAIT);
        assertTrue(order.events.isEmpty(), "deadline passed: nothing delivered, got " + order.events);
        assertEquals(rep2.refreshDialog.get(), refreshBefore);
        assertEquals(rep2.replicate.get(), replicateBefore);

        // clearing the deadline restores service; the plain flag still works independently
        provider2().clearFenceDeadline();
        assertFalse(provider2().isFenced());
        provider2().setFenced(true);
        assertTrue(provider2().isFenced());
        provider2().setFenceDeadline(System.nanoTime() + TimeUnit.SECONDS.toNanos(60));
        assertTrue(provider2().isFenced(), "flag wins over a future deadline");
        provider2().setFenced(false);
        assertFalse(provider2().isFenced());
    }
}
