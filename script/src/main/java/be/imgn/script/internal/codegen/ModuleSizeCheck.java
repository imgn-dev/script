package be.imgn.script.internal.codegen;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/// Keeps generated classes inside the JVM's limits (DESIGN.md 3.5): a method has at most 64 KiB of code and a class at
/// most 65535 constant-pool entries.
///
/// The module initialiser is split into several methods, each holding a group of statements whose code is estimated
/// to stay well below the limit. The estimate is deliberately generous: every node of the bound tree is counted as
/// [#BYTES_PER_NODE] bytes, more than any node emits. A single statement too large for one method, or a module with
/// too many constants, is reported as a diagnostic, never as a JVM error.
public final class ModuleSizeCheck {

    /// More bytes than the code of any bound node: the largest, a comparison, emits nine.
    private static final int BYTES_PER_NODE = 16;

    /// The code budget of one initialiser method, a safe margin below the JVM's 65535 bytes.
    private static final int METHOD_CODE_BUDGET = 32_000;

    /// At most this many statements per method, which also bounds its line-number table.
    private static final int MAXIMUM_STATEMENTS_PER_METHOD = 1_000;

    /// The constant-pool budget of a module class, a safe margin below the JVM's 65535 entries.
    private static final int CONSTANT_POOL_BUDGET = 60_000;

    /// Pool entries every module class needs regardless of its statements (class names, runtime members...).
    private static final int FIXED_CONSTANT_ENTRIES = 100;

    /// Pool entries of one initialiser part: its name, its name-and-type and its method reference.
    private static final int ENTRIES_PER_METHOD = 3;

    /// Pool entries of a string constant: the string and its UTF-8 text.
    private static final int ENTRIES_PER_STRING = 2;

    private ModuleSizeCheck() {}

    /// Reports statements and modules that cannot fit in a class file; returns whether the module fits.
    public static boolean check(BoundModule module, DiagnosticBag diagnostics) {
        var fits = true;
        for (var statement : module.statements()) {
            if (estimateBytes(statement) > METHOD_CODE_BUDGET) {
                diagnostics.report(
                        DiagnosticCode.MODULE_TOO_LARGE, statement.span(), "this statement generates too much code");
                fits = false;
            }
        }
        if (fits && estimateConstantPoolEntries(module) > CONSTANT_POOL_BUDGET) {
            diagnostics.report(
                    DiagnosticCode.MODULE_TOO_LARGE, SourceSpan.emptyAt(0), "it has too many distinct constants");
            fits = false;
        }
        return fits;
    }

    /// Splits the statements into groups that each fit in one method.
    static List<List<BoundStatement>> splitIntoMethods(List<BoundStatement> statements) {
        var groups = new ArrayList<List<BoundStatement>>();
        var currentGroup = new ArrayList<BoundStatement>();
        var currentBytes = 0;
        for (var statement : statements) {
            var statementBytes = estimateBytes(statement);
            var groupIsFull = currentBytes + statementBytes > METHOD_CODE_BUDGET
                    || currentGroup.size() == MAXIMUM_STATEMENTS_PER_METHOD;
            if (groupIsFull && !currentGroup.isEmpty()) {
                groups.add(currentGroup);
                currentGroup = new ArrayList<>();
                currentBytes = 0;
            }
            currentGroup.add(statement);
            currentBytes += statementBytes;
        }
        groups.add(currentGroup);
        return groups;
    }

    private static int estimateBytes(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.ExpressionStatement expressionStatement ->
                BYTES_PER_NODE * countNodes(expressionStatement.expression());
        };
    }

    private static int countNodes(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.Unary unary -> 1 + countNodes(unary.operand());
            case BoundExpression.Binary binary -> 1 + countNodes(binary.left()) + countNodes(binary.right());
            case BoundExpression.Print print -> 1 + countNodes(print.argument());
            default -> 1;
        };
    }

    private static int estimateConstantPoolEntries(BoundModule module) {
        var constants = new HashSet<Object>();
        module.statements().forEach(statement -> collectConstants(statement, constants));
        var stringCount = constants.stream().filter(String.class::isInstance).count();
        var otherCount = constants.size() - stringCount;
        var methodCount = splitIntoMethods(module.statements()).size();
        return Math.toIntExact(FIXED_CONSTANT_ENTRIES
                + ENTRIES_PER_STRING * stringCount
                + otherCount
                + (long) ENTRIES_PER_METHOD * methodCount);
    }

    private static void collectConstants(BoundStatement statement, Set<Object> constants) {
        switch (statement) {
            case BoundStatement.ExpressionStatement expressionStatement ->
                collectConstants(expressionStatement.expression(), constants);
        }
    }

    private static void collectConstants(BoundExpression expression, Set<Object> constants) {
        switch (expression) {
            case BoundExpression.IntegerLiteral literal -> constants.add(literal.value());
            case BoundExpression.FloatLiteral literal -> constants.add(literal.value());
            case BoundExpression.StringLiteral literal -> constants.add(literal.value());
            case BoundExpression.Unary unary -> collectConstants(unary.operand(), constants);
            case BoundExpression.Binary binary -> {
                collectConstants(binary.left(), constants);
                collectConstants(binary.right(), constants);
            }
            case BoundExpression.Print print -> collectConstants(print.argument(), constants);
            default -> {
                // Booleans and errors use no constant-pool entry.
            }
        }
    }
}
