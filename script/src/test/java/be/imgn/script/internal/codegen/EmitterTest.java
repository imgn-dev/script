package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EmitterTest {

    @Test
    void theModuleClassIsAPublicFinalJava25ClassWithOnlyItsInitializer() {
        var model = compile("print(1);");

        assertThat(model.thisClass().asInternalName()).isEqualTo("script/test");
        assertThat(model.flags().has(AccessFlag.PUBLIC)).isTrue();
        assertThat(model.flags().has(AccessFlag.FINAL)).isTrue();
        assertThat(model.majorVersion()).isEqualTo(ClassFile.JAVA_25_VERSION);
        assertThat(model.fields()).isEmpty();
        assertThat(model.methods())
                .extracting(method -> method.methodName().stringValue())
                .containsExactly("$initialize");
    }

    @Test
    void theSourceFileAttributeNamesTheSource() {
        var model = compile("print(1);");

        var sourceFile = model.findAttribute(Attributes.sourceFile()).orElseThrow();
        assertThat(sourceFile.sourceFile().stringValue()).isEqualTo("test.script");
    }

    @Test
    void eachStatementHasALineNumber() {
        var model = compile("print(1);\n\nprint(2);\nprint(3);");

        assertThat(lineNumbers(model)).containsExactly(1, 3, 4);
    }

    @Test
    void aDivisionOnAContinuationLineIsAttributedToItsOperator() {
        var model = compile("print(1 +\n    10 /\n    0);");

        assertThat(lineNumbersBeforeCallsOf(model, "divide")).containsExactly(2);
    }

    @Test
    void nestedDivisionsOnTwoLinesEachGetTheirOperatorsLine() {
        var model = compile("print((100 /\n 5) %\n 0);");

        assertThat(lineNumbersBeforeCallsOf(model, "divide")).containsExactly(1);
        assertThat(lineNumbersBeforeCallsOf(model, "remainder")).containsExactly(2);
    }

    @Test
    void thePrintCallBelongsToTheLineOfPrintEvenAfterAnOperandOnALaterLine() {
        var model = compile("print(1 / 1 +\n    2 / 1);");

        assertThat(lineNumbersBeforeCallsOf(model, "print")).containsExactly(1);
        assertThat(lineNumbersBeforeCallsOf(model, "divide")).containsExactly(1, 2);
    }

    @Test
    void generatedClassesVerify() {
        var bytes = compiledBytes("print(1 < 2 && 2.0 >= 1.5 || \"a\" != \"b\");\nprint(-(7 % 3) + 4 / 2);");

        assertThat(ModuleClassEmitter.classFileApi().verify(bytes)).isEmpty();
    }

    private static ClassModel compile(String text) {
        return ClassFile.of().parse(compiledBytes(text));
    }

    private static byte[] compiledBytes(String text) {
        var result = Compiler.compile(Source.of("test.script", text), "test");
        assertThat(result.diagnostics()).isEmpty();
        return result.classes().getFirst().classBytes();
    }

    private static List<Integer> lineNumbers(ClassModel model) {
        var lines = new ArrayList<Integer>();
        for (var element : model.methods().getFirst().code().orElseThrow()) {
            if (element instanceof LineNumber lineNumber) {
                lines.add(lineNumber.line());
            }
        }
        return lines;
    }

    /// Returns, for each call of the runtime method `methodName`, the line in effect at the call.
    private static List<Integer> lineNumbersBeforeCallsOf(ClassModel model, String methodName) {
        var lines = new ArrayList<Integer>();
        var currentLine = 0;
        for (var element : model.methods().getFirst().code().orElseThrow()) {
            if (element instanceof LineNumber lineNumber) {
                currentLine = lineNumber.line();
            } else if (element instanceof InvokeInstruction invoke
                    && invoke.name().equalsString(methodName)) {
                lines.add(currentLine);
            }
        }
        return lines;
    }
}
