package be.imgn.script.internal.codegen;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundSnippet;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.syntax.ModifiedUtf8;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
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

    /// Pool entries of a function's method, or of a module variable's initialiser method: its name, its descriptor, its
    /// name-and-type and its method reference.
    private static final int ENTRIES_PER_FUNCTION = 4;

    /// Pool entries of a linkage constant (design 2.4): the dynamic constant, its name-and-type, its name and the
    /// integer of its index. Its type and bootstrap method are shared by every constant of the same kind.
    private static final int ENTRIES_PER_LINKAGE_CONSTANT = 4;

    /// Pool entries of the calls of one host function (design 3.3): the `invokedynamic` entry, its name-and-type, its
    /// name, its descriptor and the integer of its linkage index. Every host function shares its bootstrap method.
    private static final int ENTRIES_PER_HOST_FUNCTION = 5;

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
        return fits
                && checkConstants(
                        rootsOf(module), estimateConstantPoolEntries(module), SourceSpan.emptyAt(0), diagnostics);
    }

    /// Reports a snippet that cannot fit in a class file (milestone 2 design 6.2, plan amendment 26): its one method
    /// is estimated like a function's, and the diagnostics are at the snippet's start; returns whether it fits.
    public static boolean check(BoundSnippet snippet, DiagnosticBag diagnostics) {
        var body = bodyOf(snippet);
        var start = SourceSpan.emptyAt(snippet.body().span().start());
        if (estimateBytes(body) > METHOD_CODE_BUDGET) {
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, start, "the snippet generates too much code");
            return false;
        }
        return checkConstants(List.of(body), estimateConstantPoolEntries(snippet), start, diagnostics);
    }

    /// Reports, at `span`, a unit whose code, `roots`, has too much constant text, or too many constant-pool entries.
    private static boolean checkConstants(
            List<BoundStatement> roots, int constantPoolEntries, SourceSpan span, DiagnosticBag diagnostics) {
        if (stringBytes(roots) > MAXIMUM_STRING_BYTES) {
            var reason = "its string constants exceed " + MAXIMUM_STRING_BYTES + " bytes";
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, span, reason);
            return false;
        }
        if (constantPoolEntries > CONSTANT_POOL_BUDGET) {
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, span, "it has too many distinct constants");
            return false;
        }
        return true;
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

    /// Returns the estimated number of constant-pool entries of the class of `module`, never less than the real number.
    static int estimateConstantPoolEntries(BoundModule module) {
        var parameterCount = 0;
        for (var function : module.functions()) {
            parameterCount += function.parameters().size();
        }
        var methodEntries = (long) ENTRIES_PER_METHOD
                        * splitIntoMethods(module.statements()).size()
                + (long) ENTRIES_PER_FUNCTION * module.functions().size();
        return estimateConstantPoolEntries(rootsOf(module), methodEntries, parameterCount);
    }

    /// Returns the estimated number of constant-pool entries of the class of `snippet`, never less than the real
    /// number: its one method counts like a function's.
    static int estimateConstantPoolEntries(BoundSnippet snippet) {
        return estimateConstantPoolEntries(List.of(bodyOf(snippet)), ENTRIES_PER_FUNCTION, 0);
    }

    /// Returns the estimated number of constant-pool entries of a class whose code is `roots`, with `methodEntries`
    /// entries for its methods besides the module variables' initialisers, and `parameterCount` parameters.
    private static int estimateConstantPoolEntries(List<BoundStatement> roots, long methodEntries, int parameterCount) {
        var constants = new HashSet<Object>();
        var localCount = new int[] {parameterCount};
        var initializerMethodCount = new int[1];
        // Each module or global variable the code uses has one linkage constant, however often it is used.
        var linkedVariables = Collections.newSetFromMap(new IdentityHashMap<ModuleVariableSymbol, Boolean>());
        var linkedGlobals = new HashSet<String>();
        var calledHostFunctions = new HashSet<String>();
        var collector = new BoundTreeWalker(
                statement -> {
                    switch (statement) {
                        case BoundStatement.VariableDeclaration _ -> localCount[0]++;
                        case BoundStatement.ModuleVariableDeclaration declaration -> {
                            initializerMethodCount[0]++;
                            linkedVariables.add(declaration.variable());
                        }
                        case BoundStatement.ModuleVariableStore store -> linkedVariables.add(store.variable());
                        case BoundStatement.GlobalVariableStore store -> linkedGlobals.add(store.path());
                        default -> {
                            // Other statements add no entries of their own.
                        }
                    }
                },
                expression -> {
                    if (expression instanceof BoundExpression.ModuleVariableRead read) {
                        linkedVariables.add(read.variable());
                    } else if (expression instanceof BoundExpression.GlobalVariableRead read) {
                        linkedGlobals.add(read.path());
                    } else if (expression instanceof BoundExpression.HostFunctionCall call) {
                        calledHostFunctions.add(call.path());
                    }
                    collectConstant(expression, constants);
                });
        roots.forEach(collector::walk);
        var stringCount = constants.stream().filter(String.class::isInstance).count();
        var otherCount = constants.size() - stringCount;
        return Math.toIntExact(FIXED_CONSTANT_ENTRIES
                + ENTRIES_PER_STRING * stringCount
                + otherCount
                + methodEntries
                + (long) ENTRIES_PER_FUNCTION * initializerMethodCount[0]
                + (long) ENTRIES_PER_LINKAGE_CONSTANT * (linkedVariables.size() + linkedGlobals.size())
                + (long) ENTRIES_PER_HOST_FUNCTION * calledHostFunctions.size()
                + (long) ENTRIES_PER_LOCAL * localCount[0]);
    }

    /// Returns the modified UTF-8 bytes of the distinct string constants of the code `roots`: its literals and the
    /// values of the constants it uses.
    private static long stringBytes(List<BoundStatement> roots) {
        var strings = new HashSet<String>();
        var collector = new BoundTreeWalker(_ -> {}, expression -> {
            if (expression instanceof BoundExpression.StringLiteral literal) {
                strings.add(literal.value());
            }
        });
        roots.forEach(collector::walk);
        var bytes = 0L;
        for (var string : strings) {
            bytes += ModifiedUtf8.length(string);
        }
        return bytes;
    }

    /// Returns the code of `module`: its top-level statements, then its functions' bodies.
    private static List<BoundStatement> rootsOf(BoundModule module) {
        var roots = new ArrayList<>(module.statements());
        for (var function : module.functions()) {
            roots.add(bodyOf(function));
        }
        return roots;
    }

    private static BoundStatement bodyOf(BoundFunction function) {
        return new BoundStatement.BlockStatement(function.body());
    }

    private static BoundStatement bodyOf(BoundSnippet snippet) {
        return new BoundStatement.BlockStatement(snippet.body());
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
