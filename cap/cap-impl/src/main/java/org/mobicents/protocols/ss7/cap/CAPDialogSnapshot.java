package org.mobicents.protocols.ss7.cap;

import java.io.Serializable;

import org.mobicents.protocols.ss7.cap.api.dialog.CAPDialogState;

/**
 * Plain serialisable image of the CAP layer of a dialogue, the CAP counterpart of the TCAP {@code DialogSnapshot}
 * (which carries the TCAP layer: ids, addresses, invoke ids). It is keyed by the TCAP local dialogue id.
 * <p>
 * Contents: the application context (as its OID, decoded with
 * {@code CAPApplicationContext.getInstance(long[])}), the {@link CAPDialogState}, the delayed-area state and the
 * service the dialogue belongs to. Only the circuit-switched-call service is restorable today.
 * <p>
 * Not captured: the user object attached to the dialogue, the GPRS reference number, and anything held by the
 * application's own listeners; the application must rebuild those itself (it is told through
 * {@code DialogRestoreListener.onDialogRestored} / its own restorer).
 */
public final class CAPDialogSnapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Service name of the circuit switched call service (CAPDialogCircuitSwitchedCall). */
    public static final String SERVICE_CIRCUIT_SWITCHED_CALL = "CIRCUIT_SWITCHED_CALL";

    private final long localDialogId;
    private final long[] applicationContextOid;
    private final CAPDialogState state;
    private final String delayedAreaState;
    private final String service;

    public CAPDialogSnapshot(long localDialogId, long[] applicationContextOid, CAPDialogState state,
            String delayedAreaState, String service) {
        this.localDialogId = localDialogId;
        this.applicationContextOid = applicationContextOid == null ? null : applicationContextOid.clone();
        this.state = state;
        this.delayedAreaState = delayedAreaState;
        this.service = service;
    }

    public long getLocalDialogId() {
        return localDialogId;
    }

    public long[] getApplicationContextOid() {
        return applicationContextOid == null ? null : applicationContextOid.clone();
    }

    public CAPDialogState getState() {
        return state;
    }

    /** Name of the {@code CAPDialogImpl.DelayedAreaState} constant, or null. */
    public String getDelayedAreaState() {
        return delayedAreaState;
    }

    public String getService() {
        return service;
    }

    @Override
    public String toString() {
        return "CAPDialogSnapshot[dialogId=" + localDialogId + ", state=" + state + ", service=" + service + "]";
    }
}
