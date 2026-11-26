package org.mobicents.protocols.ss7.cap;

/**
 * Source of {@link CAPDialogSnapshot}s for {@link CAPProviderImpl}: asked when TCAP has adopted a dialogue for which
 * the CAP layer has no dialogue yet. Registered with {@link CAPProviderImpl#setDialogRestorer}.
 * <p>
 * Called on the message-delivery thread, before the message that triggered the adoption is processed. It may block
 * (it is only called for a dialogue restored by TCAP, i.e. already after a cache read), but must be bounded by a
 * timeout. Return null if no snapshot exists: the CAP provider then handles the message exactly as for an unknown
 * dialogue.
 */
public interface CAPDialogRestorer {

    CAPDialogSnapshot getSnapshot(long localDialogId);
}
