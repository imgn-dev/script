package be.imgn.script.internal.save;

import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.LongUnaryOperator;

/// Measures what the current thread allocates, with `com.sun.management.ThreadMXBean.getThreadAllocatedBytes`,
/// found reflectively since the tests' module reads neither `java.management` nor `jdk.management` (as
/// `AllocationProbe` does), and called through a method handle, which boxes nothing.
public final class AllocationMeter {

    private static final LongUnaryOperator COUNTER = counter();

    private AllocationMeter() {}

    private static LongUnaryOperator counter() {
        try {
            var bean = Class.forName("java.lang.management.ManagementFactory")
                    .getMethod("getThreadMXBean")
                    .invoke(null);
            var handle = MethodHandles.publicLookup()
                    .findVirtual(
                            Class.forName("com.sun.management.ThreadMXBean"),
                            "getThreadAllocatedBytes",
                            MethodType.methodType(long.class, long.class));
            return MethodHandleProxies.asInterfaceInstance(LongUnaryOperator.class, handle.bindTo(bean));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("cannot measure allocation", exception);
        }
    }

    /// Returns the bytes the current thread allocated so far.
    public static long allocatedBytes() {
        return COUNTER.applyAsLong(Thread.currentThread().threadId());
    }
}
