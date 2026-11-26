package org.mobicents.protocols.ss7.tcap;

import java.io.Serializable;

import org.mobicents.protocols.ss7.tcap.api.tc.dialog.TRPseudoState;

/**
 * Plain, serialisable image of the state of a structured {@link DialogImpl} that is needed to continue the
 * dialogue on another stack instance. Contains only primitives, arrays and enums (no object graphs).
 * <p>
 * Encodings:
 * <ul>
 * <li>SCCP addresses: {@link SccpAddressCodec} byte layout (see that class).</li>
 * <li>{@code lastAcnOid}: the object identifier of the application context name (null if none).</li>
 * <li>{@code lastUI}: BER encoding (tag included) of the UserInformation, as written by
 * {@code UserInformationImpl.encode} (null if none).</li>
 * <li>{@code remoteTransactionId}: the 4 encoded octets as received on the wire (null if not yet known).</li>
 * </ul>
 * <p>
 * Not captured, on purpose: invokes pending in {@code operationsSent[]} and their timers (see
 * {@link DialogImpl#snapshot()}), components scheduled but not yet sent, and the idle timer (restarted on restore).
 */
public final class DialogSnapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    private final long localTransactionId;
    private final byte[] remoteTransactionId;
    private final byte[] localAddress;
    private final byte[] remoteAddress;
    private final long[] lastAcnOid;
    private final byte[] lastUI;
    private final TRPseudoState state;
    private final boolean structured;
    private final int networkId;
    private final int seqControl;
    private final boolean[] invokeIDTable;
    private final int freeCount;
    private final int lastInvokeIdIndex;
    private final long[] incomingInvokeList;
    private final long startDialogTime;

    public DialogSnapshot(long localTransactionId, byte[] remoteTransactionId, byte[] localAddress,
            byte[] remoteAddress, long[] lastAcnOid, byte[] lastUI, TRPseudoState state, boolean structured,
            int networkId, int seqControl, boolean[] invokeIDTable, int freeCount, int lastInvokeIdIndex,
            long[] incomingInvokeList, long startDialogTime) {
        this.localTransactionId = localTransactionId;
        this.remoteTransactionId = copy(remoteTransactionId);
        this.localAddress = copy(localAddress);
        this.remoteAddress = copy(remoteAddress);
        this.lastAcnOid = lastAcnOid == null ? null : lastAcnOid.clone();
        this.lastUI = copy(lastUI);
        this.state = state;
        this.structured = structured;
        this.networkId = networkId;
        this.seqControl = seqControl;
        this.invokeIDTable = invokeIDTable == null ? null : invokeIDTable.clone();
        this.freeCount = freeCount;
        this.lastInvokeIdIndex = lastInvokeIdIndex;
        this.incomingInvokeList = incomingInvokeList == null ? null : incomingInvokeList.clone();
        this.startDialogTime = startDialogTime;
    }

    private static byte[] copy(byte[] b) {
        return b == null ? null : b.clone();
    }

    public long getLocalTransactionId() {
        return localTransactionId;
    }

    public byte[] getRemoteTransactionId() {
        return copy(remoteTransactionId);
    }

    public byte[] getLocalAddress() {
        return copy(localAddress);
    }

    public byte[] getRemoteAddress() {
        return copy(remoteAddress);
    }

    public long[] getLastAcnOid() {
        return lastAcnOid == null ? null : lastAcnOid.clone();
    }

    public byte[] getLastUI() {
        return copy(lastUI);
    }

    public TRPseudoState getState() {
        return state;
    }

    public boolean isStructured() {
        return structured;
    }

    public int getNetworkId() {
        return networkId;
    }

    public int getSeqControl() {
        return seqControl;
    }

    public boolean[] getInvokeIDTable() {
        return invokeIDTable == null ? null : invokeIDTable.clone();
    }

    public int getFreeCount() {
        return freeCount;
    }

    public int getLastInvokeIdIndex() {
        return lastInvokeIdIndex;
    }

    public long[] getIncomingInvokeList() {
        return incomingInvokeList == null ? null : incomingInvokeList.clone();
    }

    public long getStartDialogTime() {
        return startDialogTime;
    }

    @Override
    public String toString() {
        return "DialogSnapshot[localTxId=" + localTransactionId + ", state=" + state + ", structured=" + structured
                + ", freeCount=" + freeCount + "]";
    }
}
