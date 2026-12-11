package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import be.imgn.script.Diagnostic;
import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.Parser;
import be.imgn.script.internal.syntax.SourceText;
import be.imgn.script.internal.vm.Dependency;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.internal.vm.Signature.ConstantSignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class CheckerTest {

    private List<Diagnostic> diagnostics = List.of();

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "1 + 2 ~ I32_ADD ~ i32",
                "1 % 2 ~ I32_REMAINDER ~ i32",
                "1.0 / 2.0 ~ F32_DIVIDE ~ f32",
                "\"a\" + \"b\" ~ STRING_CONCATENATE ~ string",
                "1 < 2 ~ I32_LESS ~ bool",
                "1.0 >= 2.0 ~ F32_GREATER_OR_EQUAL ~ bool",
                "1 == 2 ~ I32_EQUAL ~ bool",
                "1.0 != 2.0 ~ F32_NOT_EQUAL ~ bool",
                "true == false ~ BOOL_EQUAL ~ bool",
                "\"a\" != \"b\" ~ STRING_NOT_EQUAL ~ bool",
                "true && false ~ BOOL_AND ~ bool",
                "true || false ~ BOOL_OR ~ bool",
                "1 & 2 ~ I32_BIT_AND ~ i32",
                "1 | 2 ~ I32_BIT_OR ~ i32",
                "1 ^ 2 ~ I32_BIT_XOR ~ i32",
                "1 << 2 ~ I32_SHIFT_LEFT ~ i32",
                "1 >> 2 ~ I32_SHIFT_RIGHT ~ i32",
                "1 >>> 2 ~ I32_SHIFT_RIGHT_UNSIGNED ~ i32",
                "\"a\" < \"b\" ~ STRING_LESS ~ bool",
                "\"a\" >= \"b\" ~ STRING_GREATER_OR_EQUAL ~ bool"
            })
    void binaryOperatorsResolveForTheirOperandTypes(String expression, String boundOperator, String resultType) {
        var printed = printedExpression(expression);

        assertThat(diagnostics).isEmpty();
        var binary = (BoundExpression.Binary) printed;
        assertThat(binary.operator().name()).isEqualTo(boundOperator);
        assertThat(binary.type().displayName()).isEqualTo(resultType);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "1 + 1.0 ~ operator '+' cannot be applied to 'i32' and 'f32'",
                "\"a\" + 1 ~ operator '+' cannot be applied to 'string' and 'i32'",
                "\"a\" - \"b\" ~ operator '-' cannot be applied to 'string' and 'string'",
                "\"a\" < 1 ~ operator '<' cannot be applied to 'string' and 'i32'",
                "true & false ~ operator '&' cannot be applied to 'bool' and 'bool'",
                "1.0 << 1 ~ operator '<<' cannot be applied to 'f32' and 'i32'",
                "true < false ~ operator '<' cannot be applied to 'bool' and 'bool'",
                "1 == true ~ operator '==' cannot be applied to 'i32' and 'bool'",
                "1 && 2 ~ operator '&&' cannot be applied to 'i32' and 'i32'",
                "true + true ~ operator '+' cannot be applied to 'bool' and 'bool'"
            })
    void binaryOperatorsOnOtherTypesAreErrors(String expression, String message) {
        check("print(" + expression + ");");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
    }

    @Test
    void aListLiteralTakesItsTypeFromWhereItGoes() {
        check("""
                fn f(xs: List<f32>) -> List<List<f32>> { return [xs, []]; }
                var a: Array<i32> = [];
                var b: List<Option<i32>> = [None];
                b.add(None);
                b[0] = Some(1);
                let c = [1, 2];
                """);

        assertThat(diagnostics).isEmpty();
    }

    @Test
    void anEmptyLiteralWithoutAnExpectedTypeIsNotInferred() {
        check("let a = [];\nlet b = [{ while true {} }];");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0262", "E0262");
    }

    @Test
    void indexingNeedsACollectionAndAnI32() {
        check("let s = \"abc\";\nprint(s[0]);\nlet xs = [1];\nprint(xs[1.0]);");

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple("E0288", "cannot index a value of type 'string'"),
                        tuple("E0210", "expected a value of type 'i32', found 'f32'"));
    }

    @Test
    void changingAnElementNeedsAPlace() {
        check("""
                fn make() -> List<i32> { return [1]; }
                fn f(xs: List<i32>) {
                    let ys = [1];
                    ys[0] = 2;
                    xs.add(1);
                    make()[0] = 1;
                    make().add(1);
                }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactlyInAnyOrder(
                        tuple("E0216", "cannot change 'ys' because it is a 'let' variable"),
                        tuple("E0216", "cannot change 'xs' because it is a parameter"),
                        tuple("E0107", "only a variable can be assigned"),
                        tuple(
                                "E0284",
                                "'add' changes its collection, so it needs a variable or field that can be assigned"));
    }

    @Test
    void compoundValuesHoldingCollectionsAreConstructed() {
        check("""
                struct Bag { items: List<f32>, tags: List<string> = [] }
                enum Shape { Points(List<f32>), Empty }
                let b = Bag { items: [] };
                let s = Some([1]);
                let p = Shape.Points([2.0]);
                let r: Result<List<i32>, string> = Ok([]);
                """);

        assertThat(diagnostics).isEmpty();
    }

    @Test
    void literalsInFieldsTakeTheFieldTypes() {
        check("""
                struct Bag { items: List<f32> }
                let b = Bag { items: ["a"] };
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple("E0210", "expected a value of type 'f32', found 'string'"));
    }

    @Test
    void unaryOperatorsResolveForTheirOperandTypes() {
        assertThat(((BoundExpression.Unary) printedExpression("-(1)")).operator())
                .isEqualTo(BoundUnaryOperator.I32_NEGATE);
        assertThat(((BoundExpression.Unary) printedExpression("-(2.0)")).operator())
                .isEqualTo(BoundUnaryOperator.F32_NEGATE);
        assertThat(((BoundExpression.Unary) printedExpression("!true")).operator())
                .isEqualTo(BoundUnaryOperator.BOOL_NOT);
    }

    @Test
    void unaryOperatorsOnOtherTypesAreErrors() {
        check("print(-true);\nprint(!1);\nprint(-\"a\");");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "operator '-' cannot be applied to 'bool'",
                        "operator '!' cannot be applied to 'i32'",
                        "operator '-' cannot be applied to 'string'");
    }

    @Test
    void anOperandWithoutAValueIsReportedOnce() {
        check("print(print(1) == print(2));");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("this expression produces no value");
        assertThat(diagnostics.getFirst().location().column()).isEqualTo(7);
    }

    @Test
    void eachMisuseOfPrintHasItsOwnDiagnostic() {
        check("print();\nprint(1, 2);\nprint(print(1));\nprint;\nprint + 1;\n1(2);\nprint(1)(2);\n1 + 2;");

        assertThat(diagnostics)
                .extracting(Diagnostic::code)
                .containsExactly("E0204", "E0204", "E0205", "E0207", "E0207", "E0208", "E0208", "E0206");
        assertThat(diagnostics.get(6).message()).isEqualTo("a value of type '()' cannot be called");
    }

    @Test
    void printCanBeCalledThroughParentheses() {
        check("(print)(1);");

        assertThat(diagnostics).isEmpty();
    }

    @Test
    void anErrorIsNeverReportedTwice() {
        check("print(unknown + 1);\nunknown + 1;\nprint(unknown);\nunknown(1);\nprint(-missing);\nprint(1 + (2 < x));");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "unknown name 'unknown'",
                        "unknown name 'unknown'",
                        "unknown name 'unknown'",
                        "unknown name 'unknown'",
                        "unknown name 'missing'",
                        "unknown name 'x'");
    }

    /// A rejected jump leaves its branch erroneous rather than of type `()`, so the branch types are not compared.
    @Test
    void aRejectedJumpInAValueIsReportedOnce() {
        check("while true { let a: i32 = if true { continue; } else { 1 }; let b = if true { 2 } else { break; }; }\n"
                + "let c: i32 = if true { return; } else { 3 };");

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "'continue' cannot leave a block that is used as a value",
                        "'break' cannot leave a block that is used as a value",
                        "'return' can only be used inside a function");
    }

    @Test
    void aVariableIsVisibleFromTheEndOfItsDeclarationToTheEndOfItsBlock() {
        check("{ let x = 1; { let x = x + 1; print(x); } print(x); }\n{ print(x); }");

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unknown name 'x'");
    }

    @Test
    void aVariableTakesItsInitialisersTypeOrItsAnnotation() {
        var module = check("{ let a = 1.5; let b: string = \"s\"; }");

        assertThat(diagnostics).isEmpty();
        var block = ((BoundStatement.BlockStatement) module.statements().getFirst()).block();
        assertThat(block.statements())
                .extracting(statement -> ((BoundStatement.VariableDeclaration) statement)
                        .variable()
                        .type())
                .containsExactly(BuiltinType.F32, BuiltinType.STRING);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            quoteCharacter = '|',
            value = {
                "{ let x: i32 = 1.0; } ~ expected a value of type 'i32', found 'f32'",
                "{ let x: vec = 1; } ~ unknown type 'vec'",
                "{ let x: Subscription = 1; } ~ 'Subscription' is a built-in name that is not supported yet",
                "{ let x: Map = 1; } ~ 'Map' takes two type arguments, found 0",
                "{ let x = print(1); } ~ this expression produces no value",
                "{ let x = 1; let x = 2; } ~ 'x' is already defined in this scope",
                "{ let math = 1; } ~ 'math' is a built-in name and cannot be redefined",
                "{ let x = 1; x = 2; } ~ cannot assign to 'x' because it is a 'let' variable",
                "{ var x = 1; x = 2.0; } ~ expected a value of type 'i32', found 'f32'",
                "{ var x = 1; x += 2.0; } ~ operator '+=' cannot be applied to 'i32' and 'f32'",
                "{ y = 1; } ~ unknown name 'y'",
                "{ print = 1; } ~ cannot assign to 'print' because it is a function",
                "if 1 { } ~ expected a value of type 'bool', found 'i32'",
                "while \"x\" { } ~ expected a value of type 'bool', found 'string'",
                "print(if true { 1 }); ~ 'if' used as a value needs an 'else' branch",
                "print(if true { 1 } else { \"a\" }); ~ 'if' branches have different types: 'i32' and 'string'",
                "{ let v = 1 + { print(1); }; } ~ this expression produces no value",
                "{ 1 } ~ expression result is unused",
                "let x = 1; x = 2; ~ cannot assign to 'x' because it is a 'let' variable",
                "print(i32); ~ 'i32' is a type, not a value",
                "print(None); ~ the type of 'None' cannot be inferred here; store it in a typed variable first",
                "Ok(1); ~ the type of 'Ok' cannot be inferred here; store it in a typed variable first"
            })
    void misusesOfVariablesAndControlFlowHaveTheirOwnDiagnostic(String source, String message) {
        check(source);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(message);
    }

    @Test
    void anErroneousVariableSilencesItsUses() {
        check("{ let x = unknown; print(x + 1); var y = x; y = 2; }\nlet z = unknown;\nprint(z + 1);\nz = 2;");

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0201", "E0201");
    }

    @Test
    void anIfCompletesNormallyUnlessEveryBranchCannot() {
        var module = check("while true { }\nif true { while true { } } else { print(1); }");

        assertThat(module.statements())
                .extracting(BoundStatement::completesNormally)
                .containsExactly(false, true);
    }

    private BoundExpression printedExpression(String expression) {
        var module = check("print(" + expression + ");");
        var statement = (BoundStatement.ExpressionStatement) module.statements().getFirst();
        return ((BoundExpression.Print) statement.expression()).argument();
    }

    @Test
    void functionsAreDeclaredBeforeAnyCodeIsBound() {
        var module = check("""
                print(isEven(4));
                fn isEven(n: i32) -> bool { if n == 0 { return true; } return isOdd(n - 1); }
                fn isOdd(n: i32) -> bool { if n == 0 { return false; } return isEven(n - 1); }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions())
                .extracting(function -> function.symbol().name())
                .containsExactly("isEven", "isOdd");
        var print = (BoundExpression.Print)
                ((BoundStatement.ExpressionStatement) module.statements().getFirst()).expression();
        var call = (BoundExpression.Call) print.argument();
        assertThat(call.function()).isSameAs(module.functions().getFirst().symbol());
        assertThat(call.type()).isEqualTo(BuiltinType.BOOL);
    }

    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            quoteCharacter = '|',
            value = {
                "fn f() -> i32 { } ~ function 'f' must return a value of type 'i32' on every path",
                "fn f(c: bool) -> i32 { if c { return 1; } }"
                        + " ~ function 'f' must return a value of type 'i32' on every path",
                "fn f(c: bool) -> i32 { if c { 1 } else { return 2; } }"
                        + " ~ use 'return' to return a value from a function",
                "fn f() -> i32 { return; } ~ function 'f' returns a value of type 'i32', so 'return' needs one",
                "fn f() { return 1; } ~ function 'f' does not return a value, so 'return' cannot have one",
                "fn f(x: i32) { let x = 1; } ~ 'x' shadows a parameter",
                "fn f(x: i32) { if x > 0 { const x = 1; } } ~ 'x' shadows a parameter",
                "fn f(x: i32, x: f32) { } ~ 'x' is already defined in this scope",
                "fn print() { } ~ 'print' is a built-in name and cannot be redefined",
                "fn f() { } fn f() { } ~ 'f' is already defined in this scope",
                "fn f(x: i32) { } f(); ~ 'f' expects 1 argument but got 0",
                "fn f(x: i32) { } f(true); ~ expected a value of type 'i32', found 'bool'",
                "struct S { x: i32, fn m(self) { } } { let g = S { x: 1 }.m; } ~ 'm' is a function and must be called",
                "fn f() { } f = 1; ~ cannot assign to 'f' because it is a function",
                "fn f(x: i32) { x = 1; } ~ cannot assign to 'x' because it is a parameter",
                "fn f(x: vec) { } ~ unknown type 'vec'",
                "fn f() -> i32 { 1 + 1; return 1; } ~ expression result is unused",
                "fn f() -> i32 { return 1; 2 } ~ unreachable code;;expression result is unused"
            })
    void misusesOfFunctionsHaveTheirOwnDiagnostic(String source, String messages) {
        check(source);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly(messages.split(";;"));
    }

    @Test
    void topLevelConstantsAreFoldedBeforeAnyCodeAndEveryFunctionSeesThem() {
        var module = check("""
                fn f() -> i32 { return later; }
                const early = 2;
                print(early + f());
                const later = early * 10;
                """);

        assertThat(diagnostics).isEmpty();
        var function = module.functions().getFirst();
        var returned = (BoundStatement.Return) function.body().statements().getFirst();
        assertThat(returned.value())
                .isInstanceOfSatisfying(
                        BoundExpression.IntegerLiteral.class,
                        literal -> assertThat(literal.value()).isEqualTo(20));
        var print = (BoundExpression.Print)
                ((BoundStatement.ExpressionStatement) module.statements().get(1)).expression();
        var sum = (BoundExpression.Binary) print.argument();
        assertThat(sum.left())
                .isEqualTo(new BoundExpression.IntegerLiteral(2, sum.left().span()));
    }

    @Test
    void topLevelCodeCannotUseAConstantBeforeItsDeclarationEvenInABlock() {
        check("{\n    print(limit);\n}\nconst limit = 1;\n{\n    print(limit);\n}");

        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.message()).isEqualTo("'limit' is used before its declaration");
            assertThat(diagnostic.location().line()).isEqualTo(2);
        });
    }

    @Test
    void functionsSeeEveryModuleVariableWithTheTypeItsDeclarationFixes() {
        var module = check("fn half() -> f32 { return speed / 2.0; }\nvar speed = 3.0;\nprint(half());");

        assertThat(diagnostics).isEmpty();
        var returned = (BoundStatement.Return)
                module.functions().getFirst().body().statements().getFirst();
        var division = (BoundExpression.Binary) requireNonNull(returned.value());
        assertThat(division.left()).isInstanceOfSatisfying(BoundExpression.ModuleVariableRead.class, read -> {
            assertThat(read.variable().name()).isEqualTo("speed");
            assertThat(read.type()).isEqualTo(BuiltinType.F32);
        });
        var declaration =
                (BoundStatement.ModuleVariableDeclaration) module.statements().getFirst();
        assertThat(declaration.variable()).isSameAs(((BoundExpression.ModuleVariableRead) division.left()).variable());
    }

    @Test
    void aBlockAtTheTopLevelDeclaresLocalsNotModuleVariables() {
        var module = check("{ let local = 1; print(local); }");

        assertThat(diagnostics).isEmpty();
        var block = (BoundStatement.BlockStatement) module.statements().getFirst();
        assertThat(block.block().statements().getFirst()).isInstanceOf(BoundStatement.VariableDeclaration.class);
    }

    @Test
    void aCompoundAssignmentOfAModuleVariableIsBoundForLowering() {
        var module = check("var total = 1;\nfn add() { total += 2; }");

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions().getFirst().body().statements().getFirst())
                .isInstanceOf(BoundStatement.ModuleVariableCompoundAssignment.class);
    }

    /// Mutually recursive functions form one component of the call graph: a call of any of them uses every variable
    /// any of them uses, through however many calls.
    @Test
    void aCallIntoACycleOfFunctionsUsesEveryVariableTheCycleUses() {
        check("""
                fn first(n: i32) -> i32 { if n == 0 { return 0; } return second(n - 1); }
                fn second(n: i32) -> i32 { return third(n) + level; }
                fn third(n: i32) -> i32 { if n > 5 { print(name); } return first(n); }
                fn outside() -> i32 { return first(1); }
                print(outside());
                var name = "Ada";
                print(second(2));
                var level = 3;
                print(third(3));
                """);

        assertThat(diagnostics)
                .extracting(diagnostic -> diagnostic.location().line() + ": " + diagnostic.message())
                .containsExactly(
                        "5: 'name' is used before its initialiser runs (through the call of 'outside')",
                        "5: 'level' is used before its initialiser runs (through the call of 'outside')",
                        "7: 'level' is used before its initialiser runs (through the call of 'second')");
    }

    /// The call graph is searched with an explicit stack: a chain of calls far longer than the nesting limit does not
    /// overflow the compiler's stack.
    @Test
    void aLongChainOfCallsIsFollowedToTheVariableAtItsEnd() {
        var source = new StringBuilder();
        var chainLength = 20_000;
        for (var index = 0; index < chainLength; index++) {
            source.append("fn step")
                    .append(index)
                    .append("() { step")
                    .append(index + 1)
                    .append("(); }\n");
        }
        source.append("fn step").append(chainLength).append("() { print(score); }\n");
        source.append("step0();\nvar score = 1;\n");

        check(source.toString());

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("'score' is used before its initialiser runs (through the call of 'step0')");
    }

    /// A method is a function owned by its struct, whose first parameter is `self` of the struct's type; it is bound
    /// with the functions, at its struct's place in the source, and a call on a value passes the value as `self`.
    @Test
    void methodsAreFunctionsOwnedByTheirStruct() {
        var module = check("""
                fn first() { }
                struct Money {
                    cents: i32
                    fn plus(self, other: Money) -> Money { return Money { cents: self.cents + other.cents }; }
                    fn dollars(self) -> i32 { return self.cents / 100; }
                }
                fn last(m: Money) -> i32 { return m.dollars(); }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions())
                .extracting(function -> function.symbol().qualifiedName())
                .containsExactly("first", "Money.plus", "Money.dollars", "last");
        var plus = module.functions().get(1);
        var money = (StructType) plus.symbol().returnType();
        assertThat(plus.symbol().owner()).isSameAs(money.symbol());
        assertThat(plus.symbol().parameterTypes()).containsExactly(money, money);
        assertThat(plus.parameters()).extracting(LocalVariable::name).containsExactly("self", "other");
        assertThat(money.symbol().methods()).extracting(FunctionSymbol::name).containsExactly("plus", "dollars");
        assertThat(money.symbol().method("dollars"))
                .isSameAs(module.functions().get(2).symbol());
        assertThat(module.functions().getFirst().symbol().owner()).isNull();
        var returned = (BoundStatement.Return)
                module.functions().getLast().body().statements().getFirst();
        var call = (BoundExpression.Call) requireNonNull(returned.value());
        assertThat(call.function()).isSameAs(money.symbol().method("dollars"));
        assertThat(call.arguments()).singleElement().isInstanceOf(BoundExpression.LocalRead.class);
    }

    /// An operator definition is a function of its type, named for its operator and its index among the type's
    /// definitions (milestone 4 design 5, 7.10), bound in source order with the methods.
    @Test
    void operatorDefinitionsAreFunctionsOfTheirType() {
        var module = check("""
                struct Meters {
                    value: f32
                    operator *(self, factor: f32) -> Meters { return self; }
                    fn half(self) -> f32 { return self.value / 2.0; }
                    operator *(factor: f32, self) -> Meters { return self; }
                    operator -(self) -> Meters { return self; }
                    operator <(self, other: Meters) -> bool { return self.value < other.value; }
                }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions())
                .extracting(function -> function.symbol().name())
                .containsExactly(
                        "operator$multiply$0", "half", "operator$multiply$1", "operator$negate$2", "operator$less$3");
        assertThat(module.functions())
                .extracting(function -> function.symbol().qualifiedName())
                .containsExactly(
                        "Meters.operator *",
                        "Meters.half",
                        "Meters.operator *",
                        "Meters.operator -",
                        "Meters.operator <");
        var meters = (StructType) module.functions().getFirst().symbol().returnType();
        assertThat(meters.symbol().operators())
                .extracting(OperatorDefinition::operator)
                .containsExactly(
                        OverloadableOperator.MULTIPLY,
                        OverloadableOperator.MULTIPLY,
                        OverloadableOperator.NEGATE,
                        OverloadableOperator.LESS);
        assertThat(module.functions().get(2).symbol().parameterTypes()).containsExactly(BuiltinType.F32, meters);
        assertThat(meters.symbol().methods()).extracting(FunctionSymbol::name).containsExactly("half");
    }

    /// An operation on a struct calls the definition whose parameter types are the operands' types, in either
    /// operand's type; the derived comparisons call `<` with their operands swapped or the result negated.
    @Test
    void operationsResolveToTheDefinitionOfTheirOperandTypes() {
        var module = check("""
                struct Meters {
                    value: f32
                    operator *(self, factor: f32) -> Meters { return self; }
                    operator <(self, other: Meters) -> bool { return true; }
                }
                struct Ratio {
                    value: f32
                    operator *(meters: Meters, self) -> f32 { return self.value; }
                    operator -(self) -> Ratio { return self; }
                }
                fn f(m: Meters, r: Ratio) {
                    let scaled = m * 2.0;
                    let ratio = m * r;
                    let less = m < m;
                    let greater = m > m;
                    let atMost = m <= m;
                    let atLeast = m >= m;
                    let negated = -r;
                }
                """);

        assertThat(diagnostics).isEmpty();
        var symbols = module.functions().stream().map(BoundFunction::symbol).toList();
        var initializers = module.functions().getLast().body().statements().stream()
                .map(statement -> ((BoundStatement.VariableDeclaration) statement).initializer())
                .toList();
        var scaled = (BoundExpression.OperatorCall) initializers.get(0);
        assertThat(scaled.operator()).isSameAs(symbols.get(0));
        assertThat(scaled.type().displayName()).isEqualTo("Meters");
        var ratio = (BoundExpression.OperatorCall) initializers.get(1);
        assertThat(ratio.operator()).isSameAs(symbols.get(2));
        assertThat(ratio.type()).isEqualTo(BuiltinType.F32);
        assertThat(initializers.subList(2, 6))
                .extracting(
                        call -> ((BoundExpression.OperatorCall) call).swapped(),
                        call -> ((BoundExpression.OperatorCall) call).negated(),
                        BoundExpression::type)
                .containsExactly(
                        tuple(false, false, BuiltinType.BOOL),
                        tuple(true, false, BuiltinType.BOOL),
                        tuple(true, true, BuiltinType.BOOL),
                        tuple(false, true, BuiltinType.BOOL));
        var negated = (BoundExpression.UnaryOperatorCall) initializers.get(6);
        assertThat(negated.operator()).isSameAs(symbols.get(3));
    }

    /// `a op= b` with an operator definition is `a = a op b`.
    @Test
    void aCompoundAssignmentWithAnOperatorDefinitionStoresItsCall() {
        var module = check("""
                struct Money {
                    cents: i32
                    operator +(self, other: Money) -> Money { return other; }
                }
                fn f(m: Money) {
                    var total = m;
                    total += m;
                }
                """);

        assertThat(diagnostics).isEmpty();
        var assignment = (BoundStatement.Assignment)
                module.functions().getLast().body().statements().get(1);
        var call = (BoundExpression.OperatorCall) assignment.value();
        assertThat(call.operator()).isSameAs(module.functions().getFirst().symbol());
        assertThat(call.left())
                .isInstanceOfSatisfying(
                        BoundExpression.LocalRead.class,
                        read -> assertThat(read.variable()).isSameAs(assignment.variable()));
        assertThat(call.swapped()).isFalse();
    }

    /// Constants and defaults are folded on demand, so their order in the source does not matter, as long as
    /// top-level code uses a constant only after its declaration.
    @Test
    void constantsAndDefaultsFoldWhateverTheirOrder() {
        var module = check("""
                const total = Config {}.size + Config {}.origin.x;
                struct Config { size: i32 = base * 2, origin: Point = corner }
                struct Point { x: i32, y: i32 }
                const base = 4;
                const corner = Point { x: base, y: 1 };
                print(total);
                """);

        assertThat(diagnostics).isEmpty();
        var statement = (BoundStatement.ExpressionStatement) module.statements().getLast();
        var print = (BoundExpression.Print) statement.expression();
        assertThat(print.argument())
                .isEqualTo(
                        new BoundExpression.IntegerLiteral(12, print.argument().span()));
    }

    /// Types are declared before anything else, so a type may be named before its declaration, by a function or by
    /// another type's field.
    @Test
    void fieldTypesAreResolvedAndTypesAreInScopeBeforeTheirDeclaration() {
        var module = check("""
                fn draw(line: Line) { }
                struct Line { head: Point, tail: Point, label: string?, visible: bool }
                struct Point { x: f32, y: f32 }
                """);

        assertThat(diagnostics).isEmpty();
        var line = (StructType)
                module.functions().getFirst().symbol().parameterTypes().getFirst();
        assertThat(line.symbol().fields())
                .extracting(FieldSymbol::name, field -> field.type().displayName())
                .containsExactly(
                        tuple("head", "Point"),
                        tuple("tail", "Point"),
                        tuple("label", "string?"),
                        tuple("visible", "bool"));
        var point = (StructType) requireNonNull(line.symbol().field("head")).type();
        assertThat(point).isEqualTo(requireNonNull(line.symbol().field("tail")).type());
        assertThat(point.symbol().fields())
                .extracting(FieldSymbol::type)
                .containsExactly(BuiltinType.F32, BuiltinType.F32);
        assertThat(point.symbol().origin()).isEqualTo(new TypeOrigin.ModuleOrigin("test"));
    }

    @Test
    void aModuleTypeHidesADeclaredClassOfTheSameName() {
        var definitions = new EngineDefinitions.Builder();
        definitions.declareClass(TypeFixtures.HERO);
        var globals = new GlobalState(definitions.build()).scope();

        var module = check("struct Hero { name: string }\nfn greet(hero: Hero) { }", globals);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions().getFirst().symbol().parameterTypes().getFirst())
                .isInstanceOfSatisfying(
                        StructType.class, type -> assertThat(type.displayName()).isEqualTo("Hero"));
    }

    /// A type that cannot have a layout resolves to the error type, so that its uses report nothing more.
    @Test
    void theUsesOfAnErroneousTypeReportNothingMore() {
        var module = check("""
                struct Node { next: Node }
                struct Holder { node: Node }
                fn f(holder: Holder) { let x: i32 = holder; }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "'Node' contains itself through 'next' (Node); a struct or sum type cannot contain itself");
        assertThat(module.functions().getFirst().symbol().parameterTypes()).containsExactly(BuiltinType.ERROR);
    }

    /// Each cycle is reported once, on the struct declared first among those of the cycle, with its path from that
    /// struct; a struct that only leads into a cycle is not reported.
    @Test
    void eachCycleIsReportedOnceOnItsFirstDeclaredStruct() {
        check("""
                struct Entry { a: A }
                struct B { a: A, again: A }
                struct A { b: B, inner: A }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "'B' contains itself through 'a' (A), then 'b' (B); a struct or sum type cannot contain itself",
                        "'A' contains itself through 'inner' (A); a struct or sum type cannot contain itself");
    }

    @Test
    void aParameterTakesOneSlotPerScalarOfItsType() {
        var parameters = new StringJoiner(", ");
        for (var index = 0; index < 85; index++) {
            parameters.add("p" + index + ": Triple");
        }
        var declaration = "struct Triple { a: i32, b: f32, c: string? }\n";

        check(declaration + "fn atLimit(" + parameters + ") { }");
        assertThat(diagnostics).isEmpty();

        check(declaration + "fn overLimit(" + parameters + ", last: bool) { }");
        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("function 'overLimit' needs 256 parameter slots, the limit is 255");
    }

    /// A construction keeps its initialisers in written order, their evaluation order, then appends the defaults of
    /// the omitted fields in declaration order (milestone 4 design 1.2).
    @Test
    void aConstructionKeepsTheWrittenOrderAndAppendsTheDefaults() {
        var module = check("""
                struct Spawn { x: i32, count: i32 = 5, z: f32, label: string? = null }
                fn f() { let spawn = Spawn { z: 1.0, x: 2 }; }
                """);

        assertThat(diagnostics).isEmpty();
        var construction = (BoundExpression.StructConstruction) initializerOfFirstStatement(module);
        assertThat(construction.type().displayName()).isEqualTo("Spawn");
        assertThat(construction.values())
                .extracting(value -> value.field().name())
                .containsExactly("z", "x", "count", "label");
        assertThat(construction.values())
                .extracting(BoundFieldValue::value)
                .extracting(CheckerTest::literalValue)
                .containsExactly(1.0f, 2, 5, null);
    }

    /// A default is folded, and may use a constant declared after it (milestone 4 design 1.8).
    @Test
    void aDefaultIsFoldedAndMayUseALaterConstant() {
        var module = check("""
                fn f(spawn: Spawn) { }
                struct Spawn { count: i32 = base * 2, name: string = "n${base}" }
                const base = 4;
                """);

        assertThat(diagnostics).isEmpty();
        var spawn = (StructType)
                module.functions().getFirst().symbol().parameterTypes().getFirst();
        assertThat(spawn.symbol().fields())
                .extracting(FieldSymbol::defaultValue)
                .extracting(CheckerTest::literalValue)
                .containsExactly(8, "n4");
    }

    /// A default of a struct type folds into a struct constant, with the defaults of the struct it builds, even when
    /// that struct is declared later.
    @Test
    void aStructTypedDefaultIsAStructConstant() {
        var module = check("""
                struct Holder { inner: Inner = Inner {} }
                struct Inner { x: i32 = 1 }
                fn f(holder: Holder) { }
                """);

        assertThat(diagnostics).isEmpty();
        var holder = (StructType)
                module.functions().getFirst().symbol().parameterTypes().getFirst();
        var inner = requireNonNull(holder.symbol().field("inner"));
        assertThat(inner.defaultValue())
                .isInstanceOfSatisfying(
                        BoundExpression.CompoundConstant.class,
                        constant -> assertThat(constant.scalars()).containsExactly(1));
    }

    /// A construction in a constant's initialiser folds with the defaults it uses, which are folded first.
    @Test
    void aConstructionInAConstantFoldsWithItsDefaults() {
        var module = check("""
                struct Point { x: i32 = 1 }
                const c = Point {}.x;
                print(c);
                """);

        assertThat(diagnostics).isEmpty();
        var statement = (BoundStatement.ExpressionStatement) module.statements().getLast();
        var print = (BoundExpression.Print) statement.expression();
        assertThat(print.argument())
                .isEqualTo(
                        new BoundExpression.IntegerLiteral(1, print.argument().span()));
    }

    @Test
    void fieldReadsNestAtAnyDepth() {
        var module = check("""
                struct Point { x: f32, y: f32 }
                struct Body { position: Point, mass: f32 }
                fn f(body: Body) -> f32 { return body.position.x; }
                """);

        assertThat(diagnostics).isEmpty();
        var returned = (BoundStatement.Return)
                module.functions().getFirst().body().statements().getFirst();
        var outer = (BoundExpression.FieldRead) requireNonNull(returned.value());
        assertThat(outer.field().name()).isEqualTo("x");
        assertThat(outer.type()).isEqualTo(BuiltinType.F32);
        var inner = (BoundExpression.FieldRead) outer.target();
        assertThat(inner.field().name()).isEqualTo("position");
        assertThat(inner.target()).isInstanceOf(BoundExpression.LocalRead.class);
    }

    /// A field store keeps the variable at its root and the path of fields; a compound assignment stores the
    /// operation on the field's value (milestone 4 design 1.4).
    @Test
    void aFieldStoreHasARootVariableAndAPath() {
        var module = check("""
                struct Point { x: f32, y: f32 }
                struct Body { position: Point, mass: f32 }
                var world = Body { position: Point { x: 0.0, y: 0.0 }, mass: 1.0 };
                fn f() {
                    var body = world;
                    body.position.x += 1.0;
                    world.mass = 2.0;
                }
                """);

        assertThat(diagnostics).isEmpty();
        var statements = module.functions().getFirst().body().statements();
        var local = (BoundStatement.FieldStore) statements.get(1);
        assertThat(local.place().root())
                .isInstanceOfSatisfying(
                        FieldPlace.PlaceRoot.LocalRoot.class,
                        root -> assertThat(root.variable().name()).isEqualTo("body"));
        assertThat(local.place().path()).extracting(FieldSymbol::name).containsExactly("position", "x");
        var operation = (BoundExpression.Binary) local.value();
        assertThat(operation.operator()).isEqualTo(BoundBinaryOperator.F32_ADD);
        assertThat(operation.left()).isInstanceOf(BoundExpression.FieldRead.class);
        var moduleVariable = (BoundStatement.FieldStore) statements.get(2);
        assertThat(moduleVariable.place().root())
                .isInstanceOfSatisfying(
                        FieldPlace.PlaceRoot.ModuleVariableRoot.class,
                        root -> assertThat(root.variable().name()).isEqualTo("world"));
        assertThat(moduleVariable.place().path()).extracting(FieldSymbol::name).containsExactly("mass");
        assertThat(moduleVariable.value()).isInstanceOf(BoundExpression.FloatLiteral.class);
    }

    @Test
    void equalityOfTwoStructValuesComparesThem() {
        var module = check("""
                struct Point { x: f32, y: f32 }
                fn f(a: Point, b: Point) -> bool { return a == b && a != b; }
                """);

        assertThat(diagnostics).isEmpty();
        var returned = (BoundStatement.Return)
                module.functions().getFirst().body().statements().getFirst();
        var both = (BoundExpression.Binary) requireNonNull(returned.value());
        assertThat(both.left())
                .isInstanceOfSatisfying(
                        BoundExpression.CompoundEquality.class,
                        equality -> assertThat(equality.negated()).isFalse());
        assertThat(both.right())
                .isInstanceOfSatisfying(
                        BoundExpression.CompoundEquality.class,
                        equality -> assertThat(equality.negated()).isTrue());
    }

    @Test
    void structsOfDifferentTypesCannotBeCompared() {
        check("""
                struct Point { x: f32 }
                struct Size { x: f32 }
                fn f(a: Point, b: Size) -> bool { return a == b; }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("operator '==' cannot be applied to 'Point' and 'Size'");
    }

    /// The initialisers of a construction whose path names no struct are still bound, for their own errors.
    @Test
    void aConstructionOfAnUnknownTypeStillBindsItsValues() {
        check("""
                fn f() { let p = Pont { x: missing }; let q = i32 { }; }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "unknown type 'Pont'",
                        "unknown name 'missing'",
                        "'i32' cannot be constructed: it is not a struct");
    }

    @Test
    void theFieldsOfAModuleLetCannotBeAssigned() {
        check("""
                struct Point { x: i32 }
                let origin = Point { x: 1 };
                fn f() { origin.x = 2; }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("cannot assign to 'origin.x' because 'origin' is a 'let' variable");
    }

    /// Storing into a field of a module variable uses the variable, so a call that does so before its initialiser
    /// runs is reported (design 2.2).
    @Test
    void aFieldStoreInAModuleVariableIsAUseOfIt() {
        check("""
                struct Point { x: i32 }
                fn reset() { origin.x = 0; }
                reset();
                var origin = Point { x: 1 };
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly("'origin' is used before its initialiser runs (through the call of 'reset')");
    }

    /// A block without a trailing value whose end cannot be reached has the type `never`; a placeholder value keeps
    /// its own type (milestone 4 design 3.5).
    @Test
    void aBlockThatCannotCompleteWithoutAValueHasTheTypeNever() {
        var module = check("""
                fn f(c: bool) -> i32 {
                    let a = { return 1; };
                    let b = { return 2; 3 };
                }
                """);

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("W0002");
        assertThat(module.functions().getFirst().body().statements())
                .extracting(statement -> ((BoundStatement.VariableDeclaration) statement)
                        .variable()
                        .type())
                .containsExactly(NeverType.NEVER, BuiltinType.I32);
    }

    /// An `if` ignores its branches of type `never`, and has that type only when all of them have it.
    @Test
    void anIfTakesTheTypeOfItsBranchesThatComplete() {
        var module = check("""
                fn f(c: bool) -> i32 {
                    let a = if c { 1 } else { return 0; };
                    let b = if c { return 1; } else { "b" };
                    let d = if c { return 1; } else { return 2; };
                }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.functions().getFirst().body().statements())
                .extracting(statement -> ((BoundStatement.VariableDeclaration) statement)
                        .variable()
                        .type())
                .containsExactly(BuiltinType.I32, BuiltinType.STRING, NeverType.NEVER);
    }

    /// A script `Result` is an ordinary value, which can be stored, passed on and returned.
    @Test
    void aScriptResultCanBePassedOn() {
        check("""
                fn inner(r: Result<i32, string>) -> Result<i32, string> { return r; }
                fn outer(r: Result<i32, string>) -> Result<i32, string> {
                    let kept = inner(r);
                    return inner(kept);
                }
                """);

        assertThat(diagnostics).isEmpty();
    }

    @Test
    void someTakesTheTypeOfItsValue() {
        var module = check("let a = Some(1);\nlet b = Some();\nlet c = Some(Some(\"x\"));");

        assertThat(diagnostics).isEmpty();
        assertThat(module.statements())
                .extracting(statement -> ((BoundStatement.ModuleVariableDeclaration) statement)
                        .variable()
                        .type()
                        .displayName())
                .containsExactly("Option<i32>", "Option<()>", "Option<Option<string>>");
    }

    /// `None`, `Ok` and `Err` take their type from every position that expects one (milestone 4 design 3.4): a
    /// written type, an argument of a script function, a method or a variant, a field of a construction, a
    /// `return`, an assignment, a constant, a field's default, the other operand of `==`, the branches of an `if`,
    /// the value of a block, and the argument of `Some`, `Ok` and `Err`.
    @Test
    void builtInVariantsTakeTheirTypeFromEveryPositionThatExpectsOne() {
        var module = check("""
                struct Holder {
                    value: Option<i32> = None
                    fn take(self, other: Option<string>) -> bool { return true; }
                }
                enum Wrapped { One(Result<i32, string>) }
                const NOTHING: Option<bool> = None;
                fn take(r: Result<f32, bool>) -> bool { return true; }
                fn give() -> Result<(), i32> { return Err(1); }
                fn f(c: bool) {
                    var a: Option<i32> = None;
                    a = None;
                    let b = take(Ok(1.0));
                    let d = Holder { value: None };
                    let e = d.take(None);
                    let g = Wrapped.One(Err("no"));
                    let h = a == None;
                    let i: Result<i32, string> = if c { Ok(1) } else { { Err("x") } };
                    let j: Result<Option<string>, ()> = Ok(None);
                    keep(i, j);
                }
                fn keep(i: Result<i32, string>, j: Result<Option<string>, ()>) {}
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(builtInVariantTypes(module))
                .containsExactly(
                        "Result<(), i32>",
                        "Option<i32>",
                        "Option<i32>",
                        "Result<f32, bool>",
                        "Option<i32>",
                        "Option<string>",
                        "Result<i32, string>",
                        "Option<i32>",
                        "Result<i32, string>",
                        "Result<i32, string>",
                        "Result<Option<string>, ()>",
                        "Option<string>");
    }

    /// An `if` without an expected type gives its branches the type of the first one that has a type of its own;
    /// `==` gives an operand the type of the other one, whichever side needs it.
    @Test
    void anIfOrAnEqualityWithoutAnExpectedTypeTakesItFromAnotherBranchOrOperand() {
        var module = check("""
                fn f(c: bool) {
                    let a = if c { None } else if c { Some(1) } else { None };
                    let b = None == Some("x");
                }
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(builtInVariantTypes(module))
                .containsExactly("Option<i32>", "Option<i32>", "Option<i32>", "Option<string>", "Option<string>");
    }

    /// Without an expected type, or with one that is neither an `Option` nor a `Result`, `None`, `Ok` and `Err`
    /// cannot be inferred (E0262), and an operand of arithmetic has none; `Ok()` holds `()` (E0210).
    @Test
    void builtInVariantsWithoutAnExpectedTypeCannotBeInferred() {
        check("""
                fn f(c: bool) {
                    let a = if c { None } else { None };
                    let b: i32 = None;
                    let d: Option<i32> = Ok(1);
                    let e = 1 + None;
                    let g: Result<i32, string> = Ok();
                    let h: Unknown = Err(1);
                }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple(
                                "E0262",
                                "the type of 'None' cannot be inferred here; store it in a typed variable first"),
                        tuple(
                                "E0262",
                                "the type of 'None' cannot be inferred here; store it in a typed variable first"),
                        tuple(
                                "E0262",
                                "the type of 'None' cannot be inferred here; store it in a typed variable first"),
                        tuple("E0262", "the type of 'Ok' cannot be inferred here; store it in a typed variable first"),
                        tuple(
                                "E0262",
                                "the type of 'None' cannot be inferred here; store it in a typed variable first"),
                        tuple("E0210", "expected a value of type 'i32', found '()'"),
                        tuple("E0229", "unknown type 'Unknown'"),
                        tuple("W0006", "'g' holds a Result that is never read; its error is ignored"));
    }

    /// An `Option` written or inferred in code holds its payload's scalars and a tag, at most 127 in all (milestone 4
    /// design 1.7): a payload of 126 scalars fits, one of 127 does not.
    @ParameterizedTest
    @CsvSource({"126, ''", "127, E0258"})
    void anOptionFitsTheScalarLimitUpToAPayloadOf126Scalars(int payloadScalars, String expectedCode) {
        var fields = new StringJoiner(", ");
        var values = new StringJoiner(", ");
        for (var index = 0; index < payloadScalars; index++) {
            fields.add("f" + index + ": i32");
            values.add("f" + index + ": 0");
        }
        check("struct Wide { " + fields + " }\n"
                + "let written: Option<Wide> = None;\n"
                + "let inferred = Some(Wide { " + values + " });\n");

        var expectedCodes = expectedCode.isEmpty() ? List.<String>of() : List.of(expectedCode, expectedCode);
        assertThat(diagnostics).extracting(Diagnostic::code).isEqualTo(expectedCodes);
    }

    /// Returns the types of the constructions of built-in variants in `module`, its functions (methods included) in
    /// source order, then its top-level statements, each in tree order.
    private static List<String> builtInVariantTypes(BoundModule module) {
        var types = new ArrayList<String>();
        var walker = new BoundTreeWalker(_ -> {}, expression -> {
            if (expression instanceof BoundExpression.VariantConstruction construction
                    && !(construction.type() instanceof SumType)) {
                types.add(construction.type().displayName());
            }
        });
        for (var function : module.functions()) {
            function.body().statements().forEach(walker::walk);
        }
        module.statements().forEach(walker::walk);
        return types;
    }

    /// Returns the value of a literal: `null` for the `null` literal.
    private static @Nullable Object literalValue(@Nullable BoundExpression literal) {
        return switch (requireNonNull(literal)) {
            case BoundExpression.IntegerLiteral integer -> integer.value();
            case BoundExpression.FloatLiteral floatingPoint -> floatingPoint.value();
            case BoundExpression.StringLiteral string -> string.value();
            case BoundExpression.NullLiteral _ -> null;
            default -> throw new IllegalArgumentException("not a literal: " + literal);
        };
    }

    private static BoundExpression initializerOfFirstStatement(BoundModule module) {
        var declaration = (BoundStatement.VariableDeclaration)
                module.functions().getFirst().body().statements().getFirst();
        return declaration.initializer();
    }

    /// The dependencies are the global definitions the module resolved, each once, in the order of their first use,
    /// with the signature the checker saw (design 4.2); a name that resolves to the module's own declaration, or a
    /// namespace on the way to a definition, is not one.
    @Test
    void theDependenciesAreTheResolvedGlobalsInOrderOfFirstUse() {
        var globals = new GlobalState();
        globals.defineVariable("gold", BuiltinType.I32, false, 1);
        globals.defineVariable("character.current.level", BuiltinType.I32, true, 1);
        globals.defineConstant("bonus", BuiltinType.F32, 0.5f);
        globals.defineConstant("unused", BuiltinType.BOOL, true);
        globals.defineVariable("hidden", BuiltinType.STRING, false, "");

        var module = check("""
                fn f() -> f32 { return bonus * 2.0; }
                var hidden = character.current.level;
                gold += hidden + character.current.level;
                print(f() + bonus);
                """, globals.scope());

        assertThat(diagnostics).isEmpty();
        assertThat(module.dependencies())
                .containsExactly(
                        new Dependency("bonus", new ConstantSignature(BuiltinType.F32, 0.5f)),
                        new Dependency("character.current.level", new VariableSignature(BuiltinType.I32, true)),
                        new Dependency("gold", new VariableSignature(BuiltinType.I32, false)));
    }

    /// `if let` accepts every pattern (milestone 4 design 4.5); one that cannot match the scrutinee is reported once,
    /// on the pattern.
    @ParameterizedTest
    @CsvSource({
        "1, E0210",
        "a.b, E0229",
        "Some(y), E0210",
        "Ok(y) | Err(y), E0210",
        "'Point { y, .. }', E0229",
        "Hero hero, E0229",
        "Ok(1), E0210",
        "Ok(), E0210",
        "'Ok(a, b)', E0210"
    })
    void anIfLetPatternThatCannotMatchItsScrutineeIsReportedOnce(String pattern, String code) {
        check("let x: string? = \"a\";\nif let " + pattern + " = x { }");

        assertThat(diagnostics).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo(code);
            assertThat(diagnostic.location().line()).isEqualTo(2);
            assertThat(diagnostic.location().column()).isEqualTo(8);
        });
    }

    @Test
    void thePatternOfAnIfLetOverAnErroneousScrutineeReportsNothing() {
        check("if let 1 = missing { }");

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple("E0201", "unknown name 'missing'"));
    }

    /// `if let Ok(x) = r` is a pattern match, over a stored `Result` as over a mapped call, whose `Ok` matches the
    /// call's outcome; a name over a nullable value matches only a non-null value, which it binds without `?`
    /// (milestone 4 design 4.3).
    @Test
    void anIfLetKeepsMilestoneThreesFormsByMeaning() {
        var module = check("""
                fn f(lookup: Lookup, stored: Result<i32, string>, box: Box?) {
                    if let Ok(x) = stored { }
                    if let Ok(found) = lookup.find(1) { }
                    if let b = box { }
                }
                """, MemberFixtures.mappingScope());

        assertThat(diagnostics).isEmpty();
        var conditions = module.functions().getFirst().body().statements().stream()
                .map(statement -> (BoundCondition.PatternMatch)
                        ((BoundStatement.If) statement).arms().getFirst().condition())
                .toList();
        var okPattern = (BoundPattern.Variant) conditions.getFirst().pattern();
        assertThat(okPattern.type()).isEqualTo(new ResultType(BuiltinType.I32, BuiltinType.STRING));
        assertThat(okPattern.tag()).isEqualTo(BuiltinVariants.OK_TAG);
        assertThat(conditions.getFirst().bindings()).singleElement().satisfies(binding -> {
            assertThat(binding.name()).isEqualTo("x");
            assertThat(binding.type()).isEqualTo(BuiltinType.I32);
        });
        var outcome = (BoundPattern.Variant) conditions.get(1).pattern();
        assertThat(outcome.type()).isEqualTo(conditions.get(1).head().type());
        assertThat(outcome.tag()).isEqualTo(BuiltinVariants.OK_TAG);
        assertThat(conditions.get(1).bindings())
                .singleElement()
                .extracting(LocalVariable::name)
                .isEqualTo("found");
        var nonNull = (BoundPattern.Binding) conditions.get(2).pattern();
        assertThat(nonNull.nonNull()).isTrue();
        assertThat(nonNull.local().type())
                .isEqualTo(NullableType.nonNullBase(conditions.get(2).head().type()));
    }

    /// The variables an `if let` pattern binds are in scope in its arm's block only.
    @Test
    void theBindingsOfAnIfLetPatternAreInScopeInItsBlockOnly() {
        check("""
                struct Point { x: i32, y: i32 }
                fn f(o: Option<Point>) -> i32 {
                    if let Some(Point { x, y }) = o {
                        return x + y;
                    }
                    return x;
                }
                """);

        assertThat(diagnostics).extracting(Diagnostic::message).containsExactly("unknown name 'x'");
    }

    /// Every `match` and `if let` of the module gets a result of the pattern analysis, in source order, whether it
    /// lies in a function or at the top level (milestone 4 design 4.6).
    @Test
    void thePatternResultsFollowTheSourceOrder() {
        var module = check("""
                let before = match 1 { 0 => "zero", _ => "other" };
                fn f(o: Option<i32>, n: Entity?) -> i32 {
                    if let Some(x) = o { return x; }
                    if let entity = n { return 1; }
                    return match o { Some(x) => x, None => 0 };
                }
                let after = match 2 { _ => 3 };
                """, TypeFixtures.scopeDeclaring(TypeFixtures.NAMED, TypeFixtures.ENTITY));

        assertThat(diagnostics).isEmpty();
        var results = module.patterns();
        assertThat(results.nodes())
                .extracting(node -> node.getClass().getSimpleName())
                .containsExactly("MatchValue", "PatternMatch", "PatternMatch", "MatchValue", "MatchValue");
        assertThat(results.nodes())
                .allSatisfy(node ->
                        assertThat(requireNonNull(results.get(node)).checked()).isTrue());
    }

    /// The patterns are analysed even when the module has other errors.
    @Test
    void thePatternsOfAModuleWithATypeErrorAreAnalysed() {
        check("""
                let wrong: i32 = "a";
                fn f(b: bool) -> i32 { return match b { true => 1 }; }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple("E0210", "expected a value of type 'i32', found 'string'"),
                        tuple("E0269", "this 'match' does not cover every value: missing case 'false'"));
    }

    /// The statement rule (milestone 4 design 3.3) holds in every position whose value is discarded: only a call, a
    /// block, an `if` or a `match` may stand there (E0206), and a call of a `Result` is not discarded (E0248).
    @ParameterizedTest
    @CsvSource(
            delimiterString = " ~ ",
            value = {
                "1 + 2; ~ E0206",
                "{ 1 + 2 } ~ E0206",
                "if true { 1 } ~ E0206",
                "if true { print(1) } else { 2 } ~ E0206",
                "match true { true => 1, false => print(2) } ~ E0206",
                "match true { true => { 1 }, false => {} } ~ E0206",
                "match 1 { 1 => match true { _ => 2 }, _ => {} } ~ E0206",
                "Some(1); ~ E0206",
                "load(); ~ E0248",
                "(load()); ~ E0248",
                "{ load() } ~ E0248",
                "if true { load() } ~ E0248",
                "if true { print(1) } else { load() } ~ E0248",
                "match 1 { 1 => load(), _ => {} } ~ E0248",
                "match 1 { 1 => { load() }, _ => {} } ~ E0248",
                "match 1 { 1 => if true { load() }, _ => {} } ~ E0248"
            })
    void theStatementRuleHoldsInEveryDiscardedPosition(String statement, String code) {
        check("fn load() -> Result<i32, string> { return Ok(1); }\n" + statement);

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly(code);
    }

    @Test
    void aDiscardedResultNamesTheCalleeAndWhatItCanFailWith() {
        check("""
                struct Save {
                    slot: i32
                    fn load(self) -> Result<i32, Option<string>> { return Ok(self.slot); }
                }
                fn store() -> Result<(), string> { return Ok(); }
                store();
                Save { slot: 1 }.load();
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::message)
                .containsExactly(
                        "the result of 'store' is discarded; it can fail with 'string'",
                        "the result of 'load' is discarded; it can fail with 'Option<string>'");
    }

    @Test
    void aCallWhoseValueOnlyContainsAResultMayBeDiscarded() {
        check("""
                struct Attempt { outcome: Result<i32, string> }
                fn attempt() -> Attempt { return Attempt { outcome: Ok(1) }; }
                fn maybe() -> Option<Result<i32, string>> { return None; }
                attempt();
                maybe();
                """);

        assertThat(diagnostics).isEmpty();
    }

    /// A syntax error in a returned value is the only error: the broken `return` still ends its path, so the
    /// function is not also reported as missing a value (E0222).
    @Test
    void aBrokenReturnStillEndsItsPath() {
        check("""
                fn sum(x: i32) -> i32 { return x +; }
                fn pick(x: i32) -> i32 { return match x { 1 + 1 => 1, _ => 4 }; }
                """);

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0101", "E0102");
    }

    /// At the end of a function that returns a value, a discarded `Result` is one mistake: a missing `return`
    /// (E0223) when the end can be reached, else the discarded result itself.
    @Test
    void aResultDiscardedAtTheEndOfAFunctionReturningAValueIsReportedOnce() {
        check("""
                fn load() -> Result<i32, string> { return Ok(1); }
                fn reload() -> Result<i32, string> { load() }
                fn never() -> Result<i32, string> {
                    return load();
                    load()
                }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple("E0223", "use 'return' to return a value from a function"),
                        tuple("W0002", "unreachable code"),
                        tuple("E0248", "the result of 'load' is discarded; it can fail with 'string'"));
    }

    @Test
    void letUnderscoreDiscardsAnyValue() {
        var module = check("""
                fn load() -> Result<i32, string> { return Ok(1); }
                let _ = load();
                let _ = 1 + 2;
                let _ = Some(1);
                """);

        assertThat(diagnostics).isEmpty();
        assertThat(module.statements())
                .extracting(statement -> statement.getClass().getSimpleName())
                .containsExactly("Discard", "Discard", "Discard");
    }

    @Test
    void letUnderscoreNeedsAValueAndTakesNoType() {
        check("""
                let _ = print(1);
                let _: i32 = 1;
                var _ = 1;
                """);

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("E0102", "E0102", "E0213");
    }

    /// `Array<T>` and `List<T>` are written wherever a type is (milestone 5 design 1.1), of any element type a local
    /// can hold, collections and the types that hold them included.
    @Test
    void collectionTypesResolveWithTheirElementTypes() {
        var module = check("""
                fn spawn(enemies: List<Enemy>, grid: Array<Array<i32>>, maybe: Option<Array<string?>>) -> List<f32> {
                    let none: Option<List<Enemy>> = None;
                    return spawn(enemies, grid, maybe);
                }
                struct Enemy { name: string, path: List<vec2>, squad: Squad }
                enum Squad { Alone, Members(List<Enemy>) }
                """);

        assertThat(diagnostics).isEmpty();
        var spawn = module.functions().getFirst().symbol();
        assertThat(spawn.parameterTypes())
                .extracting(Type::displayName)
                .containsExactly("List<Enemy>", "Array<Array<i32>>", "Option<Array<string?>>");
        assertThat(spawn.returnType()).isEqualTo(new ListType(BuiltinType.F32));
        var enemies = (ListType) spawn.parameterTypes().getFirst();
        var enemy = (StructType) enemies.elementType();
        assertThat(requireNonNull(enemy.symbol().field("path")).type())
                .isEqualTo(new ListType(new StructType(BuiltinStructs.VEC2)));
    }

    /// `Array` and `List` take exactly one type argument, never `()`; `Map` is not supported yet.
    @Test
    void collectionTypesTakeOneTypeArgumentThatALocalCanHold() {
        check("""
                fn a(x: List) {}
                fn b(x: Array<i32, i32>) {}
                fn c(x: List<()>) {}
                fn d(x: Map<string>) {}
                fn e(x: List<i32>?) {}
                fn f(x: Option<()>, y: Result<(), List<()>>) {}
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple("E0277", "'List' takes one type argument, found 0"),
                        tuple("E0277", "'Array' takes one type argument, found 2"),
                        tuple("E0280", "'()' can only be a type argument of 'Option' or 'Result'"),
                        tuple("E0277", "'Map' takes two type arguments, found 1"),
                        tuple("E0253", "only Java class types and 'string' can be nullable"),
                        tuple("E0280", "'()' can only be a type argument of 'Option' or 'Result'"));
    }

    /// A cycle through a collection is recursive data, not an error (milestone 5 design 1.1); a cycle of values held
    /// by value next to it still is, and a type holding such a type through a collection is erroneous silently.
    @Test
    void onlyCyclesOfValuesHeldByValueAreErrors() {
        check("""
                struct Node { value: i32, children: List<Node> }
                struct Forest { trees: Array<Tree> }
                struct Tree { root: Node, forest: Option<Forest> }
                struct Loop { other: Other, all: List<Loop> }
                struct Other { back: Loop }
                struct Holder { loops: List<Loop> }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple(
                        "E0257",
                        "'Loop' contains itself through 'other' (Other), then 'back' (Loop); a struct or sum type"
                                + " cannot contain itself"));
    }

    /// A `let` or `var` local of a `Result` type that nothing reads is W0006; assigning it is not reading it, a read
    /// in unreachable code is, and a module variable, a parameter or a pattern binding is not such a local.
    @Test
    void anUnreadResultLocalIsReportedOnItsName() {
        check("""
                fn load() -> Result<i32, string> { return Ok(1); }
                let atTop = load();
                fn f(parameter: Result<i32, string>, nested: Option<Result<i32, string>>) {
                    let unread = load();
                    var assigned = load();
                    assigned = load();
                    let read = load();
                    print(read == Ok(1));
                    if let Some(inner) = nested { }
                    let notAResult = 1;
                }
                fn g() -> i32 {
                    let readLate = load();
                    return 1;
                    print(readLate == Ok(1));
                }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple("W0002", "unreachable code"),
                        tuple("W0006", "'unread' holds a Result that is never read; its error is ignored"),
                        tuple("W0006", "'assigned' holds a Result that is never read; its error is ignored"));
    }

    @Test
    void aLoopOverACollectionBindsItsIndexAndElement() {
        var module = check("fn f(xs: Array<f32>) { for i, x in xs { print(f32(i) + x); } for _, x in xs { } }");

        assertThat(diagnostics).isEmpty();
        var loop = (BoundStatement.CollectionFor)
                module.functions().getFirst().body().statements().getFirst();
        assertThat(requireNonNull(loop.index()).type()).isEqualTo(BuiltinType.I32);
        assertThat(requireNonNull(loop.element()).type()).isEqualTo(BuiltinType.F32);
        var second = (BoundStatement.CollectionFor)
                module.functions().getFirst().body().statements().get(1);
        assertThat(second.index()).isNull();
    }

    @Test
    void aRangeHasOneLoopVariable() {
        check("for i, j in 0..3 { print(j); }");

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple("E0287", "a range has one loop variable"));
    }

    /// W0007's path comparison (milestone 5 design 3.1 rule 7): a change of the loop's place, of a place on its path
    /// or inside it is reported; another field, an index that may differ, or another variable is not.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "for e in xs { xs.add(e); }                     | xs",
                "for e in xs { xs = [e]; }                      | xs",
                "for e in xs { xs[0] = e; }                     | xs[0]",
                "for e in xs { xs[0] += e; }                    | xs[0]",
                "for e in xs { ys.add(e); }                     | ''",
                "for e in grid[0] { grid[0].add(e); }           | grid[0]",
                "for e in grid[0] { grid[1].add(e); }           | ''",
                "for e in grid[0] { grid = []; }                | grid",
                "for e in grid[0] { grid[0][1] = e; }           | grid[0][1]",
                "for e in grid[k] { grid[k].add(e); }           | grid[k]",
                "for e in grid[j] { grid[j].add(e); }           | ''",
                "for e in grid[j] { grid[0].add(e); }           | ''",
                "for e in bag.items { bag.items.add(e); }       | bag.items",
                "for e in bag.items { bag.n = e; }              | ''",
                "for e in bag.items { bag = Bag { items: [], n: 0 }; } | bag",
                "for e in bags[0].items { bags[0].n = e; }      | ''",
                "for e in bags[0].items { bags.removeLast(); }  | bags",
                "for e in shared { shared.add(e); }             | shared",
                "for e in shared { if e > 0 { shared[0] = e; } } | shared[0]",
                "for e in xs { for f in xs { xs.add(f); } }     | xs",
                "for e in xs { for var f in xs { f += e; } }    | xs",
                "for e in grid[0] { for var f in grid { f = []; } } | grid",
                "for e in xs { for var f in ys { f += e; } }    | ''",
            })
    void aChangeOfTheIteratedPlaceIsW0007(String loop, String changed) {
        check("""
                struct Bag { items: List<i32>, n: i32 }
                var shared = [1];
                fn f(k: i32) {
                    var xs = [1];
                    var ys = [1];
                    var grid = [[1], [2]];
                    var bag = Bag { items: [1], n: 0 };
                    var bags = [bag];
                    var j = 0;
                    %s
                }
                """.formatted(loop));

        var warnings = diagnostics.stream()
                .filter(diagnostic -> diagnostic.code().equals("W0007"))
                .map(Diagnostic::message)
                .toList();
        if (changed.isEmpty()) {
            assertThat(diagnostics).isEmpty();
        } else {
            var iterated = loop.substring("for e in ".length(), loop.indexOf(" {"));
            assertThat(warnings)
                    .containsExactly("the loop iterates the value '" + iterated + "' had when it began, and its body "
                            + "changes '" + changed + "': write 'for var' to change elements in place");
        }
    }

    @Test
    void varGoesBeforeTheElementOfALoopOverACollectionOnly() {
        check("""
                fn f() {
                    var xs = [1];
                    for var i in 0..3 { }
                    for var i, e in xs { }
                    for i, var e in xs { e += i; }
                }
                """);

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(
                        tuple("E0287", "a range's variable cannot be 'var'"),
                        tuple("E0287", "'var' applies to the element: write 'for i, var e in c'"));
    }

    @Test
    void aForVarOverACallsValueIsE0284() {
        check("fn make() -> List<i32> { return [1]; }\nfn f() { for var e in make() { e += 1; } }");

        assertThat(diagnostics)
                .extracting(Diagnostic::code, Diagnostic::message)
                .containsExactly(tuple(
                        "E0284",
                        "'for var' changes the elements it iterates, so it needs a variable or field that can be "
                                + "assigned"));
    }

    /// A `for var` needs a place that can be changed (milestone 5 design 1.5): not a `let`, a parameter or a loop
    /// variable (E0216); an alias is one, as a `var` is.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "for var e in fixed { }             | E0216 | cannot change 'fixed' because it is a 'let' variable",
                "for var e in rows { }              | E0216 | cannot change 'rows' because it is a parameter",
                "for row in grid { for var e in row { } } | E0216 | cannot change 'row' because it is a loop variable",
                "for var row in grid { for var e in row { e += 1; } } | '' | ''",
            })
    void aForVarNeedsAChangeablePlace(String loop, String code, String message) {
        check("""
                fn make() -> List<i32> { return [1]; }
                fn f(rows: List<i32>) {
                    let fixed = [1];
                    var grid = [[1]];
                    %s
                }
                """.formatted(loop));

        if (code.isEmpty()) {
            assertThat(diagnostics).isEmpty();
        } else {
            assertThat(diagnostics)
                    .extracting(Diagnostic::code, Diagnostic::message)
                    .containsExactly(tuple(code, message));
        }
    }

    /// E0285's path comparison (milestone 5 design 3.1 rule 7): in the body of a `for var`, a changing method or an
    /// assignment whose target is the loop's place or on its path is reported; a write of an element, a target
    /// inside the place, an index that may differ, or another variable is not.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "for var e in xs { xs.add(e); }                 | change the length of | xs",
                "for var e in xs { xs = [e]; }                  | assign               | xs",
                "for var e in xs { xs[0] = e; }                 | ''                   | ''",
                "for var e in xs { ys.add(e); }                 | ''                   | ''",
                "for var e in grid[0] { grid[0].add(e); }       | change the length of | grid[0]",
                "for var e in grid[0] { grid[1].add(e); }       | ''                   | ''",
                "for var e in grid[0] { grid.removeLast(); }    | change the length of | grid",
                "for var e in grid[0] { grid[0] = [e]; }        | assign               | grid[0]",
                "for var e in grid[k] { grid[k] = [e]; }        | assign               | grid[k]",
                "for var e in grid[j] { grid[j] = [e]; }        | ''                   | ''",
                "for var e in grid { grid[0].add(e[0]); }       | ''                   | ''",
                "for var e in bag.items { bag = Bag { items: [], n: 0 }; } | assign      | bag",
                "for var e in bag.items { bag.items = []; }     | assign               | bag.items",
                "for var e in bag.items { bag.n = e; }          | ''                   | ''",
                "for var e in bags[0].items { bags[0].n = e; }  | ''                   | ''",
                "for var b in bags { b.items.add(1); }          | ''                   | ''",
                "for var e in shared { shared.add(e); }         | change the length of | shared",
            })
    void aChangeOnTheForVarPathIsE0285(String loop, String verb, String changed) {
        check("""
                struct Bag { items: List<i32>, n: i32 }
                var shared = [1];
                fn f(k: i32) {
                    var xs = [1];
                    var ys = [1];
                    var grid = [[1], [2]];
                    var bag = Bag { items: [1], n: 0 };
                    var bags = [bag];
                    var j = 0;
                    %s
                }
                """.formatted(loop));

        if (changed.isEmpty()) {
            assertThat(diagnostics).isEmpty();
        } else {
            assertThat(diagnostics)
                    .extracting(Diagnostic::code, Diagnostic::message)
                    .containsExactly(
                            tuple("E0285", "cannot " + verb + " '" + changed + "' while a 'for var' loop iterates it"));
        }
    }

    /// E0289 (milestone 5 design 2.6): an operand that writes through the alias after one that read a collection
    /// on the loop's path; indices are compared as possibly equal unless they are two different literals.
    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "for var x in xs { n = show(xs, { x += 1; 0 }); }          | x | xs",
                "for var x in xs { n = show(ys, { x += 1; 0 }); }          | '' | ''",
                "for var x in xs { n = { x += 1; 0 } + show(xs, 0); }      | '' | ''",
                "for var x in grid[0] { n = rows(grid, { x = 1; 0 }); }    | x | grid",
                "for var x in grid[0] { n = show(grid[k], { x = 1; 0 }); } | x | grid[k]",
                "for var x in grid[0] { n = show(grid[1], { x = 1; 0 }); } | '' | ''",
                "for var x in grid[k] { n = show(grid[1], { x = 1; 0 }); } | x | grid[1]",
                "for var r in grid { n = show(xs, { for var y in r { y = 1; } 0 }); } | '' | ''",
                "for var r in grid { n = rows(grid, { for var y in r { y = 1; } 0 }); } | r | grid",
                "for var r in grid { n = rows(grid, { r.add(1); 0 }); }    | r | grid",
            })
    void anAliasWriteAfterAReadOfItsPathIsE0289(String loop, String alias, String read) {
        check("""
                fn show(values: List<i32>, n: i32) -> i32 { return values.length + n; }
                fn rows(values: List<List<i32>>, n: i32) -> i32 { return values.length + n; }
                fn f(k: i32) {
                    var n = 0;
                    var xs = [1];
                    var ys = [1];
                    var grid = [[1], [2]];
                    %s
                }
                """.formatted(loop));

        if (alias.isEmpty()) {
            assertThat(diagnostics).isEmpty();
        } else {
            assertThat(diagnostics)
                    .extracting(Diagnostic::code, Diagnostic::message)
                    .containsExactly(tuple(
                            "E0289",
                            "'" + alias + "' is written in an operand after '" + read
                                    + "', which its loop iterates, was read: compute that operand in a 'let' first"));
        }
    }

    private BoundModule check(String text) {
        return check(text, GlobalScope.EMPTY);
    }

    private BoundModule check(String text, GlobalScope globals) {
        var source = new SourceText("test.script", text);
        var bag = new DiagnosticBag(source);
        var syntax = Parser.parse(source, Lexer.tokenize(source, bag), bag);
        var module = Checker.check(syntax, "test", globals, bag);
        diagnostics = bag.diagnostics();
        return module;
    }
}
