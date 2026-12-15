package be.imgn.script.internal.codegen;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.lowering.Lowerer;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;
import org.junit.jupiter.api.Test;

class MeteringPlanTest {

    /// Functions whose entry weights grow fourfold per level: `l0` weighs a step or two, `l3` over a hundred,
    /// and `l4` over 256, which meters it.
    private static final String LEVELS = """
            fn l0(x: i32) -> i32 { return x + 1; }
            fn l1(x: i32) -> i32 { return l0(x) + l0(x + 1) + l0(x + 2) + l0(x + 3); }
            fn l2(x: i32) -> i32 { return l1(x) + l1(x + 1) + l1(x + 2) + l1(x + 3); }
            fn l3(x: i32) -> i32 { return l2(x) + l2(x + 1) + l2(x + 2) + l2(x + 3); }
            fn l4(x: i32) -> i32 { return l3(x) + l3(x + 1) + l3(x + 2) + l3(x + 3); }
            """;

    @Test
    void recursionMetersEveryFunctionOnTheCycle() {
        var plan = new Plan("""
                fn again(n: i32) -> i32 { if n > 0 { return again(n - 1); } return 0; }
                fn ping(n: i32) -> i32 { if n > 0 { return pong(n - 1); } return 0; }
                fn pong(n: i32) -> i32 { return ping(n); }
                fn leaf(n: i32) -> i32 { return n + 1; }
                print(again(1) + ping(2) + leaf(3));
                """);

        assertThat(plan.isMetered("again")).isTrue();
        assertThat(plan.isMetered("ping")).isTrue();
        assertThat(plan.isMetered("pong")).isTrue();
        assertThat(plan.isMetered("leaf")).isFalse();
    }

    @Test
    void aFunctionReachedOtherThanByADirectCallIsMetered() {
        var plan = new Plan("""
                export fn shown(n: i32) -> i32 { return n; }
                fn taken(n: i32) -> i32 { return n; }
                fn unused(n: i32) -> i32 { return n; }
                fn called(n: i32) -> i32 { return n; }
                let f = taken;
                print(f(1) + called(2) + shown(3));
                let g = fn(x: i32) => x * 2;
                print(g(3));
                """);

        assertThat(plan.isMetered("shown")).isTrue();
        assertThat(plan.isMetered("taken")).isTrue();
        assertThat(plan.isMetered("unused")).isTrue();
        assertThat(plan.isMetered("called")).isFalse();
        assertThat(plan.lambdas())
                .isNotEmpty()
                .allSatisfy(lambda -> assertThat(plan.plan.isMetered(lambda)).isTrue());
    }

    @Test
    void aFunctionHeavierThan256StepsIsMeteredAndOthersAreFolded() {
        var plan = new Plan(LEVELS + "print(l4(1));");

        assertThat(plan.isMetered("l3")).isFalse();
        assertThat(plan.isMetered("l4")).isTrue();
        assertThat(plan.entryWeight("l3")).isLessThanOrEqualTo(MeteringPlan.METERED_ENTRY_STEPS);
        assertThat(plan.entryWeight("l4")).isGreaterThan(MeteringPlan.METERED_ENTRY_STEPS);
        assertThat(plan.entryWeight("l1")).isGreaterThan(4 * plan.entryWeight("l0"));
        assertThat(plan.entryWeight("l4")).isGreaterThan(4 * plan.entryWeight("l3"));
        assertThat(plan.depthWeight("l4"))
                .isEqualTo(
                        plan.frame("l4") + plan.frame("l3") + plan.frame("l2") + plan.frame("l1") + plan.frame("l0"));
    }

    @Test
    void anInitializerCountsTheFunctionsItFolds() {
        var plan = new Plan(LEVELS + "print(l3(1));\nprint(l3(2));");

        assertThat(plan.plan.entryWeight(plan.module.statements())).isGreaterThan(2 * plan.entryWeight("l3"));
        var statements = plan.module.statements();
        assertThat(plan.plan.depthWeight(statements))
                .isEqualTo(FrameSizeEstimate.units(List.of(), statements) + plan.depthWeight("l3"));
    }

    /// A frame weighs its slots (milestone 8 design CD2): a function of 300 locals weighs more than one of 3, and a
    /// function reached through a value adds the units of that path to the same frame.
    @Test
    void aFrameWeighsItsLocalsAndAValuePathAddsItsUnits() {
        var locals = new StringBuilder();
        for (var index = 1; index < 300; index++) {
            locals.append("let v")
                    .append(index)
                    .append(" = v")
                    .append(index - 1)
                    .append(" + 1;\n");
        }
        var plan = new Plan("fn small(v0: i32) -> i32 { let v1 = v0 + 1; let v2 = v1 + 1; return v2; }\n"
                + "fn large(v0: i32) -> i32 {\n" + locals + "return v299;\n}\n"
                + "fn taken(v0: i32) -> i32 { let v1 = v0 + 1; let v2 = v1 + 1; return v2; }\n"
                + "let f = taken;\nprint(small(1) + large(2) + f(3));");

        assertThat(plan.depthWeight("small")).isEqualTo(plan.frame("small"));
        assertThat(plan.depthWeight("large")).isGreaterThan(plan.depthWeight("small") + 15);
        assertThat(plan.depthWeight("taken")).isEqualTo(plan.depthWeight("small") + MeteringPlan.VALUE_PATH_UNITS);
    }

    @Test
    void weightsSaturate() {
        var calls = "var sum = 0;\n" + "sum += l3(1);\n".repeat(8000);
        var plan = new Plan(LEVELS + "export fn many() -> i32 {\n" + calls + "return sum;\n}");

        assertThat(plan.entryWeight("many")).isEqualTo(MeteringPlan.SATURATION);
    }

    @Test
    void aBranchIsHeavyOverFourSteps() {
        var plan = new Plan(LEVELS + """
                export fn choose(k: i32) -> i32 {
                    if k > 0 {
                        return k + 1;
                    } else {
                        return l2(k) + l2(k + 1);
                    }
                }
                """);
        var choice =
                (BoundStatement.If) plan.function("choose").body().statements().getFirst();
        var light = choice.arms().getFirst().block();
        var heavy = requireNonNull(choice.elseBlock());

        assertThat(plan.plan.isHeavy(light)).isFalse();
        assertThat(plan.plan.isHeavy(heavy)).isTrue();
        assertThat(plan.plan.branchWeight(heavy))
                .isGreaterThan(MeteringPlan.HEAVY_BRANCH_STEPS)
                .isGreaterThanOrEqualTo(2 * plan.entryWeight("l2"));
    }

    @Test
    void aWeightOverAShortIsLoadedWithLdc() {
        var calls = "var sum = 0;\n" + "sum += l3(1);\n".repeat(250);
        var text = LEVELS + "export fn many() -> i32 {\n" + calls + "return sum;\n}";
        var weight = new Plan(text).entryWeight("many");
        var compiled = Compiler.compile(
                Source.of("weights.script", text),
                "weights",
                GlobalScope.EMPTY,
                CompilerSettings.PRODUCTION.withMetering(true));
        var model = ClassFile.of().parse(compiled.classes().getFirst().classBytes());
        var many = model.methods().stream()
                .filter(method -> method.methodName().equalsString("many"))
                .findFirst()
                .orElseThrow();
        var elements = many.code().orElseThrow().elementList();

        assertThat(weight).isGreaterThan(Short.MAX_VALUE);
        assertThat(enterWeight(elements)).isEqualTo(weight);
    }

    /// Returns the weight the first `Meter.enter` of `elements` charges, checking it is loaded with `ldc`.
    private static int enterWeight(List<CodeElement> elements) {
        var instructions = elements.stream()
                .filter(Instruction.class::isInstance)
                .map(Instruction.class::cast)
                .toList();
        for (var index = 0; index < instructions.size(); index++) {
            if (instructions.get(index) instanceof InvokeInstruction invoke
                    && invoke.name().equalsString(CompilerRuntime.METER_ENTER.name())) {
                var load = (ConstantInstruction) instructions.get(index - 2);
                assertThat(load.opcode()).isIn(Opcode.LDC, Opcode.LDC_W);
                return (Integer) load.constantValue();
            }
        }
        throw new AssertionError("no Meter.enter");
    }

    /// A module lowered as a metered compile lowers it, and its plan.
    private static final class Plan {

        private final BoundModule module;

        private final MeteringPlan plan;

        Plan(String text) {
            var source = new SourceText("plan.script", text);
            var bag = new DiagnosticBag(source);
            var checked = Checker.check(
                    Parser.parse(source, Lexer.tokenize(source, bag), bag), "plan", GlobalScope.EMPTY, bag);
            assertThat(bag.hasErrors()).as("%s", bag.diagnostics()).isFalse();
            module = Lowerer.lower(
                    checked,
                    GlobalScope.EMPTY.javaClasses().structRecords(),
                    CompilerSettings.PRODUCTION.withMetering(true));
            plan = new MeteringPlan(module.functions(), module.statements());
        }

        BoundFunction function(String name) {
            return module.functions().stream()
                    .filter(function -> function.symbol().name().equals(name))
                    .findFirst()
                    .orElseThrow();
        }

        List<FunctionSymbol> lambdas() {
            return module.functions().stream()
                    .map(BoundFunction::symbol)
                    .filter(symbol -> symbol.name().contains("lambda"))
                    .toList();
        }

        boolean isMetered(String name) {
            return plan.isMetered(function(name).symbol());
        }

        int entryWeight(String name) {
            return plan.entryWeight(function(name).symbol());
        }

        int depthWeight(String name) {
            return plan.depthWeight(function(name).symbol());
        }

        /// Returns the depth units of the frame of the function `name` alone.
        int frame(String name) {
            var function = function(name);
            return FrameSizeEstimate.units(
                    function.parameters(), List.of(new BoundStatement.BlockStatement(function.body())));
        }
    }
}
