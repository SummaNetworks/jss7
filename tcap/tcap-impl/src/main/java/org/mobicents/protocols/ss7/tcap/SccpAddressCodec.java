package org.mobicents.protocols.ss7.tcap;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import org.mobicents.protocols.ss7.indicator.GlobalTitleIndicator;
import org.mobicents.protocols.ss7.indicator.NatureOfAddress;
import org.mobicents.protocols.ss7.indicator.NumberingPlan;
import org.mobicents.protocols.ss7.indicator.RoutingIndicator;
import org.mobicents.protocols.ss7.sccp.parameter.GlobalTitle;
import org.mobicents.protocols.ss7.sccp.parameter.GlobalTitle0001;
import org.mobicents.protocols.ss7.sccp.parameter.GlobalTitle0010;
import org.mobicents.protocols.ss7.sccp.parameter.GlobalTitle0011;
import org.mobicents.protocols.ss7.sccp.parameter.GlobalTitle0100;
import org.mobicents.protocols.ss7.sccp.parameter.ParameterFactory;
import org.mobicents.protocols.ss7.sccp.parameter.SccpAddress;

/**
 * Flat, version-independent binary encoding of an {@link SccpAddress} used by {@link DialogSnapshot}.
 * <p>
 * The SCCP stack's own codec (SccpAddressImpl.encode) lives in sccp-impl, which tcap-impl does not depend on at
 * compile time, so this class builds the address from the sccp-api getters and rebuilds it with the
 * {@link ParameterFactory}. Not carried: {@code translated} and {@code incomingOpc} (routing-time flags that
 * are not part of the dialogue identity).
 * <p>
 * Layout: routingIndicator(1) pc(4) ssn(1) gti(1) [gt fields] where gt fields are, by GTI:
 * 1: noa(1) digits; 2: tt(1) digits; 3: tt(1) np(1) es(1) digits; 4: tt(1) np(1) es(1) noa(1) digits.
 * Digits are a UTF-8 string written with {@link DataOutputStream#writeUTF(String)}.
 */
final class SccpAddressCodec {

    private static final int VERSION = 1;

    private SccpAddressCodec() {
    }

    static byte[] encode(SccpAddress address) {
        if (address == null) {
            return null;
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(baos);
            out.writeByte(VERSION);
            RoutingIndicator ri = address.getAddressIndicator().getRoutingIndicator();
            out.writeByte(ri.getValue());
            out.writeInt(address.getSignalingPointCode());
            out.writeByte(address.getSubsystemNumber());

            GlobalTitle gt = address.getGlobalTitle();
            GlobalTitleIndicator gti = gt == null ? GlobalTitleIndicator.NO_GLOBAL_TITLE_INCLUDED
                    : gt.getGlobalTitleIndicator();
            out.writeByte(gti.getValue());
            switch (gti) {
                case GLOBAL_TITLE_INCLUDES_NATURE_OF_ADDRESS_INDICATOR_ONLY:
                    out.writeByte(((GlobalTitle0001) gt).getNatureOfAddress().getValue());
                    break;
                case GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_ONLY:
                    out.writeByte(((GlobalTitle0010) gt).getTranslationType());
                    break;
                case GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_NUMBERING_PLAN_AND_ENCODING_SCHEME: {
                    GlobalTitle0011 g = (GlobalTitle0011) gt;
                    out.writeByte(g.getTranslationType());
                    out.writeByte(g.getNumberingPlan().getValue());
                    out.writeByte(g.getEncodingScheme().getSchemeCode());
                    break;
                }
                case GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_NUMBERING_PLAN_ENCODING_SCHEME_AND_NATURE_OF_ADDRESS: {
                    GlobalTitle0100 g = (GlobalTitle0100) gt;
                    out.writeByte(g.getTranslationType());
                    out.writeByte(g.getNumberingPlan().getValue());
                    out.writeByte(g.getEncodingScheme().getSchemeCode());
                    out.writeByte(g.getNatureOfAddress().getValue());
                    break;
                }
                default:
                    break;
            }
            if (gti != GlobalTitleIndicator.NO_GLOBAL_TITLE_INCLUDED) {
                out.writeUTF(gt.getDigits());
            }
            out.flush();
            return baos.toByteArray();
        } catch (IOException e) {
            // ByteArrayOutputStream never throws
            throw new IllegalStateException(e);
        }
    }

    static SccpAddress decode(byte[] data, ParameterFactory factory) {
        if (data == null) {
            return null;
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
            int version = in.readUnsignedByte();
            if (version != VERSION) {
                throw new IllegalArgumentException("Unsupported SccpAddress snapshot version " + version);
            }
            RoutingIndicator ri = RoutingIndicator.valueOf(in.readUnsignedByte());
            int pc = in.readInt();
            int ssn = in.readUnsignedByte();
            GlobalTitleIndicator gti = GlobalTitleIndicator.valueOf(in.readUnsignedByte());

            GlobalTitle gt = null;
            switch (gti) {
                case GLOBAL_TITLE_INCLUDES_NATURE_OF_ADDRESS_INDICATOR_ONLY: {
                    NatureOfAddress noa = NatureOfAddress.valueOf(in.readUnsignedByte());
                    gt = factory.createGlobalTitle(in.readUTF(), noa);
                    break;
                }
                case GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_ONLY: {
                    int tt = in.readUnsignedByte();
                    gt = factory.createGlobalTitle(in.readUTF(), tt);
                    break;
                }
                case GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_NUMBERING_PLAN_AND_ENCODING_SCHEME: {
                    int tt = in.readUnsignedByte();
                    NumberingPlan np = NumberingPlan.valueOf(in.readUnsignedByte());
                    byte es = in.readByte();
                    gt = factory.createGlobalTitle(in.readUTF(), tt, np, factory.createEncodingScheme(es));
                    break;
                }
                case GLOBAL_TITLE_INCLUDES_TRANSLATION_TYPE_NUMBERING_PLAN_ENCODING_SCHEME_AND_NATURE_OF_ADDRESS: {
                    int tt = in.readUnsignedByte();
                    NumberingPlan np = NumberingPlan.valueOf(in.readUnsignedByte());
                    byte es = in.readByte();
                    NatureOfAddress noa = NatureOfAddress.valueOf(in.readUnsignedByte());
                    gt = factory.createGlobalTitle(in.readUTF(), tt, np, factory.createEncodingScheme(es), noa);
                    break;
                }
                default:
                    break;
            }
            return factory.createSccpAddress(ri, gt, pc, ssn);
        } catch (IOException e) {
            throw new IllegalArgumentException("Corrupt SccpAddress snapshot", e);
        }
    }
}
