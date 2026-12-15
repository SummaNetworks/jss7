/*
 * TeleStax, Open Source Cloud Communications
 * Copyright 2012, Telestax Inc and individual contributors
 * by the @authors tag. See the copyright.txt in the distribution for a
 * full listing of individual contributors.
 *
 * This is free software; you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation; either version 2.1 of
 * the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this software; if not, write to the Free
 * Software Foundation, Inc., 51 Franklin St, Fifth Floor, Boston, MA
 * 02110-1301 USA, or see the FSF site: http://www.fsf.org.
 */

package org.mobicents.protocols.ss7.map;

import java.util.concurrent.TimeUnit;

import org.mobicents.protocols.ss7.map.api.MAPDialog;
import org.mobicents.protocols.ss7.map.api.MAPDialogListener;
import org.mobicents.protocols.ss7.map.api.dialog.MAPAbortProviderReason;
import org.mobicents.protocols.ss7.map.api.dialog.MAPAbortSource;
import org.mobicents.protocols.ss7.map.api.dialog.MAPNoticeProblemDiagnostic;
import org.mobicents.protocols.ss7.map.api.dialog.MAPRefuseReason;
import org.mobicents.protocols.ss7.map.api.dialog.MAPUserAbortChoice;
import org.mobicents.protocols.ss7.map.api.primitives.AddressString;
import org.mobicents.protocols.ss7.map.api.primitives.IMSI;
import org.mobicents.protocols.ss7.map.api.primitives.MAPExtensionContainer;
import org.mobicents.protocols.ss7.tcap.asn.ApplicationContextName;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Group;
import org.openjdk.jmh.annotations.GroupThreads;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Threads;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

/**
 * JMH benchmark of the MAP dialog listeners dispatch path. It calls the real
 * {@link MAPProviderImpl#deliverDialogRelease(MAPDialog)} from N threads, like the MTP3 workers do in production.
 *
 * Opt-in: see the {@code benchmark} profile of map-impl/pom.xml.
 * @author ajimenez, created on 14/12/26.
 */
@State(Scope.Benchmark)
@BenchmarkMode({ Mode.Throughput, Mode.AverageTime })
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 3)
@Fork(2)
public class MapDialogListenersBenchmark {

    /** Number of registered listeners. */
    @Param({ "3" })
    public int listeners;

    /** Busy-work per listener call (Blackhole tokens); 0 = empty listener. */
    @Param({ "0", "20" })
    public long workTokens;

    private MAPProviderImpl provider;
    private final MAPDialog dialog = null;
    private final MAPDialogListener extraListener = new NoOpListener(0);

    @Setup
    public void setup() {
        provider = new MAPProviderImpl("bench", null);
        for (int i = 0; i < listeners; i++) {
            provider.addMAPDialogListener(new NoOpListener(workTokens));
        }
    }

    private void dispatch() {
        provider.deliverDialogRelease(dialog);
    }

    @Benchmark
    @Threads(1)
    public void dispatch_1t() {
        dispatch();
    }

    @Benchmark
    @Threads(4)
    public void dispatch_4t() {
        dispatch();
    }

    @Benchmark
    @Threads(16)
    public void dispatch_16t() {
        dispatch();
    }

    @Benchmark
    @Threads(64)
    public void dispatch_64t() {
        dispatch();
    }

    @Benchmark
    @Threads(128)
    public void dispatch_128t() {
        dispatch();
    }

    /** 16 readers while one thread keeps registering/unregistering a listener. */
    @Benchmark
    @Group("mixed16")
    @GroupThreads(16)
    public void mixed16_dispatch() {
        dispatch();
    }

    @Benchmark
    @Group("mixed16")
    @GroupThreads(1)
    public void mixed16_register() {
        provider.addMAPDialogListener(extraListener);
        provider.removeMAPDialogListener(extraListener);
    }

    private static final class NoOpListener implements MAPDialogListener {
        private final long tokens;

        NoOpListener(long tokens) {
            this.tokens = tokens;
        }

        public void onDialogRelease(MAPDialog mapDialog) {
            if (tokens > 0) {
                Blackhole.consumeCPU(tokens);
            }
        }

        public void onDialogDelimiter(MAPDialog mapDialog) {
        }

        public void onDialogRequest(MAPDialog mapDialog, AddressString destReference, AddressString origReference,
                MAPExtensionContainer extensionContainer) {
        }

        public void onDialogRequestEricsson(MAPDialog mapDialog, AddressString destReference,
                AddressString origReference, IMSI eriImsi, AddressString eriVlrNo) {
        }

        public void onDialogAccept(MAPDialog mapDialog, MAPExtensionContainer extensionContainer) {
        }

        public void onDialogReject(MAPDialog mapDialog, MAPRefuseReason refuseReason,
                ApplicationContextName alternativeApplicationContext, MAPExtensionContainer extensionContainer) {
        }

        public void onDialogUserAbort(MAPDialog mapDialog, MAPUserAbortChoice userReason,
                MAPExtensionContainer extensionContainer) {
        }

        public void onDialogProviderAbort(MAPDialog mapDialog, MAPAbortProviderReason abortProviderReason,
                MAPAbortSource abortSource, MAPExtensionContainer extensionContainer) {
        }

        public void onDialogClose(MAPDialog mapDialog) {
        }

        public void onDialogNotice(MAPDialog mapDialog, MAPNoticeProblemDiagnostic noticeProblemDiagnostic) {
        }

        public void onDialogTimeout(MAPDialog mapDialog) {
        }
    }
}
