package be.imgn.script.internal.codegen;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.syntax.ModifiedUtf8;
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
/// [#BYTES_PER_NODE] bytes, more than any node emits. A single statement or function too large for one method, or a
/// module with too many constants or too much constant text, is reported as a diagnostic, never as a JVM error.
public final class ModuleSizeCheck {

    /// More bytes than the code of any bound node: the largest, a string ordering, emits eleven (checked by
    /// `ModuleSizeCheckTest`).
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

    /// Pool entries of a function's method: its name, its descriptor, its name-and-type and its method reference.
    private static final int ENTRIES_PER_FUNCTION = 4;

    /// Pool entries of a named local or parameter: its name and its descriptor in the `LocalVariableTable`, which a
    /// parameter's `MethodParameters` entry shares.
    private static final int ENTRIES_PER_LOCAL = 2;

    /// Pool entries of a string constant: the string and its UTF-8 text.
    private static final int ENTRIES_PER_STRING = 2;

    /// The most modified UTF-8 bytes the distinct string constants of a class may take in total (design 3.2), so that
    /// the Class-File API never has to build an unreasonably large class.
    private static final long MAXIMUM_STRING_BYTES = 8L << 20;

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
        for (var function : module.functions()) {
            if (estimateBytes(bodyOf(function)) > METHOD_CODE_BUDGET) {
                var reason = "function '" + function.symbol().name() + "' generates too much code";
                diagnostics.report(
                        DiagnosticCode.MODULE_TOO_LARGE, function.symbol().nameSpan(), reason);
                fits = false;
            }
        }
        if (fits && stringBytes(module) > MAXIMUM_STRING_BYTES) {
            var reason = "its string constants exceed " + MAXIMUM_STRING_BYTES + " bytes";
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, SourceSpan.emptyAt(0), reason);
            fits = false;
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

    /// Returns the estimated size of the code of `statement`, never less than its real size.
    static int estimateBytes(BoundStatement statement) {
        var nodes = new int[1];
        new BoundTreeWalker(_ -> nodes[0]++, _ -> nodes[0]++).walk(statement);
        return BYTES_PER_NODE * nodes[0];
    }

    private static int estimateConstantPoolEntries(BoundModule module) {
        var constants = new HashSet<Object>();
        var localCount = new int[1];
        var collector = new BoundTreeWalker(
                statement -> {
                    if (statement instanceof BoundStatement.VariableDeclaration) {
                        localCount[0]++;
                    }
                },
                expression -> collectConstant(expression, constants));
        module.statements().forEach(collector::walk);
        for (var function : module.functions()) {
            collector.walk(bodyOf(function));
            localCount[0] += function.parameters().size();
        }
        var stringCount = constants.stream().filter(String.class::isInstance).count();
        var otherCount = constants.size() - stringCount;
        var methodCount = splitIntoMethods(module.statements()).size();
        return Math.toIntExact(FIXED_CONSTANT_ENTRIES
                + ENTRIES_PER_STRING * stringCount
                + otherCount
                + (long) ENTRIES_PER_METHOD * methodCount
                + (long) ENTRIES_PER_FUNCTION * module.functions().size()
                + (long) ENTRIES_PER_LOCAL * localCount[0]);
    }

    /// Returns the modified UTF-8 bytes of the distinct string constants of the module: its literals and the values of
    /// the constants it uses.
    private static long stringBytes(BoundModule module) {
        var strings = new HashSet<String>();
        var collector = new BoundTreeWalker(_ -> {}, expression -> {
            if (expression instanceof BoundExpression.StringLiteral literal) {
                strings.add(literal.value());
            }
        });
        module.statements().forEach(collector::walk);
        for (var function : module.functions()) {
            collector.walk(bodyOf(function));
        }
        var bytes = 0L;
        for (var string : strings) {
            bytes += ModifiedUtf8.length(string);
        }
        return bytes;
    }

    private static BoundStatement bodyOf(BoundFunction function) {
        return new BoundStatement.BlockStatement(function.body());
    }

    private static void collectConstant(BoundExpression expression, Set<Object> constants) {
        switch (expression) {
            case BoundExpression.IntegerLiteral literal -> constants.add(literal.value());
            case BoundExpression.FloatLiteral literal -> constants.add(literal.value());
            case BoundExpression.StringLiteral literal -> constants.add(literal.value());
            default -> {
                // Booleans use no constant-pool entry, and other nodes are not constants.
            }
        }
    }
}
