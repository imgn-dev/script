package be.imgn.script.internal.compiler;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.Source;
import be.imgn.script.internal.codegen.ModuleClassEmitter;
import be.imgn.script.internal.runtime.VmRuntime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Hostile or merely huge scripts must get diagnostics, never a JVM error (DESIGN.md 3.5). These sources are generated
/// because as script files they would be megabytes; the smaller cases are also in the script suite.
class CompilerLimitsTest {

    @Test
    void deeplyNestedParenthesesGetADiagnostic() {
        var source = "print(" + "(".repeat(5_000) + "1" + ")".repeat(5_000) + ");";

        assertThat(codesOf(source)).containsExactly("E0105");
    }

    @Test
    void aLongChainOfPrefixOperatorsGetsADiagnostic() {
        assertThat(codesOf("print(" + "!".repeat(100_000) + "true);")).containsExactly("E0105");
    }

    @Test
    void aLongChainOfBinaryOperatorsGetsADiagnostic() {
        assertThat(codesOf("print(1" + " + 1".repeat(100_000) + ");")).containsExactly("E0105");
    }

    @Test
    void anOverlongStringLiteralGetsADiagnostic() {
        var source = "print(\"" + "x".repeat(70_000) + "\");";

        var result = Compiler.compile(Source.of("long.script", source), "long");

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("string literal is too long: 70000 bytes, the limit is 65535");
    }

    @Test
    void aStringLiteralCountsItsBytesInModifiedUtf8() {
        // The euro sign takes three bytes, so 22000 of them exceed the limit although the string has 22000 characters.
        assertThat(codesOf("print(\"" + "€".repeat(22_000) + "\");")).containsExactly("E0010");
        assertThat(codesOf("print(\"" + "x".repeat(65_535) + "\");")).isEmpty();
    }

    @Test
    void aStatementTooLargeForOneMethodGetsADiagnostic() {
        // A balanced tree stays within the depth limit while generating far more than 64 KiB of code.
        var term = "1";
        for (var level = 0; level < 14; level++) {
            term = "(" + term + " + " + term + ")";
        }

        var result = Compiler.compile(Source.of("huge.script", "print(" + term + ");"), "huge");

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: this statement generates too much code");
    }

    @Test
    void manyStatementsAreSplitAcrossInitializerMethodsAndRunInOrder() {
        var source = new StringBuilder();
        for (var index = 0; index < 20_000; index++) {
            source.append("print(").append(index).append(");\n");
        }
        var printed = new ArrayList<String>();

        var result = Compiler.compile(Source.of("many.script", source.toString()), "many");
        assertThat(result.diagnostics()).isEmpty();
        var bytes = result.classes().getFirst().classBytes();
        assertThat(ModuleClassEmitter.classFileApi().verify(bytes)).isEmpty();
        new VmRuntime(printed::add).install(result);

        assertThat(printed).hasSize(20_000);
        assertThat(printed.getFirst()).isEqualTo("0");
        assertThat(printed.getLast()).isEqualTo("19999");
    }

    private static List<String> codesOf(String source) {
        return Compiler.compile(Source.of("limits.script", source), "limits").diagnostics().stream()
                .map(Diagnostic::code)
                .toList();
    }
}
