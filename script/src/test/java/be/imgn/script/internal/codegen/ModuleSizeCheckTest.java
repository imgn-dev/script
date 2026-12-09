package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.lowering.Lowerer;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ModuleSizeCheckTest {

    /// The nodes with the largest code: the estimate must still cover the real code of each.
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{ let a = \"a\"; let b = \"b\"; print(a < b); }",
                "{ let a = \"a\"; let b = \"b\"; print(a >= b == (a != b)); }",
                "{ let x = 1.5; print(x.isNaN() && x.isFinite()); }",
                "{ let n = 1; print(\"${n}${n}${n}${n}${n}${n}${n}${n}${n}${n}${n}${n}\"); }",
                "{ let n = 1; print(\"${n}:${1.5}:${true}\"); }",
                "{ let x = 1.5; print(i32(x) / 3 % 2 + i32(f32(2) * x)); }",
                "{ var n = 1; n >>>= ~n ^ 7 | n & 3 << 2; print(n); }",
                "{ let s = \" abc \"; print(s.trim().substring(1, s.length - 1).contains(\"b\")); }",
                "{ let f = 1.5; print(-f % 2.0 != f && f >= 0.5 || !(f < 1.0)); }"
            })
    void theEstimateCoversTheRealCodeOfTheLargestNodes(String text) {
        var statement = lower(text).statements().getFirst();

        assertThat(ModuleSizeCheck.estimateBytes(statement)).isGreaterThanOrEqualTo(initializerCodeLength(text));
    }

    private static BoundModule lower(String text) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", bag);
        assertThat(bag.hasErrors()).isFalse();
        return Lowerer.lower(module);
    }

    private static int initializerCodeLength(String text) {
        var result = Compiler.compile(Source.of("test.script", text), "test");
        assertThat(result.hasErrors()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());
        var length = 0;
        for (var method : model.methods()) {
            if (method.methodName().stringValue().startsWith(ScriptStacks.INITIALIZER_METHOD_NAME)) {
                length += method.findAttribute(Attributes.code()).orElseThrow().codeLength();
            }
        }
        return length;
    }
}
