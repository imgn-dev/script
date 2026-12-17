package be.imgn.script.internal.syntax;

import be.imgn.script.internal.syntax.Expression.BinaryExpression;
import be.imgn.script.internal.syntax.Expression.BlockExpression;
import be.imgn.script.internal.syntax.Expression.BooleanLiteral;
import be.imgn.script.internal.syntax.Expression.CallExpression;
import be.imgn.script.internal.syntax.Expression.ConstructionExpression;
import be.imgn.script.internal.syntax.Expression.ControlExpression;
import be.imgn.script.internal.syntax.Expression.ErrorExpression;
import be.imgn.script.internal.syntax.Expression.FloatLiteral;
import be.imgn.script.internal.syntax.Expression.IfExpression;
import be.imgn.script.internal.syntax.Expression.IndexExpression;
import be.imgn.script.internal.syntax.Expression.IntegerLiteral;
import be.imgn.script.internal.syntax.Expression.InterpolatedString;
import be.imgn.script.internal.syntax.Expression.ListLiteral;
import be.imgn.script.internal.syntax.Expression.Literal;
import be.imgn.script.internal.syntax.Expression.LongLiteral;
import be.imgn.script.internal.syntax.Expression.MatchArm;
import be.imgn.script.internal.syntax.Expression.MatchExpression;
import be.imgn.script.internal.syntax.Expression.MemberAccess;
import be.imgn.script.internal.syntax.Expression.NameExpression;
import be.imgn.script.internal.syntax.Expression.NewExpression;
import be.imgn.script.internal.syntax.Expression.NullLiteral;
import be.imgn.script.internal.syntax.Expression.Operation;
import be.imgn.script.internal.syntax.Expression.ParenthesizedExpression;
import be.imgn.script.internal.syntax.Expression.RangeExpression;
import be.imgn.script.internal.syntax.Expression.StringLiteral;
import be.imgn.script.internal.syntax.Expression.UnaryExpression;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/// Prints syntax fully parenthesised, so that tests can state the tree a parse must produce in one line.
///
/// Blocks print as `{s1; s2; value}`, with the trailing expression last and without `;`; an `if` prints as
/// `if c {..} elif let p = c {..} else {..}`, a `match` as `match s {p => v, p if g => {..}}`, and alternatives
/// of a pattern in parentheses.
final class SyntaxPrinter {

    private SyntaxPrinter() {}

    static String print(Expression expression) {
        return switch (expression) {
            case Literal literal -> printLiteral(literal);
            case Operation operation -> printOperation(operation);
            case ControlExpression control -> printControl(control);
            case NameExpression name -> name.name();
            case ParenthesizedExpression parenthesized -> "[" + print(parenthesized.inner()) + "]";
            case CallExpression call -> printCall(call);
            case NewExpression construction -> printNew(construction);
            case ConstructionExpression construction -> printConstruction(construction);
            case MemberAccess access -> print(access.receiver()) + "." + access.name();
            case InterpolatedString interpolated -> printInterpolated(interpolated);
            default -> printOther(expression);
        };
    }

    static String print(TopLevelItem item) {
        return switch (item) {
            case Statement statement -> print(statement);
            case FunctionDeclaration function -> printFunction(function);
            case StructDeclaration struct -> printStruct(struct);
            case EnumDeclaration declaration -> printEnum(declaration);
            case ImportDeclaration declaration -> printImport(declaration);
            case EventHandler handler -> printHandler(handler);
        };
    }

    static String print(Statement statement) {
        return switch (statement) {
            case Statement.VariableDeclaration declaration ->
                printDeclaration(
                        exportPrefix(declaration.exported(), declaration.published())
                                + (declaration.mutable() ? "var " : "let "),
                        declaration.name(),
                        declaration.type(),
                        declaration.initializer());
            case Statement.ExpressionStatement _, Statement.DiscardStatement _ -> printDiscarding(statement);
            case Statement.ConstantDeclaration declaration ->
                printDeclaration(
                        exportPrefix(declaration.exported(), declaration.published()) + "const ",
                        declaration.name(),
                        declaration.type(),
                        declaration.initializer());
            case Statement.Assignment assignment ->
                print(assignment.target()) + " " + assignment.operator().text() + " " + print(assignment.value()) + ";";
            case Statement.IfStatement ifStatement -> print(ifStatement.ifExpression());
            case Statement.MatchStatement matchStatement -> print(matchStatement.match());
            case Statement.WhileStatement _, Statement.ForStatement _ -> printLoop(statement);
            case Statement.BreakStatement _, Statement.ContinueStatement _, Statement.ReturnStatement _ ->
                printJump(statement);
            case Statement.WaitStatement _, Statement.WaitUntilStatement _ -> printWaitStatement(statement);
            case Statement.BlockStatement block -> print(block.block());
        };
    }

    static String print(Block block) {
        var parts = block.statements().stream().map(SyntaxPrinter::print).collect(Collectors.toList());
        var trailing = block.trailingExpression();
        if (trailing != null) {
            parts.add(print(trailing));
        }
        return "{" + String.join(" ", parts) + "}";
    }

    private static String printLoop(Statement statement) {
        return switch (statement) {
            case Statement.WhileStatement whileStatement ->
                "while " + print(whileStatement.condition()) + " " + print(whileStatement.body());
            case Statement.ForStatement forStatement ->
                "for " + printLoopNames(forStatement) + " in " + print(forStatement.iterable()) + " "
                        + print(forStatement.body());
            default -> throw new IllegalArgumentException("not a loop: " + statement);
        };
    }

    /// Prints `wait next`, or `wait` and its operand, followed by `ticks` for a count of ticks.
    private static String printWaitStatement(Statement statement) {
        return switch (statement) {
            case Statement.WaitStatement wait -> printWait(wait.operand()) + (wait.ticks() ? " ticks;" : ";");
            case Statement.WaitUntilStatement wait -> "wait until " + print(wait.condition()) + ";";
            default -> throw new IllegalArgumentException("not a wait: " + statement);
        };
    }

    private static String printWait(@Nullable Expression operand) {
        return operand == null ? "wait next" : "wait " + print(operand);
    }

    private static String printDiscarding(Statement statement) {
        return switch (statement) {
            case Statement.ExpressionStatement expressionStatement -> print(expressionStatement.expression()) + ";";
            case Statement.DiscardStatement discard -> "let _ = " + print(discard.value()) + ";";
            default -> throw new IllegalArgumentException("not a statement that discards a value: " + statement);
        };
    }

    private static String printJump(Statement jump) {
        return switch (jump) {
            case Statement.BreakStatement _ -> "break;";
            case Statement.ContinueStatement _ -> "continue;";
            case Statement.ReturnStatement returnStatement -> {
                var value = returnStatement.value();
                yield value == null ? "return;" : "return " + print(value) + ";";
            }
            default -> throw new IllegalArgumentException("not a jump: " + jump);
        };
    }

    private static String exportPrefix(boolean exported, boolean published) {
        if (published) {
            return "export global ";
        }
        return exported ? "export " : "";
    }

    private static String printFunction(FunctionDeclaration function) {
        var parameters = function.parameters().stream()
                .map(SyntaxPrinter::printParameter)
                .collect(Collectors.joining(", "));
        var returnType = function.returnType();
        return exportPrefix(function.exported(), function.published())
                + (function.coroutine() ? "coroutine " : "")
                + "fn " + function.name() + "(" + parameters + ")"
                + (returnType == null ? "" : " -> " + printType(returnType))
                + (function.broken() ? " <broken>" : "")
                + " " + print(function.body());
    }

    private static String printHandler(EventHandler handler) {
        var parameters = handler.parameters().stream()
                .map(parameter -> {
                    var type = parameter.type();
                    return type == null ? parameter.name() : parameter.name() + ": " + printType(type);
                })
                .collect(Collectors.joining(", "));
        return "on " + handler.path() + "(" + parameters + ")"
                + (handler.broken() ? " <broken>" : "")
                + " " + print(handler.body());
    }

    private static String printOperator(OperatorDeclaration operator) {
        var parameters = operator.parameters().stream()
                .map(SyntaxPrinter::printParameter)
                .collect(Collectors.joining(", "));
        var returnType = operator.returnType();
        return "operator " + operator.symbol() + "(" + parameters + ")"
                + (returnType == null ? "" : " -> " + printType(returnType))
                + (operator.broken() ? " <broken>" : "")
                + " " + print(operator.body());
    }

    /// Prints the methods and operator definitions of a type, each after a space.
    private static String printMembers(List<FunctionDeclaration> methods, List<OperatorDeclaration> operators) {
        var members = methods.stream().map(method -> " " + printFunction(method));
        var definitions = operators.stream().map(operator -> " " + printOperator(operator));
        return Stream.concat(members, definitions).collect(Collectors.joining());
    }

    private static String printParameter(FunctionDeclaration.Parameter parameter) {
        var type = parameter.type();
        return type == null ? parameter.name() : parameter.name() + ": " + printType(type);
    }

    private static String printLiteral(Literal literal) {
        return switch (literal) {
            case IntegerLiteral integer -> Integer.toString(integer.value());
            case LongLiteral integer -> integer.value() + "i64";
            case FloatLiteral floatingPoint -> Float.toString(floatingPoint.value());
            case BooleanLiteral bool -> Boolean.toString(bool.value());
            case StringLiteral string -> "\"" + string.value() + "\"";
            case NullLiteral _ -> "null";
        };
    }

    private static String printOperation(Operation operation) {
        return switch (operation) {
            case UnaryExpression unary -> "(" + unary.operator().text() + print(unary.operand()) + ")";
            case BinaryExpression binary ->
                "(" + print(binary.left()) + " " + binary.operator().text() + " " + print(binary.right()) + ")";
            case RangeExpression range ->
                "(" + print(range.start()) + (range.inclusive() ? " ..= " : " .. ") + print(range.end()) + ")";
        };
    }

    private static String printControl(ControlExpression control) {
        return switch (control) {
            case BlockExpression block -> print(block.block());
            case IfExpression ifExpression -> printIf(ifExpression);
            case MatchExpression match -> printMatch(match);
        };
    }

    private static String printIf(IfExpression ifExpression) {
        var arms = ifExpression.arms().stream()
                .map(arm -> printCondition(arm.condition()) + " " + print(arm.block()))
                .collect(Collectors.joining(" elif "));
        var elseBlock = ifExpression.elseBlock();
        return "if " + arms + (elseBlock == null ? "" : " else " + print(elseBlock));
    }

    private static String printCondition(IfCondition condition) {
        return switch (condition) {
            case IfCondition.BooleanCondition booleanCondition -> print(booleanCondition.head());
            case IfCondition.LetCondition letCondition ->
                "let " + printPattern(letCondition.pattern()) + " = " + print(letCondition.head());
        };
    }

    private static String printPattern(Pattern pattern) {
        return switch (pattern) {
            case Pattern.BindingPattern binding -> binding.name();
            case Pattern.WildcardPattern _ -> "_";
            case Pattern.ValuePattern value -> printValuePattern(value);
            case Pattern.TypePattern type -> printType(type.type()) + " " + printBinding(type.binding());
            case Pattern.PathPattern path -> String.join(".", path.path());
            case Pattern.StructPattern struct -> printStructPattern(struct);
            case Pattern.VariantPattern variant ->
                variant.arguments().stream()
                        .map(SyntaxPrinter::printPattern)
                        .collect(Collectors.joining(", ", String.join(".", variant.path()) + "(", ")"));
            case Pattern.AlternativePattern alternative ->
                alternative.alternatives().stream()
                        .map(SyntaxPrinter::printPattern)
                        .collect(Collectors.joining(" | ", "(", ")"));
        };
    }

    private static String printBinding(@Nullable String binding) {
        return binding == null ? "_" : binding;
    }

    /// Prints a literal as [#printLiteral(Literal)] does, a numeric constant as written, and a range in parentheses.
    private static String printValuePattern(Pattern.ValuePattern pattern) {
        return switch (pattern) {
            case Pattern.LiteralPattern literal ->
                literal.value() instanceof String text
                        ? "\"" + text + "\""
                        : literal.value().toString();
            case Pattern.NumericConstantPattern constant ->
                (constant.negated() ? "-" : "") + constant.typeName() + "." + constant.constantName();
            case Pattern.RangePattern range ->
                "(" + printPattern(range.low()) + (range.inclusive() ? " ..= " : " .. ") + printPattern(range.high())
                        + ")";
            case Pattern.NullPattern _ -> "null";
        };
    }

    /// Prints `Point {x, y: 0.0, ..}`, a shorthand field as its name alone.
    private static String printStructPattern(Pattern.StructPattern struct) {
        var fields = struct.fields().stream()
                .map(field -> {
                    var pattern = field.pattern();
                    return pattern == null ? field.name() : field.name() + ": " + printPattern(pattern);
                })
                .collect(Collectors.toList());
        if (struct.rest()) {
            fields.add("..");
        }
        return String.join(".", struct.path()) + " {" + String.join(", ", fields) + "}";
    }

    /// Prints `match s {p => body, p if guard => body}`.
    private static String printMatch(MatchExpression match) {
        var arms = match.arms().stream().map(SyntaxPrinter::printArm).collect(Collectors.joining(", "));
        return "match " + print(match.scrutinee()) + " {" + arms + "}";
    }

    private static String printArm(MatchArm arm) {
        var guard = arm.guard();
        return printPattern(arm.pattern()) + (guard == null ? "" : " if " + print(guard)) + " => " + print(arm.body());
    }

    private static String printDeclaration(
            String keyword, String name, @Nullable TypeSyntax type, Expression initializer) {
        return keyword + name + (type == null ? "" : ": " + printType(type)) + " = " + print(initializer) + ";";
    }

    private static String printType(TypeSyntax type) {
        return switch (type) {
            case TypeSyntax.Empty _ -> "()";
            case TypeSyntax.Named named -> printNamedType(named);
            case TypeSyntax.Function function -> printFunctionType(function);
        };
    }

    /// Prints a function type with explicit parentheses around a function result, so that tests see that `->`
    /// binds to the right.
    private static String printFunctionType(TypeSyntax.Function type) {
        var parameters =
                type.parameters().stream().map(SyntaxPrinter::printType).collect(Collectors.joining(", "));
        var result = type.result();
        var printedResult = result == null
                ? ""
                : " -> " + (result instanceof TypeSyntax.Function ? "(" + printType(result) + ")" : printType(result));
        return "fn(" + parameters + ")" + (type.nullable() ? "?" : "") + printedResult;
    }

    private static String printNamedType(TypeSyntax.Named type) {
        var arguments = type.arguments().isEmpty()
                ? ""
                : type.arguments().stream().map(SyntaxPrinter::printType).collect(Collectors.joining(", ", "<", ">"));
        return type.writtenName() + arguments + (type.nullable() ? "?" : "");
    }

    private static String printImport(ImportDeclaration declaration) {
        return switch (declaration) {
            case ImportDeclaration.ModuleImport module ->
                "import " + module.moduleName() + (module.alias() == null ? "" : " as " + module.alias()) + ";";
            case ImportDeclaration.FromImport from ->
                "from " + from.moduleName() + " import "
                        + from.names().stream()
                                .map(ImportDeclaration.ImportedName::name)
                                .collect(Collectors.joining(", "))
                        + ";";
        };
    }

    private static String printStruct(StructDeclaration struct) {
        var fields = struct.fields().stream().map(SyntaxPrinter::printField).collect(Collectors.joining(", "));
        var methods = printMembers(struct.methods(), struct.operators());
        return exportPrefix(struct.exported(), struct.published()) + "struct " + struct.name() + " {" + fields + methods
                + "}" + (struct.broken() ? " <broken>" : "");
    }

    private static String printEnum(EnumDeclaration declaration) {
        var variants =
                declaration.variants().stream().map(SyntaxPrinter::printVariant).collect(Collectors.joining(", "));
        var methods = printMembers(declaration.methods(), declaration.operators());
        return exportPrefix(declaration.exported(), declaration.published()) + "enum " + declaration.name() + " {"
                + variants + methods + "}" + (declaration.broken() ? " <broken>" : "");
    }

    private static String printVariant(VariantDeclaration variant) {
        return switch (variant.form()) {
            case UNIT -> variant.name();
            case NAMED ->
                variant.fields().stream()
                        .map(SyntaxPrinter::printField)
                        .collect(Collectors.joining(", ", variant.name() + " {", "}"));
            case POSITIONAL ->
                variant.fields().stream()
                        .map(field -> printType(field.type()))
                        .collect(Collectors.joining(", ", variant.name() + "(", ")"));
        };
    }

    private static String printField(FieldDeclaration field) {
        var defaultValue = field.defaultValue();
        return field.name() + ": " + printType(field.type())
                + (defaultValue == null ? "" : " = " + print(defaultValue));
    }

    private static String printInterpolated(InterpolatedString interpolated) {
        var text = new StringBuilder("\"").append(interpolated.pieces().getFirst());
        for (var index = 0; index < interpolated.parts().size(); index++) {
            text.append("${").append(print(interpolated.parts().get(index))).append("}");
            text.append(interpolated.pieces().get(index + 1));
        }
        return text.append("\"").toString();
    }

    private static String printNew(NewExpression construction) {
        var arguments =
                construction.arguments().stream().map(SyntaxPrinter::print).collect(Collectors.joining(", "));
        return "new " + construction.typeName() + "(" + arguments + ")";
    }

    /// Prints `Point {x: 1, y}`, a shorthand initialiser as its name alone.
    private static String printConstruction(ConstructionExpression construction) {
        var initializers = construction.initializers().stream()
                .map(initializer -> {
                    var value = initializer.value();
                    return value == null ? initializer.name() : initializer.name() + ": " + print(value);
                })
                .collect(Collectors.joining(", "));
        return print(construction.path()) + " {" + initializers + "}";
    }

    private static String printCall(CallExpression call) {
        var arguments = call.arguments().stream().map(SyntaxPrinter::print).collect(Collectors.joining(", "));
        return print(call.callee()) + "(" + arguments + ")";
    }

    /// Prints a list literal as `#[a, b]`, a map literal as `#[k: v]` (`#[:]` when empty), and an index as `r#[i]`,
    /// apart from the brackets of parentheses, and an
    /// erroneous expression.
    private static String printOther(Expression expression) {
        return switch (expression) {
            case ListLiteral literal ->
                "#[" + literal.elements().stream().map(SyntaxPrinter::print).collect(Collectors.joining(", ")) + "]";
            case Expression.MapLiteral literal -> printMapLiteral(literal);
            case IndexExpression index -> print(index.receiver()) + "#[" + print(index.index()) + "]";
            case Expression.StartExpression start -> "start " + print(start.call());
            case Expression.WaitExpression wait -> printWait(wait.operand());
            case ErrorExpression _ -> "<error>";
            default -> throw new IllegalArgumentException("printed by print: " + expression);
        };
    }

    private static String printMapLiteral(Expression.MapLiteral literal) {
        if (literal.entries().isEmpty()) {
            return "#[:]";
        }
        var entries = literal.entries().stream()
                .map(entry -> print(entry.key()) + ": " + print(entry.value()))
                .collect(Collectors.joining(", "));
        return "#[" + entries + "]";
    }

    private static String printLoopNames(Statement.ForStatement forStatement) {
        var element = printLoopName(forStatement.element());
        var index = forStatement.index();
        return index == null ? element : printLoopName(index) + ", " + element;
    }

    private static String printLoopName(Statement.LoopName name) {
        var text = name.name();
        var printed = text == null ? "_" : text;
        return name.alias() ? "var " + printed : printed;
    }
}
