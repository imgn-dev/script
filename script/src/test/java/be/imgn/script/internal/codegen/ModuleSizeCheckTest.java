package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Diagnostic;
import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.lowering.Lowerer;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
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

    /// Each module variable adds an initialiser method and a linkage constant to the class: the estimate must still
    /// cover the real constant pool.
    @Test
    void theEstimateCoversTheConstantPoolOfManyModuleVariables() {
        var text = new StringBuilder();
        for (var index = 0; index < 2_000; index++) {
            text.append("var v").append(index).append(" = ").append(index * 7).append(";\n");
        }
        for (var index = 0; index < 2_000; index++) {
            text.append("v").append(index).append(" += 1;\n");
        }

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(ModuleSizeCheck.estimateConstantPoolEntries(lower(text.toString())))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    /// Each host function called adds a call site, its bootstrap method and its type to the class: the estimate must
    /// still cover the real constant pool, with a distinct method type per function.
    @Test
    void theEstimateCoversTheConstantPoolOfManyHostFunctions() {
        var globals = new GlobalState();
        var types = List.of(BuiltinType.I32, BuiltinType.F32, BuiltinType.BOOL, BuiltinType.STRING);
        var text = new StringBuilder();
        for (var index = 0; index < 256; index++) {
            var parameters = new ArrayList<Type>();
            var arguments = new ArrayList<String>();
            for (var bit = 0; bit < 4; bit++) {
                var type = types.get((index >> (2 * bit)) & 3);
                parameters.add(type);
                arguments.add(literalOf(type));
            }
            var signature = new FunctionSignature(parameters, BuiltinType.UNIT);
            var path = "host" + (index % 16) + ".f" + index;
            globals.defineFunction(path, signature, MethodHandles.empty(signature.methodType()));
            text.append(path).append('(').append(String.join(", ", arguments)).append(");\n");
        }

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", globals.scope());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var model = ClassFile.of().parse(result.classes().getFirst().classBytes());

        assertThat(ModuleSizeCheck.estimateConstantPoolEntries(lower(text.toString(), globals.scope())))
                .isGreaterThanOrEqualTo(model.constantPool().size());
    }

    @Test
    void tooManyModuleVariablesForOneClassGetADiagnostic() {
        var text = new StringBuilder();
        for (var index = 0; index < 10_000; index++) {
            text.append("var v").append(index).append(" = 0;\n");
        }

        var result = Compiler.compile(Source.of("test.script", text.toString()), "test", GlobalScope.EMPTY);

        assertThat(result.diagnostics())
                .extracting(Diagnostic::message)
                .containsExactly("module is too large to compile: it has too many distinct constants");
    }

    private static BoundModule lower(String text) {
        return lower(text, GlobalScope.EMPTY);
    }

    private static BoundModule lower(String text, GlobalScope globals) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var module = Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", globals, bag);
        assertThat(bag.hasErrors()).isFalse();
        return Lowerer.lower(module);
    }

    private static String literalOf(Type type) {
        return switch ((BuiltinType) type) {
            case I32 -> "1";
            case F32 -> "1.5";
            case BOOL -> "true";
            default -> "\"s\"";
        };
    }

    private static int initializerCodeLength(String text) {
        var result = Compiler.compile(Source.of("test.script", text), "test", GlobalScope.EMPTY);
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
