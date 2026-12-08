package be.imgn.script.internal.syntax;

import be.imgn.script.internal.syntax.Expression.BinaryExpression;
import be.imgn.script.internal.syntax.Expression.BooleanLiteral;
import be.imgn.script.internal.syntax.Expression.CallExpression;
import be.imgn.script.internal.syntax.Expression.ErrorExpression;
import be.imgn.script.internal.syntax.Expression.FloatLiteral;
import be.imgn.script.internal.syntax.Expression.IntegerLiteral;
import be.imgn.script.internal.syntax.Expression.NameExpression;
import be.imgn.script.internal.syntax.Expression.ParenthesizedExpression;
import be.imgn.script.internal.syntax.Expression.StringLiteral;
import be.imgn.script.internal.syntax.Expression.UnaryExpression;
import java.util.stream.Collectors;

/// Prints an expression fully parenthesised, so that tests can state the tree a parse must produce in one line.
final class SyntaxPrinter {

    private SyntaxPrinter() {}

    static String print(Expression expression) {
        return switch (expression) {
            case IntegerLiteral literal -> Integer.toString(literal.value());
            case FloatLiteral literal -> Float.toString(literal.value());
            case BooleanLiteral literal -> Boolean.toString(literal.value());
            case StringLiteral literal -> "\"" + literal.value() + "\"";
            case NameExpression name -> name.name();
            case ParenthesizedExpression parenthesized -> "[" + print(parenthesized.inner()) + "]";
            case UnaryExpression unary -> "(" + unary.operator().text() + print(unary.operand()) + ")";
            case BinaryExpression binary -> printBinary(binary);
            case CallExpression call -> printCall(call);
            case ErrorExpression error -> "<error>";
        };
    }

    private static String printBinary(BinaryExpression binary) {
        return "(" + print(binary.left()) + " " + binary.operator().text() + " " + print(binary.right()) + ")";
    }

    private static String printCall(CallExpression call) {
        var arguments = call.arguments().stream().map(SyntaxPrinter::print).collect(Collectors.joining(", "));
        return print(call.callee()) + "(" + arguments + ")";
    }
}
