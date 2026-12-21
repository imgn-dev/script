package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.SandboxAudit;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.constantpool.IntegerEntry;
import java.lang.classfile.constantpool.LoadableConstantEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class EmitterTest {

    @Test
    void theModuleClassIsAPublicFinalJava25ClassWithOnlyItsInitializerAndLink() {
        var model = compile("print(1);");

        assertThat(model.thisClass().asInternalName()).isEqualTo("script/test");
        assertThat(model.flags().has(AccessFlag.PUBLIC)).isTrue();
        assertThat(model.flags().has(AccessFlag.FINAL)).isTrue();
        assertThat(model.majorVersion()).isEqualTo(ClassFile.JAVA_25_VERSION);
        assertThat(model.fields()).isEmpty();
        assertThat(model.methods())
                .extracting(method -> method.methodName().stringValue())
                .containsExactly("$initialize", "$link");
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

        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
    }

    @Test
    void localVariablesAreDescribedByNameAndTypeWithBoolAsZ() {
        var model = compile("{ let count = 1; var ratio = 0.5; let ready = true; let name = \"n\"; print(count); }");

        assertThat(localVariables(model))
                .containsExactlyInAnyOrder("count:I", "ratio:F", "ready:Z", "name:Ljava/lang/String;");
    }

    @Test
    void slotsAreReusedAfterABlockEnds() {
        var model = compile("{ let a = 1; print(a); }\n{ let b = 2; print(b); }");

        assertThat(localVariableSlots(model)).containsExactly(0, 0);
    }

    @Test
    void aVariableInALoopThatNeverEndsStillHasABoundScope() {
        var bytes = compiledBytes("while true { let x = 1; print(x); }");

        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
        assertThat(localVariables(ClassFile.of().parse(bytes))).containsExactly("x:I");
    }

    @Test
    void controlFlowAndValueBlocksVerify() {
        var bytes = compiledBytes("""
                {
                    var n = 0;
                    while n < 10 { n += 1; if n == 5 { print("five"); } else if n > 8 { print(n); } }
                    let v = { let t = n * 2; if t > 4 { t } else { 0 } };
                    print(1 + if v > 3 { v } else { { 7 } });
                }
                while true { }
                """);

        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
    }

    @Test
    void aForLoopVariableIsDescribedButNotTheHiddenEnd() {
        var model = compile("for i in 0..3 { print(i); }");

        assertThat(localVariables(model)).containsExactly("i:I");
    }

    @Test
    void anIfLetBindingIsDescribedButNotItsHiddenScrutinee() {
        var model = compile(
                "{ let maybe: string? = \"a\"; if let text = maybe { print(text); } else if let _ = maybe { } }");

        assertThat(localVariables(model)).containsExactly("text:Ljava/lang/String;", "maybe:Ljava/lang/String;");
    }

    /// An `if let` is a lowered match (milestone 4 design 7.7), whose bindings are declared for its whole tree,
    /// `otherwise` included: in an `else if` chain each arm's bindings keep their slots until the chain ends, and
    /// the statements after it reuse them. A `let` scrutinee is read directly, without a hidden local.
    @Test
    void ifLetChainsVerifyAndFreeTheirSlotsAfterTheChain() {
        var bytes = compiledBytes("""
                {
                    let maybe: string? = "a";
                    if let text = maybe { print(text); } else if let other = maybe { let n = 1; print(n); }
                    print(1 + if let text = maybe { text.length } else if let _ = maybe { 2 } else { 3 });
                    while true { if let text = maybe { break; } else { continue; } }
                }
                """);

        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
        assertThat(localVariableSlots(ClassFile.of().parse(bytes))).containsExactlyInAnyOrder(0, 1, 2, 3, 2, 1);
    }

    @Test
    void loopsWithJumpsVerify() {
        var bytes = compiledBytes("""
                for i in 0..=10 {
                    if i == 2 { continue; }
                    for j in 0..i { if j > 3 { break; } print(j); }
                    if i == 7 { break; }
                }
                for k in 0..3 { break; }
                for k in 0..=3 { continue; }
                { var n = 0; while true { n += 1; if n > 3 { break; } } }
                print(1 + { var m = 0; while true { m += 1; if m > 2 { break; } } m });
                while true { continue; }
                """);

        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
    }

    @Test
    void aConstantHasNoStorageAndEachUseIsItsValue() {
        var model = compile("const greeting = \"a\" + \"b\";\nconst big = 100000;\nprint(greeting);\nprint(big);");

        assertThat(model.fields()).isEmpty();
        var constants = new ArrayList<Object>();
        for (var method : model.methods()) {
            for (var element : method.code().orElseThrow()) {
                if (element instanceof ConstantInstruction constant) {
                    constants.add(constant.constantValue());
                }
            }
        }
        assertThat(constants).contains("ab", 100_000).doesNotContain("a", "b");
    }

    @Test
    void aFunctionIsAStaticMethodWithItsParametersNamed() {
        var model = compile(
                "export fn update(delta: f32, count: i32) -> bool { return count > 0; }\nfn helper(s: string) { }");

        var update = method(model, "update");
        assertThat(update.flags().flags()).containsExactlyInAnyOrder(AccessFlag.PUBLIC, AccessFlag.STATIC);
        assertThat(update.methodTypeSymbol().descriptorString()).isEqualTo("(FI)Z");
        var parameters = update.findAttribute(Attributes.methodParameters()).orElseThrow();
        assertThat(parameters.parameters())
                .extracting(parameter -> parameter.name().orElseThrow().stringValue())
                .containsExactly("delta", "count");
        assertThat(localVariablesOf(update)).containsExactly("delta:F", "count:I");
        var helper = method(model, "helper");
        assertThat(helper.flags().flags()).containsExactlyInAnyOrder(AccessFlag.PRIVATE, AccessFlag.STATIC);
        assertThat(helper.methodTypeSymbol().descriptorString()).isEqualTo("(Ljava/lang/String;)V");
    }

    @Test
    void functionsWhoseEndCannotBeReachedVerify() {
        var bytes = compiledBytes("""
                fn pick(c: bool) -> i32 { if c { return 1; } else { return 2; } }
                fn last(n: i32) -> i32 { { let t = n * 2; if t > 3 { return t; } } { let u = n; return u; } }
                fn spin(n: i32) -> i32 { while true { if n > 0 { return n; } } }
                fn dead(c: bool) -> i32 { print(if c { return 1; 0 } else { return 2; 0 }); return 3; }
                fn early(c: bool) { if c { return; } print(1); }
                print(pick(true) + last(1) + spin(1) + dead(false));
                early(true);
                """);

        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
        assertThat(localVariablesOf(method(ClassFile.of().parse(bytes), "last")))
                .containsExactlyInAnyOrder("n:I", "t:I", "u:I");
    }

    /// Without lowering, the unreachable `print` is emitted after the `return`: the emitter must reject the dead code
    /// as a compiler bug, not patch it nor report it as a module too large.
    @Test
    void deadCodeIsAnInternalError() {
        var source = new SourceText("test.script", "fn f() -> i32 { return 1; print(2); }");
        var bag = new DiagnosticBag(source);
        var module =
                Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "test", GlobalScope.EMPTY, bag);
        assertThat(bag.hasErrors()).isFalse();

        assertThatThrownBy(() -> ModuleClassEmitter.emit(module, JavaClasses.EMPTY))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("dead code");
    }

    @Test
    void aConditionGetsTheLineOfTheCondition() {
        var model = compile("{\n    var n = 0;\n    while\n        n < 3 {\n        n += 1;\n    }\n}");

        // Entries at the same position keep the last line: the block and `var` start together, as do `while` and its
        // condition.
        assertThat(lineNumbers(model)).containsExactly(2, 4, 5);
    }

    @Test
    void aModuleVariableReadLoadsItsCellAndCallsGet() {
        var model = compile("var score = 1;\nfn current() -> i32 { return score; }");

        var instructions = method(model, "current")
                .code()
                .orElseThrow()
                .elementStream()
                .filter(element -> element instanceof Instruction)
                .map(element -> ((Instruction) element).opcode())
                .toList();
        assertThat(instructions).containsExactly(Opcode.LDC, Opcode.INVOKEVIRTUAL, Opcode.IRETURN);
        var cell =
                (ConstantDynamicEntry) constantLoads(method(model, "current")).getFirst();
        assertThat(cell.name().stringValue()).isEqualTo("score");
        assertThat(cell.typeSymbol().descriptorString()).isEqualTo("Lbe/imgn/script/internal/runtime/support/I32Cell;");
    }

    @Test
    void eachModuleVariableHasAPrivateInitializerMethodReturningItsValue() {
        var model = compile("var count = 1;\nlet ratio = 0.5;\nvar ready = true;\nlet name = \"a\";\nprint(count);");

        var initializers = model.methods().stream()
                .filter(method -> method.methodName().stringValue().startsWith("$init$"))
                .toList();
        assertThat(initializers)
                .extracting(method ->
                        method.methodName().stringValue() + method.methodType().stringValue())
                .containsExactly(
                        "$init$count()I", "$init$ratio()F", "$init$ready()Z", "$init$name()Ljava/lang/String;");
        assertThat(initializers)
                .allSatisfy(method -> assertThat(method.flags().flags())
                        .containsExactlyInAnyOrder(AccessFlag.PRIVATE, AccessFlag.STATIC));
    }

    @Test
    void moduleVariablesAreNotLocalVariables() {
        var model = compile("var score = 1;\n{ let local = score; print(local); }");

        assertThat(localVariablesOf(method(model, "$initialize"))).containsExactly("local:I");
    }

    @Test
    void codeUsingModuleVariablesVerifiesAndPassesTheSandboxAudit() {
        var bytes = compiledBytes("""
                var count = 1;
                var ratio = 0.5;
                var ready = false;
                var name = "a";
                fn update() { count += 1; ratio *= 2.0; ready = !ready; name += "b"; }
                update();
                print("${count} ${ratio} ${ready} ${name}");
                var late = { while true { } 1 };
                """);

        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes)).isEmpty();
    }

    /// Linkage entries are numbered in the order the generated code first uses them, so the same source gives the
    /// same bytes; the VM services are an entry only for a module that prints.
    @Test
    void linkageEntriesAreNumberedInOrderOfFirstUse() {
        var withoutPrint =
                Compiler.compile(Source.of("test.script", "var a = 1;\nvar b = 2;\nb = a;"), "test", GlobalScope.EMPTY);
        var withPrint = Compiler.compile(
                Source.of("test.script", "var a = 1;\nfn show() { print(a); }\nvar b = a;\nshow();"),
                "test",
                GlobalScope.EMPTY);

        assertThat(withoutPrint.linkage())
                .containsExactly(
                        new LinkageRequest.ModuleVariable("a", BuiltinType.I32),
                        new LinkageRequest.ModuleVariable("b", BuiltinType.I32));
        assertThat(withPrint.linkage())
                .containsExactly(
                        new LinkageRequest.Services(),
                        new LinkageRequest.ModuleVariable("a", BuiltinType.I32),
                        new LinkageRequest.ModuleVariable("b", BuiltinType.I32));
        var model = ClassFile.of().parse(withPrint.classes().getFirst().classBytes());
        assertThat(constantLoads(method(model, "show")))
                .extracting(constant -> ((ConstantDynamicEntry) constant).name().stringValue())
                .containsExactly("services", "a");
    }

    /// A global variable is reached like a module variable, through a linkage entry named after its path with each
    /// `.` replaced by `$`, since a class file's member names cannot contain `.` (plan amendment 1).
    @Test
    void aDottedGlobalVariableIsALinkageEntryNamedWithDollars() {
        var globals = new GlobalState();
        globals.defineVariable("character.current.MOD", BuiltinType.I32, false, 3);
        globals.defineConstant("rules.bonus", BuiltinType.I32, 2);
        var result = Compiler.compile(Source.of("test.script", """
                        fn current() -> i32 { return character.current.MOD; }
                        fn raise() { character.current.MOD += rules.bonus; }
                        raise();
                        print(current());
                        """), "test", globals.scope());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        var model = ClassFile.of().parse(bytes);

        assertThat(result.linkage())
                .contains(new LinkageRequest.GlobalVariable(
                        "character.current.MOD", new VariableSignature(BuiltinType.I32, false)));
        assertThat(opcodes(method(model, "current"))).containsExactly(Opcode.LDC, Opcode.INVOKEVIRTUAL, Opcode.IRETURN);
        var cell =
                (ConstantDynamicEntry) constantLoads(method(model, "current")).getFirst();
        assertThat(cell.name().stringValue()).isEqualTo("character$current$MOD");
        assertThat(cell.typeSymbol().descriptorString()).isEqualTo("Lbe/imgn/script/internal/runtime/support/I32Cell;");
        assertThat(constantLoads(method(model, "raise")))
                .filteredOn(ConstantDynamicEntry.class::isInstance)
                .extracting(constant -> ((ConstantDynamicEntry) constant).name().stringValue())
                .containsExactly("character$current$MOD", "character$current$MOD");
        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes)).isEmpty();
    }

    /// A host function call is an `invokedynamic` named after the function's path with each `.` replaced by `$`
    /// (plan amendment 1), whose type is the function's JVM type and whose bootstrap method is `Linkage.callSite`
    /// with the index of the function's linkage entry (design 4.1). It stands in the call site's method `$site$1`,
    /// which each call of the function calls and `$link` calls with default arguments (design 5.20.4).
    @Test
    void aDottedHostFunctionCallIsAnInvokedynamicNamedWithDollars() {
        var globals = new GlobalState();
        var signature = new FunctionSignature(List.of(BuiltinType.I32, BuiltinType.STRING), BuiltinType.I32);
        globals.defineFunction(
                "dice.roll",
                signature,
                MethodHandles.dropArguments(MethodHandles.constant(int.class, 4), 0, int.class, String.class));
        var result = Compiler.compile(Source.of("test.script", """
                        fn twice() -> i32 { return dice.roll(1, "d6") + dice.roll(2, "d8"); }
                        print(twice());
                        """), "test", globals.scope());
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        var model = ClassFile.of().parse(bytes);

        assertThat(result.linkage())
                .containsExactly(
                        new LinkageRequest.GlobalFunction("dice.roll", signature), new LinkageRequest.Services());
        assertThat(calledMethods(model, "twice")).containsExactly("$site$1", "$site$1");
        assertThat(calledMethods(model, "$link")).containsExactly("$site$1");
        var callSites = method(model, "$site$1")
                .code()
                .orElseThrow()
                .elementStream()
                .filter(InvokeDynamicInstruction.class::isInstance)
                .map(element -> ((InvokeDynamicInstruction) element).invokedynamic())
                .toList();
        assertThat(callSites).hasSize(1);
        for (var callSite : callSites) {
            assertThat(callSite.name().stringValue()).isEqualTo("dice$roll");
            assertThat(callSite.typeSymbol().descriptorString()).isEqualTo("(ILjava/lang/String;)I");
            var bootstrap = callSite.bootstrap();
            assertThat(bootstrap.bootstrapMethod().asSymbol().methodName())
                    .isEqualTo(CompilerRuntime.LINKAGE_CALL_SITE.name());
            assertThat(bootstrap.arguments())
                    .singleElement()
                    .satisfies(argument ->
                            assertThat(((IntegerEntry) argument).intValue()).isZero());
        }
        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes)).isEmpty();
    }

    /// A function of `random` loads the VM's generator, a linkage entry named `random`, then its arguments, and calls
    /// the generator's method (design 8.1).
    @Test
    void aRandomCallLoadsTheGeneratorAndCallsItsMethod() {
        var result = Compiler.compile(Source.of("test.script", """
                        fn roll(sides: i32) -> i32 { return random.nextI32(sides); }
                        fn spread() -> f32 { return random.range(-1.0, 1.0); }
                        print(roll(6) + random.range(1, 6));
                        print(spread() + random.nextF32());
                        """), "test", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var bytes = result.classes().getFirst().classBytes();
        var model = ClassFile.of().parse(bytes);

        assertThat(result.linkage()).containsOnlyOnce(new LinkageRequest.Random());
        assertThat(opcodes(method(model, "roll")))
                .containsExactly(Opcode.LDC, Opcode.ILOAD_0, Opcode.INVOKEVIRTUAL, Opcode.IRETURN);
        var generator =
                (ConstantDynamicEntry) constantLoads(method(model, "roll")).getFirst();
        assertThat(generator.name().stringValue()).isEqualTo("random");
        assertThat(generator.typeSymbol()).isEqualTo(CompilerRuntime.DETERMINISTIC_RANDOM);
        var calls = method(model, "spread")
                .code()
                .orElseThrow()
                .elementStream()
                .filter(InvokeInstruction.class::isInstance)
                .map(element -> ((InvokeInstruction) element).name().stringValue()
                        + ((InvokeInstruction) element).typeSymbol().descriptorString())
                .toList();
        assertThat(calls).containsExactly("rangeF32(FF)F");
        assertThat(ModuleClassEmitter.classFileApi(JavaClasses.EMPTY).verify(bytes))
                .isEmpty();
        assertThat(SandboxAudit.violations(bytes)).isEmpty();
    }

    @Test
    void aRandomCallIsAttributedToItsLine() {
        var model = compile("print(1 +\n    random.nextI32(\n    0));");

        assertThat(lineNumbersBeforeCallsOf(model, "nextI32")).containsExactly(2);
    }

    private static ClassModel compile(String text) {
        return ClassFile.of().parse(compiledBytes(text));
    }

    private static byte[] compiledBytes(String text) {
        var result = Compiler.compile(Source.of("test.script", text), "test", GlobalScope.EMPTY);
        // Some cases have unreachable code on purpose, which is only a warning.
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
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

    private static List<String> localVariables(ClassModel model) {
        var code = model.methods().getFirst().code().orElseThrow();
        var table = code.findAttribute(Attributes.localVariableTable()).orElseThrow();
        return table.localVariables().stream()
                .map(local -> local.name().stringValue() + ":" + local.type().stringValue())
                .toList();
    }

    private static MethodModel method(ClassModel model, String name) {
        return model.methods().stream()
                .filter(method -> method.methodName().equalsString(name))
                .findFirst()
                .orElseThrow();
    }

    /// Returns the names of the methods of its own class that the method `name` of `model` calls, in order.
    private static List<String> calledMethods(ClassModel model, String name) {
        return method(model, name)
                .code()
                .orElseThrow()
                .elementStream()
                .filter(InvokeInstruction.class::isInstance)
                .map(InvokeInstruction.class::cast)
                .filter(invoke -> invoke.owner().equals(model.thisClass()))
                .map(invoke -> invoke.name().stringValue())
                .toList();
    }

    private static List<Opcode> opcodes(MethodModel method) {
        return method.code()
                .orElseThrow()
                .elementStream()
                .filter(element -> element instanceof Instruction)
                .map(element -> ((Instruction) element).opcode())
                .toList();
    }

    /// Returns the constants `method` loads with `ldc`, in code order.
    private static List<LoadableConstantEntry> constantLoads(MethodModel method) {
        var constants = new ArrayList<LoadableConstantEntry>();
        for (var element : method.code().orElseThrow()) {
            if (element instanceof ConstantInstruction.LoadConstantInstruction load) {
                constants.add(load.constantEntry());
            }
        }
        return constants;
    }

    private static List<String> localVariablesOf(MethodModel method) {
        var table = method.code()
                .orElseThrow()
                .findAttribute(Attributes.localVariableTable())
                .orElseThrow();
        return table.localVariables().stream()
                .map(local -> local.name().stringValue() + ":" + local.type().stringValue())
                .toList();
    }

    private static List<Integer> localVariableSlots(ClassModel model) {
        var code = model.methods().getFirst().code().orElseThrow();
        var table = code.findAttribute(Attributes.localVariableTable()).orElseThrow();
        return table.localVariables().stream().map(local -> local.slot()).toList();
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
