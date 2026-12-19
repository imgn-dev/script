package be.imgn.script.internal.compiler;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.vm.GlobalScope;
import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The nesting limit keeps compilation within a modest thread stack (design 8.4): the deepest program the limit
/// accepts compiles, and inputs far beyond it are rejected, on a thread with a 512 KiB stack.
///
/// Each attempt runs in a child JVM ([StackDepthProbe]): a stack overflow during the first use of some JDK classes
/// leaves them unusable for the rest of the JVM, which would break the tests that run after it.
class CompilerStackTest {

    private static final int STACK_KIB = 512;

    /// More than any accepted nesting; the search for the deepest accepted program starts below it.
    private static final int SEARCH_LIMIT = 512;

    private static final int FAR_BEYOND_THE_LIMIT = 10_000;

    @TempDir
    private Path directory;

    private int fileCount;

    @Test
    void theDeepestAcceptedProgramsCompileOnASmallStack() throws IOException, InterruptedException, URISyntaxException {
        for (var generator : programs()) {
            var deepest = generator.apply(deepestAcceptedDepth(generator));

            assertThat(runProbe(deepest)).as(deepest).isEqualTo(StackDepthProbe.COMPILED);
        }
    }

    @Test
    void inputsFarBeyondTheLimitAreRejectedOnASmallStack()
            throws IOException, InterruptedException, URISyntaxException {
        for (var generator : programs()) {
            var source = generator.apply(FAR_BEYOND_THE_LIMIT);

            assertThat(runProbe(source)).as(source.substring(0, 40)).isEqualTo(StackDepthProbe.NESTED_TOO_DEEPLY);
        }
    }

    /// Programs nesting each kind of construct `depth` times (value blocks holding loops, which the spilling moves
    /// out of the operand, included), and one that mixes them all, at the top level and in a function; and member
    /// accesses on vector constructors, struct constructions, calls and vector methods.
    private static List<IntFunction<String>> programs() {
        return List.of(
                depth -> "print(" + "(".repeat(depth) + "1" + ")".repeat(depth) + ");",
                depth -> "print(" + "-".repeat(depth) + "1);",
                depth -> "print(1" + " + 1".repeat(depth) + ");",
                depth -> "{".repeat(depth) + "print(1);" + "}".repeat(depth),
                depth -> "if true { ".repeat(depth) + "print(1);" + " }".repeat(depth),
                depth -> "while false { ".repeat(depth) + "print(1);" + " }".repeat(depth),
                depth -> "for i in 0..1 { ".repeat(depth) + "print(1);" + " }".repeat(depth),
                depth -> "print(" + "{ ".repeat(depth) + "1" + " }".repeat(depth) + ");",
                depth -> "print(1 + " + "{ while false { } ".repeat(depth) + "1" + " }".repeat(depth) + ");",
                depth -> "print(" + "if true { ".repeat(depth) + "1" + " } else { 0 }".repeat(depth) + ");",
                CompilerStackTest::mixed,
                depth -> "export const c = " + "(".repeat(depth) + "1" + " + 1)".repeat(depth) + ";",
                depth -> "print(" + "f32(".repeat(depth) + "1.5" + ")".repeat(depth) + ");",
                depth -> "export const c = " + "string(".repeat(depth) + "1" + ")".repeat(depth) + ";",
                depth -> "print(" + "\"${".repeat(depth) + "1" + "}\"".repeat(depth) + ");",
                depth -> "fn f() -> i32 { " + mixed(depth) + " return 0; }\nprint(f());",
                depth -> "print(" + "match 1 { _ => ".repeat(depth) + "1" + " }".repeat(depth) + ");",
                depth -> "match 1 { 0 => { } _ => { ".repeat(depth) + "print(1);" + " } }".repeat(depth),
                depth -> "export let v = " + "vec3(".repeat(depth) + "1.0" + ", 0.0, 0.0).x".repeat(depth) + ";",
                depth -> "struct S { a: f32, b: vec3 }\nexport let s = "
                        + "S { b: vec3(0.0, 0.0, 0.0), a: ".repeat(depth)
                        + "1.0"
                        + " }.a".repeat(depth)
                        + ";",
                depth -> "struct S { a: f32 }\nfn f(s: S) -> S { return s; }\nexport let s = "
                        + "f(S { a: ".repeat(depth)
                        + "1.0"
                        + " }).a".repeat(depth)
                        + ";",
                depth -> "export let v = " + "vec3(".repeat(depth) + "1.0" + ", 0.0, 0.0).normalized().x".repeat(depth)
                        + ";");
    }

    /// Statements nested `depth` times (blocks, `if`, `while` and `for` in turn) around a `print` whose argument nests
    /// `depth` expressions (parentheses, negations, value blocks, `if` values and additions in turn).
    private static String mixed(int depth) {
        var opening = new StringBuilder();
        var closing = new StringBuilder();
        for (var level = 0; level < depth; level++) {
            switch (level % 4) {
                case 0 -> opening.append("{ ");
                case 1 -> opening.append("if true { ");
                case 2 -> opening.append("while false { ");
                default -> opening.append("for i in 0..1 { ");
            }
            closing.append(" }");
        }
        var expression = "1";
        for (var level = 0; level < depth; level++) {
            expression = switch (level % 5) {
                case 0 -> "(" + expression + ")";
                case 1 -> "-" + expression;
                case 2 -> "{ " + expression + " }";
                case 3 -> "if true { " + expression + " } else { 0 }";
                default -> "1 + " + expression;
            };
        }
        return opening + "print(" + expression + ");" + closing;
    }

    /// Finds, on the test's own stack, the deepest nesting the limit accepts for `generator`.
    private static int deepestAcceptedDepth(IntFunction<String> generator) {
        var accepted = 0;
        var rejected = SEARCH_LIMIT;
        assertThat(compiles(generator.apply(rejected))).isFalse();
        while (rejected - accepted > 1) {
            var middle = (accepted + rejected) / 2;
            if (compiles(generator.apply(middle))) {
                accepted = middle;
            } else {
                rejected = middle;
            }
        }
        return accepted;
    }

    private static boolean compiles(String text) {
        return Compiler.compile(Source.of("deep.script", text), "deep", GlobalScope.EMPTY)
                .diagnostics()
                .isEmpty();
    }

    private int runProbe(String text) throws IOException, InterruptedException, URISyntaxException {
        var file = directory.resolve("probe" + fileCount++ + ".script");
        Files.writeString(file, text);
        var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var classPath = locationOf(StackDepthProbe.class) + File.pathSeparator + locationOf(Compiler.class);
        var process = new ProcessBuilder(
                        java,
                        "-cp",
                        classPath,
                        StackDepthProbe.class.getName(),
                        Integer.toString(STACK_KIB),
                        file.toString())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        return process.waitFor();
    }

    private static String locationOf(Class<?> type) throws URISyntaxException {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                .toString();
    }
}
