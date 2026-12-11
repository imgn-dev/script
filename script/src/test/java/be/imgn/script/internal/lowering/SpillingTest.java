package be.imgn.script.internal.lowering;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.java.DeclarationOptions;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.Checker;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// The spilling (milestone 4 design 7.5, rule 8) of `if let` over calls that map exceptions to results, and of loops
/// in value blocks: each program is lowered and walked by a [StackDepthWalker], which checks that every needy node
/// runs on an empty operand stack, then run through the public API, whose printed lines show that every spilled
/// expression runs exactly when, and as often as, it is written to, and in the order written.
class SpillingTest {

    private static final String NOTE = "fn note(text: string) -> string { print(text); return text; }\n";

    /// One case per emitter site that pushes before its operands, per evaluation point, and the design's examples
    /// with `if let` in place of `match`.
    static Stream<Arguments> programs() {
        return Stream.of(
                program("new", NOTE + """
                        fn make(text: string) -> i32 {
                            return new Spy("c", if let Ok(n) = Spy.parse(note(text)) { n } else { -1 }).code();
                        }
                        print(make("4"));
                        print(make("x"));
                        """, "4", "4", "x", "-1"),
                program("a five-part interpolation", NOTE + """
                        fn describe(text: string) -> string {
                            return "${note("a")}-${if let Ok(n) = Spy.parse(note(text)) { n } else { 0 }}-${note("c")}";
                        }
                        print(describe("7"));
                        """, "a", "7", "c", "a-7-c"),
                program("print", """
                        fn show(text: string) { print(if let Ok(n) = Spy.parse(text) { n * 2 } else { -1 }); }
                        show("4");
                        show("x");
                        """, "8", "-1"),
                program(
                        "the random generator",
                        "print(random.range(3, if let Ok(n) = Spy.parse(\"3\") { n } else { 3 }));",
                        "3"),
                program("a module variable store", """
                        var total = 1;
                        fn add(text: string) { total = total + if let Ok(n) = Spy.parse(text) { n } else { 0 }; }
                        add("2");
                        add("x");
                        add("3");
                        print(total);
                        """, "6"),
                program(
                        "a module variable's initialiser",
                        "let opening = 1 + if let Ok(n) = Spy.parse(\"4\") { n } else { 0 };\nprint(opening);",
                        "5"),
                program("a Java field store", """
                        let quests = new Spy();
                        var current = new Spy();
                        let original = current;
                        current.title = if let Ok(q) = quests.find("dragon") { current = new Spy(); q } else { "" };
                        print(original.title);
                        print(current.title);
                        """, "the dragon's lair", "untitled"),
                program("a receiver that is a call", """
                        let quests = new Spy();
                        let probe = new Spy();
                        fn target() -> Spy { print("receiver"); return probe; }
                        target().receive(if let Ok(q) = quests.find("dragon") { print("found"); q } else { "none" });
                        print(probe.received());
                        """, "receiver", "found", "the dragon's lair"),
                program("an earlier argument", NOTE + """
                        let quests = new Spy();
                        let probe = new Spy();
                        probe.receiveBoth(note("a"), if let Ok(q) = quests.find("dragon") { note("b") } else { "" });
                        print(probe.received());
                        """, "a", "b", "a+b"),
                program("a later 'else if' condition", """
                        fn choose(x: i32, text: string) -> string {
                            if x > 0 {
                                return "positive";
                            } else if 1 + (if let Ok(n) = Spy.parse(text) { print("parsed"); n } else { 0 }) > 2 {
                                return "large";
                            } else {
                                return "small";
                            }
                        }
                        print(choose(1, "5"));
                        print(choose(0, "5"));
                        print(choose(0, "1"));
                        """, "positive", "parsed", "large", "parsed", "small"),
                program("a loop condition with 'continue'", """
                        fn count(limit: string) -> i32 {
                            var i = 0;
                            var tests = 0;
                            while i < (if let Ok(n) = Spy.parse(limit) { tests += 1; n } else { 0 }) {
                                i += 1;
                                if i == 2 {
                                    continue;
                                }
                                print("iteration ${i}");
                            }
                            return tests;
                        }
                        print(count("3"));
                        """, "iteration 1", "iteration 3", "4"),
                program("a guard", """
                        fn size(x: i32, text: string) -> string {
                            return match x {
                                0 => "zero",
                                n if n > (if let Ok(m) = Spy.parse(text) { print("parsed"); m } else { 0 }) => "big",
                                _ => "small",
                            };
                        }
                        print(size(0, "3"));
                        print(size(5, "3"));
                        print(size(2, "3"));
                        """, "zero", "parsed", "big", "parsed", "small"),
                program("the right operand of '&&'", """
                        fn check(flag: bool, text: string) -> bool {
                            return flag && (if let Ok(n) = Spy.parse(text) { print("parsed"); n > 0 } else { false });
                        }
                        print(check(false, "1"));
                        print(check(true, "1"));
                        """, "false", "parsed", "true"),
                program("the right operand of '||'", """
                        fn check(flag: bool, text: string) -> bool {
                            return flag || (if let Ok(n) = Spy.parse(text) { print("parsed"); n > 0 } else { false });
                        }
                        print(check(true, "1"));
                        print(check(false, "1"));
                        """, "true", "parsed", "true"),
                program("a branch value", """
                        fn value(flag: bool, text: string) -> i32 {
                            return 1 + if flag { if let Ok(n) = Spy.parse(text) { n } else { 0 } } else { 10 };
                        }
                        print(value(false, "5"));
                        print(value(true, "5"));
                        """, "11", "6"),
                program("a 'var' operand that the spilled code assigns", """
                        fn f(s: string) -> i32 {
                            var a = 1;
                            return a + (if let Ok(n) = Spy.parse(s) { a = n; n } else { 0 });
                        }
                        print(f("5"));
                        """, "6"),
                program("a loop in a value block", "print(1 + { var i = 0; while i < 3 { i += 1; } i });", "4"),
                program("a compound 'if' value as an argument", """
                        struct P { x: i32, y: i32 }
                        fn show(p: P) -> string { return "${p.x},${p.y}"; }
                        fn make(flag: bool, text: string) -> string {
                            return show(if flag {
                                P { x: if let Ok(n) = Spy.parse(text) { n } else { -1 }, y: 2 }
                            } else {
                                P { x: 0, y: 0 }
                            });
                        }
                        print(make(true, "7"));
                        print(make(true, "x"));
                        print(make(false, "7"));
                        """, "7,2", "-1,2", "0,0"),
                program(
                        "the design's operand example",
                        "fn f(s: string) { print(1 + if let Ok(n) = Spy.parse(s) { n } else { 0 }); }\nf(\"2\");",
                        "3"),
                program("the design's construction example", NOTE + """
                        fn f(s: string) -> string {
                            let made = new Spy(note("m"), if let Ok(n) = Spy.parse(note(s)) { n } else { 0 });
                            return "${made.label()} ${made.code()}";
                        }
                        print(f("9"));
                        """, "m", "9", "m 9"),
                program("the design's 'else if' example", """
                        fn a() { print("a"); }
                        fn b() { print("b"); }
                        fn f(x: i32, s: string) {
                            if x > 0 { a(); } else if 1 + (if let Ok(n) = Spy.parse(s) { n } else { 0 }) > 2 { b(); }
                        }
                        f(1, "5");
                        f(0, "5");
                        f(0, "1");
                        """, "a", "b"),
                program("the design's loop example", """
                        fn f(s: string) -> i32 {
                            var n = 0;
                            while n < (if let Ok(v) = Spy.parse(s) { v } else { 0 }) { n += 1; }
                            return n;
                        }
                        print(f("4"));
                        """, "4"),
                program("the design's guard example", """
                        enum Outcome { Hit { damage: i32 }, Miss }
                        fn f(o: Outcome, s: string) -> string {
                            return match o {
                                Outcome.Hit { damage }
                                        if damage > (if let Ok(n) = Spy.parse(s) { n } else { 0 }) => "A",
                                _ => "B",
                            };
                        }
                        print(f(Outcome.Hit { damage: 5 }, "3"));
                        print(f(Outcome.Hit { damage: 5 }, "8"));
                        print(f(Outcome.Miss, "3"));
                        """, "A", "B", "B"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("programs")
    void everyNeedyNodeRunsOnAnEmptyStack(String name, String text, List<String> expected) {
        var walker = new StackDepthWalker();

        walker.module(lower(text));

        assertThat(walker.violations()).isEmpty();
        assertThat(walker.needyNodes()).isPositive();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("programs")
    void spilledExpressionsRunWhenAndAsOftenAsWritten(String name, String text, List<String> expected) {
        var printed = new ArrayList<String>();
        var vm = engine().newVm(printed::add);

        vm.load(Source.of("spilling.script", text));

        assertThat(printed).containsExactlyElementsOf(expected);
    }

    /// Pure operands, a literal and reads of a `let` variable and of parameters, stay in place, and so does each `if
    /// let`, whose value is the read of its result local once its statements are spilled: nothing is held.
    @Test
    void pureOperandsAreNotHeldInHiddenLocals() {
        var module = lower("""
                fn f(a: i32, s: string, receiver: Spy) -> i32 {
                    let b = 2;
                    receiver.receive(if let Ok(t) = Spy.parse(s) { "${t}" } else { "" });
                    print(1 + if let Ok(n) = Spy.parse(s) { n } else { 0 });
                    return a + b * (if let Ok(n) = Spy.parse(s) { n } else { 0 });
                }
                """);

        assertThat(spilledLocals(module)).isZero();
    }

    /// An operand that is not pure, before the operand that spills, is held: a `var` that the spilled code may
    /// assign, and a call. The `if let` after it is the read of its result local, which needs no holding.
    @Test
    void operandsThatAreNotPureAreHeldInHiddenLocals() {
        var module = lower("""
                fn g() -> i32 { return 1; }
                fn f(s: string) -> i32 {
                    var a = 1;
                    print(g() + (if let Ok(n) = Spy.parse(s) { n } else { 0 }));
                    return a + (if let Ok(n) = Spy.parse(s) { a = n; n } else { 0 });
                }
                """);

        assertThat(spilledLocals(module)).isEqualTo(2);
    }

    /// A loop whose condition spills becomes a loop without a condition, whose body starts with the spilled
    /// statements and the test.
    @Test
    void aLoopWhoseConditionSpillsTestsItInItsBody() {
        var module = lower("""
                fn f(s: string) -> i32 {
                    var n = 0;
                    while n < (if let Ok(v) = Spy.parse(s) { v } else { 0 }) { n += 1; }
                    return n;
                }
                """);

        var loops = new ArrayList<BoundStatement.Loop>();
        new BoundTreeWalker(
                        statement -> {
                            if (statement instanceof BoundStatement.Loop loop) {
                                loops.add(loop);
                            }
                        },
                        expression -> {})
                .walk(new BoundStatement.BlockStatement(
                        module.functions().getFirst().body()));
        assertThat(loops).singleElement().satisfies(loop -> {
            assertThat(loop.condition()).isNull();
            assertThat(loop.body().statements()).hasSizeGreaterThan(2);
        });
    }

    private static Arguments program(String name, String text, String... expected) {
        return Arguments.of(name, text, List.of(expected));
    }

    /// Returns how many hidden locals the spilling declared in `module`.
    private static int spilledLocals(BoundModule module) {
        var count = new int[] {0};
        var walker = new BoundTreeWalker(
                statement -> {
                    if (statement instanceof BoundStatement.VariableDeclaration declaration
                            && declaration.variable().kind() == LocalKind.HIDDEN
                            && declaration.variable().name().equals(Spiller.SPILLED)) {
                        count[0]++;
                    }
                },
                expression -> {});
        for (var function : module.functions()) {
            walker.walk(new BoundStatement.BlockStatement(function.body()));
        }
        module.statements().forEach(walker::walk);
        return count[0];
    }

    private static BoundModule lower(String text) {
        var source = new SourceText("spilling.script", text);
        var bag = new DiagnosticBag(source);
        var globals = internalScope();
        var module = Checker.check(Parser.parse(source, Lexer.tokenize(source, bag), bag), "spilling", globals, bag);
        assertThat(bag.hasErrors()).as(bag.diagnostics().toString()).isFalse();
        return Lowerer.lower(module, globals.javaClasses().structRecords(), CompilerSettings.PRODUCTION);
    }

    /// Returns the definitions of an engine that declares the classes [#engine()] declares, as the compiler sees
    /// them.
    private static GlobalScope internalScope() {
        var options = new DeclarationOptions.Builder(SpillProbe.class);
        options.name("Spy");
        options.mapException("parse", SpillProbe.BadInput.class);
        options.mapException("find", SpillProbe.BadInput.class);
        var definitions = new EngineDefinitions.Builder();
        definitions.declareClass(new DeclaredClass(SpillProbe.class, "Spy"));
        return new GlobalState(definitions.build(JavaClasses.of(List.of(options.build())))).scope();
    }

    private static Engine engine() {
        return Engine.builder()
                .declareClass(
                        SpillProbe.class,
                        probe -> probe.name("Spy")
                                .mapException("parse", SpillProbe.BadInput.class)
                                .mapException("find", SpillProbe.BadInput.class))
                .build();
    }
}
