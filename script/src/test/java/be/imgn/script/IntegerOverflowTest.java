package be.imgn.script;

import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntBinaryOperator;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.LongBinaryOperator;
import java.util.function.LongSupplier;
import java.util.function.LongUnaryOperator;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// One overflow rule for both integer types (`docs/language/06-expressions.md` 6.2): every operator of `i32` and
/// `i64`, `math.abs` and the wrapping forms of `math`, on every pair of the edge values, run and folded. An operator
/// gives the result of Java's exact arithmetic (`Math.addExact` and the others) and traps with `integer overflow`
/// exactly where that throws; a constant expression is the same value, or E0297 where the run time traps; a wrapping
/// form gives Java's plain two's complement result and never traps.
class IntegerOverflowTest {

    private static final int[] INT_EDGES = {
        Integer.MIN_VALUE, Integer.MIN_VALUE + 1, -2, -1, 0, 1, 2, Integer.MAX_VALUE - 1, Integer.MAX_VALUE
    };

    private static final long[] LONG_EDGES = {
        Long.MIN_VALUE, Long.MIN_VALUE + 1, -2, -1, 0, 1, 2, Long.MAX_VALUE - 1, Long.MAX_VALUE
    };

    private static final List<IntBinary> INT_BINARY = List.of(
            new IntBinary("add", "+", Math::addExact),
            new IntBinary("subtract", "-", Math::subtractExact),
            new IntBinary("multiply", "*", Math::multiplyExact),
            new IntBinary("divide", "/", Math::divideExact),
            new IntBinary("remainder", "%", (a, b) -> a % b));

    private static final List<LongBinary> LONG_BINARY = List.of(
            new LongBinary("add", "+", Math::addExact),
            new LongBinary("subtract", "-", Math::subtractExact),
            new LongBinary("multiply", "*", Math::multiplyExact),
            new LongBinary("divide", "/", Math::divideExact),
            new LongBinary("remainder", "%", (a, b) -> a % b));

    private static final List<IntBinary> INT_WRAPPING = List.of(
            new IntBinary("wrappingAdd", "", (a, b) -> a + b),
            new IntBinary("wrappingSub", "", (a, b) -> a - b),
            new IntBinary("wrappingMul", "", (a, b) -> a * b));

    private static final List<LongBinary> LONG_WRAPPING = List.of(
            new LongBinary("wrappingAdd", "", (a, b) -> a + b),
            new LongBinary("wrappingSub", "", (a, b) -> a - b),
            new LongBinary("wrappingMul", "", (a, b) -> a * b));

    private static final String MODULE = """
            export fn add32(a: i32, b: i32) -> i32 { return a + b; }
            export fn subtract32(a: i32, b: i32) -> i32 { return a - b; }
            export fn multiply32(a: i32, b: i32) -> i32 { return a * b; }
            export fn divide32(a: i32, b: i32) -> i32 { return a / b; }
            export fn remainder32(a: i32, b: i32) -> i32 { return a % b; }
            export fn negate32(a: i32) -> i32 { return -a; }
            export fn abs32(a: i32) -> i32 { return math.abs(a); }
            export fn compound32(a: i32, b: i32) -> i32 { var c = a; c *= b; return c; }
            export fn wrappingAdd32(a: i32, b: i32) -> i32 { return math.wrappingAdd(a, b); }
            export fn wrappingSub32(a: i32, b: i32) -> i32 { return math.wrappingSub(a, b); }
            export fn wrappingMul32(a: i32, b: i32) -> i32 { return math.wrappingMul(a, b); }
            export fn wrappingNeg32(a: i32) -> i32 { return math.wrappingNeg(a); }
            export fn add64(a: i64, b: i64) -> i64 { return a + b; }
            export fn subtract64(a: i64, b: i64) -> i64 { return a - b; }
            export fn multiply64(a: i64, b: i64) -> i64 { return a * b; }
            export fn divide64(a: i64, b: i64) -> i64 { return a / b; }
            export fn remainder64(a: i64, b: i64) -> i64 { return a % b; }
            export fn negate64(a: i64) -> i64 { return -a; }
            export fn abs64(a: i64) -> i64 { return math.abs(a); }
            export fn compound64(a: i64, b: i64) -> i64 { var c = a; c *= b; return c; }
            export fn wrappingAdd64(a: i64, b: i64) -> i64 { return math.wrappingAdd(a, b); }
            export fn wrappingSub64(a: i64, b: i64) -> i64 { return math.wrappingSub(a, b); }
            export fn wrappingMul64(a: i64, b: i64) -> i64 { return math.wrappingMul(a, b); }
            export fn wrappingNeg64(a: i64) -> i64 { return math.wrappingNeg(a); }
            """;

    /// The most constant lines analysed in one module: fewer than the compiler's 100 errors.
    private static final int CHUNK = 90;

    private final List<String> printed = new ArrayList<>();

    private final Vm vm = Engine.create().newVm(printed::add);

    @Test
    void i32OperatorsGiveTheExactResultOrTrap() {
        load();
        for (var operation : INT_BINARY) {
            var function = vm.function("overflow", operation.name() + "32", IntBinaryOperator.class);
            for (var a : INT_EDGES) {
                for (var b : INT_EDGES) {
                    expectInt(exact(operation, a, b), () -> function.applyAsInt(a, b), operation + " " + a + ", " + b);
                }
            }
        }
        var compound = vm.function("overflow", "compound32", IntBinaryOperator.class);
        for (var a : INT_EDGES) {
            for (var b : INT_EDGES) {
                expectInt(exact(INT_BINARY.get(2), a, b), () -> compound.applyAsInt(a, b), "*= " + a + ", " + b);
            }
        }
    }

    @Test
    void i32NegationAndAbsTrapOnlyOnTheMinimum() {
        load();
        var negate = vm.function("overflow", "negate32", IntUnaryOperator.class);
        var abs = vm.function("overflow", "abs32", IntUnaryOperator.class);
        for (var a : INT_EDGES) {
            expectInt(exactIntUnary(a, Math::negateExact), () -> negate.applyAsInt(a), "-" + a);
            expectInt(exactIntUnary(a, Math::absExact), () -> abs.applyAsInt(a), "abs " + a);
        }
    }

    @Test
    void i64OperatorsGiveTheExactResultOrTrap() {
        load();
        for (var operation : LONG_BINARY) {
            var function = vm.function("overflow", operation.name() + "64", LongBinaryOperator.class);
            for (var a : LONG_EDGES) {
                for (var b : LONG_EDGES) {
                    expectLong(
                            exact(operation, a, b), () -> function.applyAsLong(a, b), operation + " " + a + ", " + b);
                }
            }
        }
        var compound = vm.function("overflow", "compound64", LongBinaryOperator.class);
        for (var a : LONG_EDGES) {
            for (var b : LONG_EDGES) {
                expectLong(exact(LONG_BINARY.get(2), a, b), () -> compound.applyAsLong(a, b), "*= " + a + ", " + b);
            }
        }
    }

    @Test
    void i64NegationAndAbsTrapOnlyOnTheMinimum() {
        load();
        var negate = vm.function("overflow", "negate64", LongUnaryOperator.class);
        var abs = vm.function("overflow", "abs64", LongUnaryOperator.class);
        for (var a : LONG_EDGES) {
            expectLong(exactLongUnary(a, Math::negateExact), () -> negate.applyAsLong(a), "-" + a);
            expectLong(exactLongUnary(a, Math::absExact), () -> abs.applyAsLong(a), "abs " + a);
        }
    }

    @Test
    void theWrappingFormsGiveJavasTwosComplementResultsAndNeverTrap() {
        load();
        for (var operation : INT_WRAPPING) {
            var function = vm.function("overflow", operation.name() + "32", IntBinaryOperator.class);
            for (var a : INT_EDGES) {
                for (var b : INT_EDGES) {
                    assertThat(function.applyAsInt(a, b))
                            .as(operation + " " + a + ", " + b)
                            .isEqualTo(operation.java().applyAsInt(a, b));
                }
            }
        }
        for (var operation : LONG_WRAPPING) {
            var function = vm.function("overflow", operation.name() + "64", LongBinaryOperator.class);
            for (var a : LONG_EDGES) {
                for (var b : LONG_EDGES) {
                    assertThat(function.applyAsLong(a, b))
                            .as(operation + " " + a + ", " + b)
                            .isEqualTo(operation.java().applyAsLong(a, b));
                }
            }
        }
        var negate32 = vm.function("overflow", "wrappingNeg32", IntUnaryOperator.class);
        var negate64 = vm.function("overflow", "wrappingNeg64", LongUnaryOperator.class);
        for (var a : INT_EDGES) {
            assertThat(negate32.applyAsInt(a)).as("wrappingNeg " + a).isEqualTo(-a);
        }
        for (var a : LONG_EDGES) {
            assertThat(negate64.applyAsLong(a)).as("wrappingNeg " + a).isEqualTo(-a);
        }
    }

    /// Each constant expression folds to the run time's result, or is E0297 where the run time traps with
    /// `integer overflow` (E0233 for a zero divisor): checked by printing the constants that fold, and by the
    /// diagnostics of modules holding all of them, few enough in each to stay under the compiler's cap on errors.
    @Test
    void constantExpressionsFoldAsTheRunTimeComputes() {
        var folded = new StringBuilder();
        var expectedPrints = new ArrayList<String>();
        var all = new ArrayList<String>();
        var expectedErrors = new ArrayList<String>();
        var index = 0;
        for (var operation : INT_BINARY) {
            for (var a : INT_EDGES) {
                for (var b : INT_EDGES) {
                    var expression = literal(a) + " " + operation.symbol() + " " + literal(b);
                    index++;
                    addConstant(index, expression, outcome(exact(operation, a, b)), folded, expectedPrints);
                    addLine(index, expression, outcome(exact(operation, a, b)), all, expectedErrors);
                }
            }
        }
        for (var operation : LONG_BINARY) {
            for (var a : LONG_EDGES) {
                for (var b : LONG_EDGES) {
                    var expression = literal(a) + " " + operation.symbol() + " " + literal(b);
                    index++;
                    addConstant(index, expression, outcome(exact(operation, a, b)), folded, expectedPrints);
                    addLine(index, expression, outcome(exact(operation, a, b)), all, expectedErrors);
                }
            }
        }
        for (var a : INT_EDGES) {
            index++;
            var expression = "-(" + literal(a) + ")";
            addConstant(index, expression, outcome(exactIntUnary(a, Math::negateExact)), folded, expectedPrints);
            addLine(index, expression, outcome(exactIntUnary(a, Math::negateExact)), all, expectedErrors);
        }
        for (var a : LONG_EDGES) {
            index++;
            var expression = "-(" + literal(a) + ")";
            addConstant(index, expression, outcome(exactLongUnary(a, Math::negateExact)), folded, expectedPrints);
            addLine(index, expression, outcome(exactLongUnary(a, Math::negateExact)), all, expectedErrors);
        }

        vm.load(Source.of("folded.script", folded.toString()));
        var engine = Engine.create();
        var definitions = engine.newVm(_ -> {}).definitions();
        var errors = new ArrayList<String>();
        for (var first = 0; first < all.size(); first += CHUNK) {
            var lines = all.subList(first, Math.min(first + CHUNK, all.size()));
            var offset = first;
            engine.analyze(Source.of("all.script", String.join("\n", lines)), definitions).diagnostics().stream()
                    .map(diagnostic ->
                            (offset + requireNonNull(diagnostic.location()).line()) + " " + diagnostic.code())
                    .forEach(errors::add);
        }

        assertThat(printed).containsExactlyElementsOf(expectedPrints);
        assertThat(errors).containsExactlyElementsOf(expectedErrors);
    }

    private void load() {
        vm.load(Source.of("overflow.script", MODULE));
    }

    /// Adds a constant that folds, and the print of its value, to `source`.
    private static void addConstant(
            int index, String expression, Outcome outcome, StringBuilder source, List<String> expectedPrints) {
        if (outcome.code() == null) {
            source.append("const C")
                    .append(index)
                    .append(" = ")
                    .append(expression)
                    .append(";\n");
            source.append("print(C").append(index).append(");\n");
            expectedPrints.add(outcome.value());
        }
    }

    /// Adds every constant, one per line, to `lines`, and the error expected on its line, if any.
    private static void addLine(
            int index, String expression, Outcome outcome, List<String> lines, List<String> expectedErrors) {
        lines.add("const C" + index + " = " + expression + ";");
        if (outcome.code() != null) {
            expectedErrors.add(index + " " + outcome.code());
        }
    }

    private static Outcome outcome(Result result) {
        return switch (result.trap()) {
            case null -> new Outcome(String.valueOf(result.value()), null);
            case INTEGER_OVERFLOW -> new Outcome("", "E0297");
            default -> new Outcome("", "E0233");
        };
    }

    private static String literal(int value) {
        return switch (value) {
            case Integer.MIN_VALUE -> "i32.min";
            case Integer.MAX_VALUE -> "i32.max";
            default -> Integer.toString(value);
        };
    }

    private static String literal(long value) {
        if (value == Long.MIN_VALUE) {
            return "i64.min";
        }
        return value == Long.MAX_VALUE ? "i64.max" : value + "i64";
    }

    private static Result exact(IntBinary operation, int a, int b) {
        if (b == 0 && (operation.symbol().equals("/") || operation.symbol().equals("%"))) {
            return new Result(0, TrapKind.INTEGER_DIVISION_BY_ZERO);
        }
        try {
            return new Result(operation.java().applyAsInt(a, b), null);
        } catch (ArithmeticException _) {
            return new Result(0, TrapKind.INTEGER_OVERFLOW);
        }
    }

    private static Result exact(LongBinary operation, long a, long b) {
        if (b == 0 && (operation.symbol().equals("/") || operation.symbol().equals("%"))) {
            return new Result(0, TrapKind.INTEGER_DIVISION_BY_ZERO);
        }
        try {
            return new Result(operation.java().applyAsLong(a, b), null);
        } catch (ArithmeticException _) {
            return new Result(0, TrapKind.INTEGER_OVERFLOW);
        }
    }

    private static Result exactIntUnary(int a, IntUnaryOperator operation) {
        try {
            return new Result(operation.applyAsInt(a), null);
        } catch (ArithmeticException _) {
            return new Result(0, TrapKind.INTEGER_OVERFLOW);
        }
    }

    private static Result exactLongUnary(long a, LongUnaryOperator operation) {
        try {
            return new Result(operation.applyAsLong(a), null);
        } catch (ArithmeticException _) {
            return new Result(0, TrapKind.INTEGER_OVERFLOW);
        }
    }

    /// Checks that `call` gives `expected`'s value, or traps with its kind.
    private static void expectInt(Result expected, IntSupplier call, String description) {
        expectLong(expected, call::getAsInt, description);
    }

    /// Checks that `call` gives `expected`'s value, or traps with its kind.
    private static void expectLong(Result expected, LongSupplier call, String description) {
        try {
            var value = call.getAsLong();
            assertThat(expected.trap()).as(description + " gave " + value).isNull();
            assertThat(value).as(description).isEqualTo(expected.value());
        } catch (ScriptTrap trap) {
            assertThat(trap.kind()).as(description).isEqualTo(expected.trap());
        }
    }

    /// An operation's exact result, or the kind of the trap the run time raises instead.
    private record Result(long value, @Nullable TrapKind trap) {}

    /// What a constant expression gives: the text of its value, or the code of its error.
    private record Outcome(String value, @Nullable String code) {}

    /// An `i32` operator of scripts, by the name of its test function and its symbol, and Java's exact form.
    private record IntBinary(String name, String symbol, IntBinaryOperator java) {
        @Override
        public String toString() {
            return name;
        }
    }

    /// An `i64` operator of scripts, by the name of its test function and its symbol, and Java's exact form.
    private record LongBinary(String name, String symbol, LongBinaryOperator java) {
        @Override
        public String toString() {
            return name;
        }
    }
}
