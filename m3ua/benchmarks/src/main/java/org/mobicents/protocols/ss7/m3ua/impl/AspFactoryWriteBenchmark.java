package org.mobicents.protocols.ss7.m3ua.impl;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.concurrent.TimeUnit;

import org.mobicents.protocols.api.Association;
import org.mobicents.protocols.ss7.m3ua.impl.message.MessageFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.impl.message.transfer.PayloadDataImpl;
import org.mobicents.protocols.ss7.m3ua.impl.parameter.ParameterFactoryImpl;
import org.mobicents.protocols.ss7.m3ua.impl.parameter.ProtocolDataImpl;
import org.mobicents.protocols.ss7.m3ua.message.MessageClass;
import org.mobicents.protocols.ss7.m3ua.message.MessageType;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

/**
 * Measures the real AspFactoryImpl.write() with a no-op Association (java.lang.reflect.Proxy whose send() does
 * nothing). Lives in the impl package because write() is protected. Thread count is chosen with -t.
 * State is per thread (own factory and own message): M3UA parameter objects keep mutable state while encoding
 * (ParameterImpl.length), so sharing one message across threads is a data race unrelated to the transmit buffer.
 *
 * @author ajimenez, created on 14/12/26.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class AspFactoryWriteBenchmark {

    @Param({ "100", "950" })
    public int userDataSize;

    private AspFactoryImpl factory;
    private PayloadDataImpl message;

    @Setup
    public void setup() {
        factory = new AspFactoryImpl("bench", 16, 1L, false);
        factory.association = (Association) Proxy.newProxyInstance(Association.class.getClassLoader(),
                new Class<?>[] { Association.class }, new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        Class<?> r = method.getReturnType();
                        if (r == boolean.class) {
                            return Boolean.FALSE;
                        }
                        if (r == int.class) {
                            return 0;
                        }
                        if (r == long.class) {
                            return 0L;
                        }
                        return null;
                    }
                });
        ParameterFactoryImpl pf = new ParameterFactoryImpl();
        MessageFactoryImpl mf = new MessageFactoryImpl();
        message = (PayloadDataImpl) mf.createMessage(MessageClass.TRANSFER_MESSAGES, MessageType.PAYLOAD);
        message.setData((ProtocolDataImpl) pf.createProtocolData(1408, 14150, 3, 1, 0, 3, new byte[userDataSize]));
    }

    @Benchmark
    public void write() {
        factory.write(message);
    }
}
