package be.imgn.script;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.ApiAccess;

/// The immutable configuration VMs are created from: in later versions, the Java classes scripts may use, host
/// functions, limits and compile caches. An engine is thread-safe and can be shared by many VMs.
///
/// ```java
/// var engine = Engine.create();
/// var vm = engine.newVm(System.out::println);
/// vm.load(Source.of("hello.script", "print(\"Hello\");"));
/// ```
///
/// @since 0.1.0
public final class Engine {

    static {
        ApiAccess.register(new ApiFactory());
    }

    private Engine() {}

    /// Creates an engine with the default configuration.
    ///
    /// @return a new engine
    /// @since 0.1.0
    public static Engine create() {
        return new Engine();
    }

    /// Creates a VM that runs scripts against this engine's configuration.
    ///
    /// @param printSink where the script function `print` writes
    /// @return a new, empty VM
    /// @throws NullPointerException if `printSink` is `null`
    /// @since 0.1.0
    public Vm newVm(PrintSink printSink) {
        requireNonNull(printSink, "printSink");
        return new Vm(printSink);
    }
}
