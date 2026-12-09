package be.imgn.script.internal.compiler;

import be.imgn.script.Source;
import be.imgn.script.internal.vm.GlobalScope;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/// Compiles one source on a thread with a given stack size, in a JVM of its own, and reports the outcome through its
/// exit code: [CompilerStackTest] starts it as a child process.
///
/// A stack overflow while the JDK initialises a class can leave that class unusable for the rest of the JVM (design
/// 8.4), so each attempt runs in a fresh JVM and a failed attempt cannot affect other tests.
///
/// Arguments: the stack size in KiB, then the path of the source file.
public final class StackDepthProbe {

    /// The source compiled without any diagnostic.
    static final int COMPILED = 0;

    /// The source compiled with exactly one diagnostic, the nesting error E0105.
    static final int NESTED_TOO_DEEPLY = 3;

    /// The compiler overflowed the thread's stack.
    static final int STACK_OVERFLOW = 1;

    /// The compiler reported other diagnostics, or failed otherwise.
    static final int OTHER_OUTCOME = 2;

    private static final int BYTES_PER_KIB = 1024;

    private StackDepthProbe() {}

    public static void main(String[] arguments) throws IOException, InterruptedException {
        var stackBytes = Long.parseLong(arguments[0]) * BYTES_PER_KIB;
        var text = Files.readString(Path.of(arguments[1]));
        var outcome = new int[] {OTHER_OUTCOME};
        var thread = new Thread(null, () -> outcome[0] = compile(text), "probe", stackBytes);
        thread.start();
        thread.join();
        System.exit(outcome[0]);
    }

    private static int compile(String text) {
        try {
            var diagnostics = Compiler.compile(Source.of("probe.script", text), "probe", GlobalScope.EMPTY)
                    .diagnostics();
            if (diagnostics.isEmpty()) {
                return COMPILED;
            }
            var onlyNestingError =
                    diagnostics.size() == 1 && diagnostics.getFirst().code().equals("E0105");
            return onlyNestingError ? NESTED_TOO_DEEPLY : OTHER_OUTCOME;
        } catch (StackOverflowError overflow) {
            return STACK_OVERFLOW;
        }
    }
}
