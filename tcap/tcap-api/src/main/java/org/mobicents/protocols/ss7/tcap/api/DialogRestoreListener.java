package org.mobicents.protocols.ss7.tcap.api;

import org.mobicents.protocols.ss7.tcap.api.tc.dialog.Dialog;

/**
 * Optional companion of {@link TCListener}. A listener that also implements this interface is told when the TCAP
 * provider has adopted a dialogue that was restored from a snapshot (see the provider's dialog replicator), i.e.
 * a dialogue that this instance did not create or receive the Begin for.
 * <p>
 * The callback is made on the message-delivery thread, after the dialogue has been registered in the provider and
 * <b>before</b> the message that triggered the adoption (Continue/End/Abort/Notice) is delivered to the
 * {@code TCListener.onTC...} methods. A listener that keeps its own per-dialogue state must rebuild it here, so
 * that it exists when the message arrives. It is not called for dialogues that lost the adoption race.
 */
public interface DialogRestoreListener {

    void onDialogRestored(Dialog dialog);
}
