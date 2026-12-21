package be.imgn.script.internal.codegen;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.JavaMember;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.patterns.DecisionTree;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundSnippet;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.GlobalScalar;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.MappingConstant;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.ValueFunction;
import be.imgn.script.internal.syntax.ModifiedUtf8;
import be.imgn.script.internal.syntax.SourceSpan;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.RecordComponent;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// Keeps generated classes inside the JVM's limits (`docs/design/03-05-emitter.md` 3.5): a method has at most
/// 64 KiB of code and 65535 local slots, and a class at most 65535 constant-pool entries.
///
/// Code is weighed by [CodeSizeEstimate], an upper bound of its real size. The module initialiser is split into
/// several methods, each holding a group of statements whose code, with short jumps, stays within 32767 bytes. A
/// single statement, function or snippet fits in one method if its code does with short jumps, or with long ones
/// within the 65535 bytes of a method. A single statement or function too large for one method, a function or
/// snippet with too many local slots (its struct locals take one slot per scalar), or a module with too many
/// constants or too much constant text, is reported as a diagnostic, never as a JVM error.
///
/// The host bridge `f$host` of an exported function taking or returning structs (milestone 4 design 8.3) is a
/// lowered function of the module, so it is weighed as one (design 7.11): its accessor calls and its record's
/// construction as Java calls, its register reads as transfers, and its method and members in the constant pool.
public final class ModuleSizeCheck {

    /// The most local slots a JVM method can use (JVMS 4.7.3, `max_locals`).
    private static final int MAXIMUM_LOCAL_SLOTS = 65_535;

    /// At most this many statements per method, which also bounds its line-number table.
    private static final int MAXIMUM_STATEMENTS_PER_METHOD = 1_000;

    /// The constant-pool budget of a module class, a safe margin below the JVM's 65535 entries.
    private static final int CONSTANT_POOL_BUDGET = 60_000;

    /// Pool entries every module class needs regardless of its statements (class names, runtime members...).
    private static final int FIXED_CONSTANT_ENTRIES = 100;

    /// Pool entries of the meter in a metered unit (milestone 8 design 4.2): its class and name, its dynamic
    /// constant with its name-and-type, name and descriptor, and the members only a metered compile calls (its
    /// charging methods, the metered stores and twins), each a method reference, a name-and-type, a name and a
    /// descriptor.
    private static final int METER_ENTRIES =
            2 + 4 + CompilerRuntime.meterMembers().size() * 4;

    /// Pool entries of one initialiser part: its name, its name-and-type and its method reference.
    private static final int ENTRIES_PER_METHOD = 3;

    /// Pool entries a metered method may add besides [#METER_ENTRIES]: the constants of its entry's weights, and
    /// the entries of the initialiser part it may be when metering code splits the initialiser further.
    private static final int METERED_ENTRIES_PER_METHOD = 2 + ENTRIES_PER_METHOD;

    /// Pool entries of a function's method, or of a module variable's initialiser method: its name, its descriptor, its
    /// name-and-type and its method reference.
    private static final int ENTRIES_PER_FUNCTION = 4;

    /// Pool entries of a linkage constant (design 2.4): the dynamic constant, its name-and-type, its name and the
    /// integer of its index. Its type and bootstrap method are shared by every constant of the same kind.
    private static final int ENTRIES_PER_LINKAGE_CONSTANT = 4;

    /// Pool entries of the method of a call site (design 5.20.4), which the call instructions of the call site call:
    /// its method reference, its name-and-type and its name; it shares its descriptor with its `invokedynamic`.
    private static final int ENTRIES_PER_SITE_METHOD = 3;

    /// Pool entries of the calls of one host function (design 3.3): the `invokedynamic` entry, its name-and-type, its
    /// name, its descriptor and the integer of its linkage index, and its call site's method. Every host function
    /// shares its bootstrap method.
    private static final int ENTRIES_PER_HOST_FUNCTION = 5 + ENTRIES_PER_SITE_METHOD;

    /// Pool entries of the calls of one function of another module through its script call site (milestone 6
    /// design 6.6), as for a host function: the `invokedynamic` entry, its name-and-type, its name, its descriptor
    /// and the integer of its linkage index, and its call site's method.
    private static final int ENTRIES_PER_SCRIPT_CALL_SITE = 5 + ENTRIES_PER_SITE_METHOD;

    /// Pool entries of the calls through values of one function type (milestone 6 design 2.3): the method
    /// reference of `invokeExact` with the type's descriptor, its name-and-type, its descriptor and one more, and
    /// the dynamic constant of the empty handle `$link` calls with it (design 5.20.4), its name-and-type and the
    /// string of its descriptor. The name `invokeExact`, the class `MethodHandle`, `FunctionValue.target()` and
    /// the empty handles' bootstrap and name are shared by every type.
    private static final int ENTRIES_PER_VALUE_CALL_TYPE = 7;

    /// Pool entries of a named local or parameter: its name and its descriptor in the `LocalVariableTable`, which a
    /// parameter's `MethodParameters` entry shares.
    private static final int ENTRIES_PER_LOCAL = 2;

    /// Pool entries of a class a read of a variable or a Java result casts to (milestone 3 design 7.2, 7.3), that
    /// owns a Java member the code references, or of a reference value, parameter or local (stack map frames name
    /// it): the class and its name.
    private static final int ENTRIES_PER_CLASS = 2;

    /// The accessors of the return registers: a get and a set for each of the three kinds of scalars.
    private static final int REGISTER_ACCESSORS = 6;

    /// Pool entries of the return registers, for a unit that transfers a scalar through them (milestone 4 design
    /// 7.11): their linkage constant, their class, and each accessor, counted as a function's method.
    private static final int REGISTER_ENTRIES =
            ENTRIES_PER_LINKAGE_CONSTANT + ENTRIES_PER_CLASS + REGISTER_ACCESSORS * ENTRIES_PER_FUNCTION;

    /// Pool entries of a Java member referenced (milestone 3 design 7.7): the member reference, its name-and-type, its
    /// name and its descriptor, and one more, and the call site's method of a member reached through a lookup
    /// (design 5.15). Its owner class is counted as a referenced class.
    private static final int ENTRIES_PER_JAVA_MEMBER = 5 + ENTRIES_PER_SITE_METHOD;

    /// Pool entries of a member of the compiler runtime that a test of a decision tree calls: the method reference,
    /// its name-and-type, its name, its descriptor, and its owner class and that class's name.
    private static final int ENTRIES_PER_RUNTIME_MEMBER = 6;

    /// The runtime members the helpers of collection types may call (milestone 5 design 4.4, 5.3).
    private static final List<CompilerRuntime.RuntimeMember> HELPER_MEMBERS = List.of(
            CompilerRuntime.COLUMN_STORAGE_LENGTH,
            CompilerRuntime.COLUMN_STORAGE_TAG_COLUMN,
            CompilerRuntime.COLUMN_STORAGE_BOOL_COLUMN,
            CompilerRuntime.COLUMN_STORAGE_INT_COLUMN,
            CompilerRuntime.COLUMN_STORAGE_FLOAT_COLUMN,
            CompilerRuntime.COLUMN_STORAGE_LONG_COLUMN,
            CompilerRuntime.COLUMN_STORAGE_REFERENCE_COLUMN,
            CompilerRuntime.MAP_STORAGE_LENGTH,
            CompilerRuntime.TEXT_FORM_OF_I32,
            CompilerRuntime.TEXT_FORM_OF_F32,
            CompilerRuntime.TEXT_FORM_OF_I64,
            CompilerRuntime.TEXT_FORM_OF_BOOL,
            CompilerRuntime.TEXT_FORMS_QUOTED,
            CompilerRuntime.TEXT_FORMS_LIST,
            CompilerRuntime.TEXT_FORMS_MAP,
            CompilerRuntime.STRINGS_INTERPOLATE_ARRAY,
            CompilerRuntime.MAP_STORAGE_INDEX_COLUMN,
            CompilerRuntime.MAP_STORAGE_HASH_COLUMN,
            CompilerRuntime.MAP_STORAGE_REMOVED_COLUMN,
            CompilerRuntime.MAP_STORAGE_FIRST_SLOT,
            CompilerRuntime.MAP_STORAGE_NEXT_SLOT,
            CompilerRuntime.MAP_STORAGE_RESERVE_ENTRY,
            CompilerRuntime.MAP_STORAGE_ENTRY_COUNT,
            CompilerRuntime.MAP_STORAGE_TAG_COLUMN,
            CompilerRuntime.MAP_STORAGE_BOOL_COLUMN,
            CompilerRuntime.MAP_STORAGE_INT_COLUMN,
            CompilerRuntime.MAP_STORAGE_FLOAT_COLUMN,
            CompilerRuntime.MAP_STORAGE_LONG_COLUMN,
            CompilerRuntime.MAP_STORAGE_REFERENCE_COLUMN,
            CompilerRuntime.FLOATS_KEY_BITS,
            CompilerRuntime.FLOATS_IDENTICAL,
            CompilerRuntime.STRINGS_HASH_NULLABLE,
            CompilerRuntime.STRINGS_EQUALS_NULLABLE);

    /// Pool entries of a string constant: the string and its UTF-8 text.
    private static final int ENTRIES_PER_STRING = 2;

    /// The most modified UTF-8 bytes the distinct string constants of a class may take in total (design 3.2), so that
    /// the Class-File API never has to build an unreasonably large class.
    private static final long MAXIMUM_STRING_BYTES = 8L << 20;

    private ModuleSizeCheck() {}

    /// Reports statements and modules that cannot fit in a class file, compiled for an engine whose declared
    /// classes are `javaClasses`, metered if `metered` (milestone 8 design 4.2); returns whether the module fits.
    public static boolean check(
            BoundModule module, JavaClasses javaClasses, boolean metered, DiagnosticBag diagnostics) {
        var fits = true;
        for (var statement : module.statements()) {
            if (!CodeSizeEstimate.of(statement, metered).fitsInOneMethod()) {
                diagnostics.report(
                        DiagnosticCode.MODULE_TOO_LARGE, statement.span(), "this statement generates too much code");
                fits = false;
            }
        }
        for (var function : module.functions()) {
            var reason = whyTooLarge(function, metered);
            if (reason != null) {
                diagnostics.report(
                        DiagnosticCode.MODULE_TOO_LARGE, function.symbol().nameSpan(), reason);
                fits = false;
            }
        }
        return fits
                && checkConstants(
                        rootsOf(module),
                        Math.toIntExact(
                                estimateConstantPoolEntries(module, javaClasses) + meterEntries(module, metered)),
                        SourceSpan.emptyAt(0),
                        diagnostics);
    }

    /// Reports a snippet that cannot fit in a class file (milestone 2 design 6.2, plan amendment 26): its
    /// method is estimated like a function's, and the diagnostics are at the snippet's start, and each method
    /// of its direct lambdas as a function (milestone 6 design 2.2); returns whether it fits.
    public static boolean check(
            BoundSnippet snippet, JavaClasses javaClasses, boolean metered, DiagnosticBag diagnostics) {
        for (var function : snippet.functions()) {
            var reason = whyTooLarge(function, metered);
            if (reason != null) {
                diagnostics.report(
                        DiagnosticCode.MODULE_TOO_LARGE, function.symbol().nameSpan(), reason);
                return false;
            }
        }
        var body = bodyOf(snippet);
        var start = SourceSpan.emptyAt(snippet.body().span().start());
        var slots = localSlots(List.of(), body, metered);
        if (slots > MAXIMUM_LOCAL_SLOTS) {
            var reason = "the snippet needs more than " + MAXIMUM_LOCAL_SLOTS + " local slots";
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, start, reason);
            return false;
        }
        if (!CodeSizeEstimate.of(body, peakSlots(List.of(), body), metered).fitsInOneMethod()) {
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, start, "the snippet generates too much code");
            return false;
        }
        var entries = Math.toIntExact(estimateConstantPoolEntries(snippet, javaClasses)
                + (metered
                        ? meterEntries(rootsOf(snippet), 1 + snippet.functions().size())
                        : 0));
        return checkConstants(rootsOf(snippet), entries, start, diagnostics);
    }

    /// Returns why the method of `function` cannot fit in a class file, or `null` if it can: too many local slots
    /// (milestone 4 design 7.11), or too much code.
    private static @Nullable String whyTooLarge(BoundFunction function, boolean metered) {
        var method = describe(function);
        var body = bodyOf(function);
        if (localSlots(function.parameters(), body, metered) > MAXIMUM_LOCAL_SLOTS) {
            return method + " needs more than " + MAXIMUM_LOCAL_SLOTS + " local slots";
        }
        if (!estimateOf(function, metered).fitsInOneMethod()) {
            return method + " generates too much code";
        }
        return null;
    }

    /// Returns the estimate of the code of the unmetered method of `function`.
    static CodeSizeEstimate estimateOf(BoundFunction function) {
        return estimateOf(function, false);
    }

    /// Returns the estimate of the code of the method of `function`, metered if `metered`.
    static CodeSizeEstimate estimateOf(BoundFunction function, boolean metered) {
        var body = bodyOf(function);
        var estimate = CodeSizeEstimate.of(body, peakSlots(function.parameters(), body), metered);
        return function.symbol().coroutine()
                ? estimate.plus(CodeSizeEstimate.coroutineOf(function, metered))
                : estimate;
    }

    /// Returns how a diagnostic names the method of `function`: `function 'f'`; `this statement` for the
    /// initialiser of a compound module variable, which lowering made a function of its own (milestone 4 design
    /// 7.6) and whose diagnostics are at its declaration, as for the initialiser of a scalar variable; `this
    /// lambda` for the method of a lambda (milestone 6 design 2.1), whose diagnostics are at its `fn`.
    private static String describe(BoundFunction function) {
        var name = function.symbol().qualifiedName();
        if (name.contains(ScriptStacks.LAMBDA_METHOD_INFIX)) {
            return "this lambda";
        }
        return name.startsWith(ScriptStacks.VARIABLE_INITIALIZER_PREFIX) ? "this statement" : "function '" + name + "'";
    }

    /// Returns the local slots a method with `parameters` and the code `body` uses at most: one per scalar local it
    /// declares, as if none were ever free again. That overestimates only a method whose code is too large anyway:
    /// every local is stored at least once, by an instruction of at least one byte. In a metered method, each loop
    /// adds the two locals of its chunks (milestone 8 design 4.2), and each assignment of a compound value the
    /// locals its sources may go through, two per scalar (design 9).
    static long localSlots(List<LocalVariable> parameters, BoundStatement body, boolean metered) {
        var slots = new long[] {0};
        for (var parameter : parameters) {
            slots[0] += slotSize(parameter);
        }
        new BoundTreeWalker(
                        statement -> slots[0] += declaredSlots(statement) + (metered ? meteredSlots(statement) : 0),
                        expression -> {})
                .walk(body);
        return slots[0];
    }

    /// Returns the local slots `statement` adds in a metered method besides those it declares: the two of a loop's
    /// chunks, and those the sources of an assignment of a compound value may go through.
    private static int meteredSlots(BoundStatement statement) {
        if (statement instanceof BoundStatement.Looping) {
            return 2;
        }
        return statement instanceof BoundStatement.ScalarAssignment assignment
                ? 2 * assignment.targets().size()
                : 0;
    }

    /// Returns the most local slots the method with `parameters` and the code `body` uses at once, as the code
    /// generator allocates them: the parameters and the pool of counted locals (milestone 5 design 5.4 rule
    /// 6) for the whole method, the locals each block declares until it ends, but a counted one, which takes
    /// its pool slot, and the bindings of a lowered `match` and the hidden locals of a collection loop until
    /// it ends.
    private static long peakSlots(List<LocalVariable> parameters, BoundStatement body) {
        var slots = new PeakSlots();
        for (var parameter : parameters) {
            slots.allocate(slotSize(parameter));
        }
        slots.allocate(CleanupHandlerEmitter.countedLocalsOf(body).size());
        new BoundTreeWalker(slots::visit, expression -> {}, slots).walk(body);
        return slots.peak;
    }

    /// Returns the slots of the locals `statement` itself declares.
    private static long declaredSlots(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.VariableDeclaration declaration -> slotSize(declaration.variable());
            case BoundStatement.MaterialisedCall call -> targetSlots(call.targets());
            case BoundStatement.LoweredMatch match -> matchSlots(match);
            case BoundStatement.CollectionLoop loop -> collectionLoopSlots(loop);
            default -> 0;
        };
    }

    /// Returns the slots of the locals a collection loop declares: its index, its length, the columns it hoists, and
    /// a map's `removed` array (milestone 5 design 5.2).
    private static long collectionLoopSlots(BoundStatement.CollectionLoop loop) {
        var removed = loop.storage().type() instanceof MapType ? 1L : 0L;
        return 2L + removed + CollectionLoopEmitter.hoistedColumns(loop).size();
    }

    /// Returns the slots of `targets`, the locals of a materialised call.
    private static long targetSlots(List<LocalVariable> targets) {
        var slots = 0L;
        for (var target : targets) {
            slots += slotSize(target);
        }
        return slots;
    }

    /// Returns the slots of the locals a lowered `match` declares: the scalars of its arms' bindings, and the index of
    /// the leaf of each guarded arm.
    private static long matchSlots(BoundStatement.LoweredMatch match) {
        var slots = 0L;
        for (var arm : match.arms()) {
            for (var binding : arm.bindings()) {
                for (var scalar : binding.scalars()) {
                    slots += slotSize(scalar);
                }
            }
            if (arm.guard() != null) {
                slots++;
            }
        }
        return slots;
    }

    private static int slotSize(LocalVariable local) {
        return JvmTypes.typeKindOf(local.type()).slotSize();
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

    /// Splits the statements into groups that each fit in one unmetered method, as
    /// [#splitIntoMethods(List, boolean)] does.
    static List<List<BoundStatement>> splitIntoMethods(List<BoundStatement> statements) {
        return splitIntoMethods(statements, false);
    }

    /// Splits the statements into groups that each fit in one method with short jumps, metered if `metered`, but
    /// for a statement too large for that, which gets a method of its own.
    static List<List<BoundStatement>> splitIntoMethods(List<BoundStatement> statements, boolean metered) {
        var groups = new ArrayList<List<BoundStatement>>();
        var currentGroup = new ArrayList<BoundStatement>();
        var currentBytes = CodeSizeEstimate.RETURN_BYTES;
        for (var statement : statements) {
            var statementBytes = CodeSizeEstimate.of(statement, metered).shortJumpBytes();
            var groupIsFull = currentBytes + statementBytes > CodeSizeEstimate.SHORT_JUMP_CODE_LIMIT
                    || currentGroup.size() == MAXIMUM_STATEMENTS_PER_METHOD;
            if (groupIsFull && !currentGroup.isEmpty()) {
                groups.add(currentGroup);
                currentGroup = new ArrayList<>();
                currentBytes = CodeSizeEstimate.RETURN_BYTES;
            }
            currentGroup.add(statement);
            currentBytes += statementBytes;
        }
        groups.add(currentGroup);
        return groups;
    }

    /// Returns the estimated size of the code of `statement` with short jumps, never less than its real size when
    /// that is at most 32767 bytes.
    static int estimateBytes(BoundStatement statement) {
        return CodeSizeEstimate.of(statement).shortJumpBytes();
    }

    /// Returns the constant-pool entries that metering adds to the class of `module` when `metered`, none
    /// otherwise.
    private static long meterEntries(BoundModule module, boolean metered) {
        if (!metered) {
            return 0;
        }
        var methods = module.functions().size()
                + splitIntoMethods(module.statements(), true).size();
        return meterEntries(rootsOf(module), methods);
    }

    /// Returns the constant-pool entries that metering adds to a unit whose code is `roots` and that has `methods`
    /// methods: the meter's, those of each method, and the constant of the weight of each charge point.
    private static long meterEntries(List<BoundStatement> roots, int methods) {
        var entries = new long[] {METER_ENTRIES + (long) METERED_ENTRIES_PER_METHOD * methods};
        var walker = new BoundTreeWalker(statement -> entries[0] += chargePoints(statement), expression -> {});
        roots.forEach(walker::walk);
        return entries[0];
    }

    /// Returns how many charges, each with a constant, `statement` itself may emit in a metered method.
    private static int chargePoints(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.Looping _, BoundStatement.Return _ -> 1;
            case BoundStatement.If ifStatement -> ifStatement.arms().size() + 1;
            case BoundStatement.LoweredMatch match -> match.arms().size() + 1;
            default -> 0;
        };
    }

    /// Returns the estimated number of constant-pool entries of the class of `module`, compiled for an engine whose
    /// declared classes are `javaClasses`, never less than the real number.
    static int estimateConstantPoolEntries(BoundModule module, JavaClasses javaClasses) {
        var parameters = new ArrayList<LocalVariable>();
        for (var function : module.functions()) {
            parameters.addAll(function.parameters());
        }
        var methodEntries = (long) ENTRIES_PER_METHOD
                        * splitIntoMethods(module.statements()).size()
                + (long) ENTRIES_PER_FUNCTION * module.functions().size();
        return estimateConstantPoolEntries(
                rootsOf(module), module.moduleName(), methodEntries, parameters, javaClasses);
    }

    /// Returns the estimated number of constant-pool entries of the class of `snippet`, never less than the real
    /// number: its method and those of its direct lambdas count like functions'.
    static int estimateConstantPoolEntries(BoundSnippet snippet, JavaClasses javaClasses) {
        var parameters = new ArrayList<LocalVariable>();
        for (var function : snippet.functions()) {
            parameters.addAll(function.parameters());
        }
        var methodEntries =
                (long) ENTRIES_PER_FUNCTION * (1 + snippet.functions().size());
        return estimateConstantPoolEntries(
                rootsOf(snippet), ScriptStacks.SNIPPET_NAME, methodEntries, parameters, javaClasses);
    }

    /// Returns the estimated number of constant-pool entries of the class of the unit `unitName` whose code is
    /// `roots`, with `methodEntries` entries for its methods besides the module variables' initialisers, and the
    /// parameters of its functions.
    private static int estimateConstantPoolEntries(
            List<BoundStatement> roots,
            String unitName,
            long methodEntries,
            List<LocalVariable> parameters,
            JavaClasses javaClasses) {
        var uses = new ConstantPoolUses(unitName, parameters, javaClasses);
        var collector = new BoundTreeWalker(uses::collect, uses::collect);
        roots.forEach(collector::walk);
        return Math.toIntExact(FIXED_CONSTANT_ENTRIES + methodEntries + uses.entries());
    }

    /// Returns the modified UTF-8 bytes of the distinct string constants of the code `roots`: its literals, the
    /// values of the constants it uses, and the literals and bounds of its `string` patterns.
    private static long stringBytes(List<BoundStatement> roots) {
        var strings = new HashSet<String>();
        Consumer<BoundStatement> patternStrings = statement -> {
            if (statement instanceof BoundStatement.LoweredMatch match) {
                collectPatternStrings(match.tree(), strings);
            }
        };
        var collector = new BoundTreeWalker(patternStrings, expression -> {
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

    /// Adds the literals and the bounds of the `string` tests of `tree` to `strings`.
    private static void collectPatternStrings(DecisionTree tree, Set<String> strings) {
        Deque<DecisionTree> pending = new ArrayDeque<>();
        pending.push(tree);
        while (!pending.isEmpty()) {
            var node = pending.pop();
            if (node instanceof DecisionTree.StringSwitch stringSwitch) {
                strings.addAll(stringSwitch.cases().keySet());
            } else if (node instanceof DecisionTree.StringRangeTest rangeTest) {
                strings.add(rangeTest.low());
                strings.add(rangeTest.high());
            }
            for (var child : node.children()) {
                pending.push(child);
            }
        }
    }

    /// Returns the code of `module`: its top-level statements, then its functions' bodies.
    private static List<BoundStatement> rootsOf(BoundModule module) {
        var roots = new ArrayList<>(module.statements());
        for (var function : module.functions()) {
            roots.add(bodyOf(function));
        }
        return roots;
    }

    /// Returns the code of `snippet`: its body, then its direct lambdas' bodies.
    private static List<BoundStatement> rootsOf(BoundSnippet snippet) {
        var roots = new ArrayList<BoundStatement>();
        roots.add(bodyOf(snippet));
        for (var function : snippet.functions()) {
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
            case BoundExpression.LongLiteral literal -> constants.add(literal.value());
            case BoundExpression.StringLiteral literal -> constants.add(literal.value());
            default -> {
                // Booleans use no constant-pool entry, and other nodes are not constants.
            }
        }
    }

    /// What the code of a class puts in its constant pool, collected node by node.
    private static final class ConstantPoolUses {

        private final Set<Object> constants = new HashSet<>();
        private int localCount;
        private int initializerMethodCount;
        private boolean usesRegisters;

        /// Each module or global variable the code uses has one linkage constant, however often it is used.
        private final Set<ModuleVariableSymbol> linkedVariables =
                Collections.newSetFromMap(new IdentityHashMap<ModuleVariableSymbol, Boolean>());

        private final Set<String> linkedGlobals = new HashSet<>();

        /// The scalars of global variables of struct types whose cells the code uses, each a linkage constant.
        private final Set<GlobalScalar> linkedGlobalScalars = new HashSet<>();

        private final Set<String> calledHostFunctions = new HashSet<>();

        /// The functions of other modules the code calls, each through a script call site of its own.
        private final Set<FunctionSymbol> calledScriptFunctions =
                Collections.newSetFromMap(new IdentityHashMap<FunctionSymbol, Boolean>());

        /// The functions of the module taken as values, each a linkage constant (milestone 6 design 2.2).
        private final Set<ValueFunction> linkedFunctions = new HashSet<>();

        private final Set<Class<?>> linkedAdapters = new HashSet<>();

        /// The paths of the events the unit subscribes to, each the linkage constant of its subscriber.
        private final Set<String> linkedSubscribers = new HashSet<>();

        /// The function types of the calls through values, each an `invokeExact` descriptor.
        private final Set<FunctionType> calledFunctionTypes = new HashSet<>();
        private final Set<JavaMember> javaMembers = new HashSet<>();

        /// The record components whose accessors the code calls (milestone 4 design 8.2), each a member reference.
        private final Set<RecordComponent> recordAccessors = new HashSet<>();

        /// The records whose canonical constructors the code calls (milestone 4 design 8.2), each a member reference.
        private final Set<Class<?>> recordConstructors = new HashSet<>();

        /// The members of the compiler runtime that the tests of lowered matches call.
        private final Set<CompilerRuntime.RuntimeMember> runtimeMembers = new HashSet<>();

        /// The helpers of collection types the code calls, and those they call. Only counted, never iterated.
        private final CollectionHelpers helpers = new CollectionHelpers(new Layouts());

        /// The exception mapping constants of the materialised calls (milestone 4 design 7.8).
        private final Set<MappingConstant> mappingConstants = new HashSet<>();

        /// The classes the code casts to, the owners of the Java members it references, and the classes of
        /// its reference values, parameters and locals, which stack map frames name even if nothing casts
        /// to them.
        private final Set<ClassDesc> classes = new HashSet<>();

        private final JavaClasses javaClasses;

        /// The name of the unit whose class it is, which calls the functions of other modules through script call
        /// sites.
        private final String unitName;

        ConstantPoolUses(String unitName, List<LocalVariable> parameters, JavaClasses javaClasses) {
            this.unitName = unitName;
            this.javaClasses = javaClasses;
            parameters.forEach(this::addLocal);
        }

        void collect(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.VariableDeclaration declaration -> addLocal(declaration.variable());
                case BoundStatement.ModuleVariableDeclaration declaration -> {
                    initializerMethodCount++;
                    linkedVariables.add(declaration.variable());
                }
                case BoundStatement.ModuleVariableStore store -> linkedVariables.add(store.variable());
                case BoundStatement.GlobalVariableStore store -> linkedGlobals.add(store.path());
                case BoundStatement.JavaFieldStore store -> addJavaMember(store.field());
                case BoundStatement.ScalarAssignment assignment -> collectCells(assignment.targets());
                case BoundStatement.RegisterWrite _ -> usesRegisters = true;
                case BoundStatement.MaterialisedCall call -> collectMaterialised(call);
                case BoundStatement.LoweredMatch match -> collectMatch(match);
                case BoundStatement.CollectionLoop loop -> addLocal(loop.index());
                default -> {
                    // Other statements add no entries of their own.
                }
            }
        }

        void collect(BoundExpression expression) {
            addValueClass(expression.type());
            switch (expression) {
                case BoundExpression.ModuleVariableRead _,
                        BoundExpression.GlobalVariableRead _,
                        BoundExpression.HostArrayRead _ -> collectVariableRead(expression);
                case BoundExpression.GlobalScalarRead read -> {
                    linkedGlobalScalars.add(read.scalar());
                    addClass(VariableEmitter.castClassOf(read.type()));
                }
                case BoundExpression.HostFunctionCall _, BoundExpression.Call _, BoundExpression.SubscriptionCall _ ->
                    collectCall(expression);
                case BoundExpression.FunctionConstant _,
                        BoundExpression.ValueCall _,
                        BoundExpression.NewFunctionValue _,
                        BoundExpression.CaptureRead _,
                        BoundExpression.JavaCallback _ -> collectFunctionUse(expression);
                case BoundExpression.HelperCall call -> collectHelper(call);
                case BoundExpression.RegisterRead _ -> usesRegisters = true;
                case BoundExpression.JavaNew construction -> addJavaMember(construction.constructor());
                case BoundExpression.JavaCall call -> {
                    addJavaMember(call.method());
                    addClass(JavaEmitter.castClassOf(call.method().result().descriptor(), call.heldValueType()));
                }
                case BoundExpression.JavaFieldRead read -> {
                    addJavaMember(read.field());
                    addClass(JavaEmitter.castClassOf(read.field().descriptor(), read.heldType()));
                }
                case BoundExpression.RecordAccessor accessor -> {
                    var component = accessor.component();
                    recordAccessors.add(component);
                    classes.add(
                            component.getDeclaringRecord().describeConstable().orElseThrow());
                    var componentType = component.getType().describeConstable().orElseThrow();
                    addClass(JavaEmitter.castClassOf(componentType, accessor.type()));
                }
                case BoundExpression.RecordConstruction construction -> {
                    recordConstructors.add(construction.recordClass());
                    classes.add(construction.recordClass().describeConstable().orElseThrow());
                }
                default -> collectConstant(expression, constants);
            }
        }

        /// Collects the call site of a call of a host function or of a function of another module, which each
        /// function has one of however often it is called, or what a subscription or a cancellation uses; a
        /// call of the module's own function adds nothing.
        private void collectCall(BoundExpression call) {
            if (call instanceof BoundExpression.SubscriptionCall subscription) {
                collectSubscriptionCall(subscription);
            } else if (call instanceof BoundExpression.HostFunctionCall hostCall) {
                calledHostFunctions.add(hostCall.path());
            } else if (call instanceof BoundExpression.Call scriptCall && isOtherModules(scriptCall.function())) {
                calledScriptFunctions.add(scriptCall.function());
            }
        }

        /// Collects the subscriber of the event a subscription names, a linkage constant per event, with
        /// `subscribe`, or the `cancel` of a cancellation (milestone 6 design 9.3).
        private void collectSubscriptionCall(BoundExpression.SubscriptionCall call) {
            if (call.member() == BoundExpression.SubscriptionMember.SUBSCRIBE) {
                linkedSubscribers.add(call.eventPath());
                runtimeMembers.add(CompilerRuntime.EVENT_SUBSCRIBER_SUBSCRIBE);
            } else {
                runtimeMembers.add(CompilerRuntime.SUBSCRIPTION_CANCEL);
            }
        }

        /// Returns whether `function` is one of another module than the unit's.
        private boolean isOtherModules(FunctionSymbol function) {
            var module = function.module();
            return module != null && !module.equals(unitName);
        }

        /// Collects the linkage constant of a function taken as a value, the `invokeExact` of a call through a
        /// value of its function type, with `FunctionValue.target()` and the class `MethodHandle` (milestone 6
        /// design 2.2, 2.3), the slot of a lambda that captures with `newValue`, the `init` writes and the
        /// borrow checker's record of its captures, the accessor of a capture read with the borrow checker's
        /// check (design 2.1), or the converter of a conversion to a host functional interface, a linkage
        /// constant, with `toJava`, the interface being the expression's class (design 5.2).
        private void collectFunctionUse(BoundExpression expression) {
            switch (expression) {
                case BoundExpression.FunctionConstant constant -> linkedFunctions.add(constant.function());
                case BoundExpression.ValueCall call -> {
                    calledFunctionTypes.add(call.functionType());
                    runtimeMembers.add(CompilerRuntime.FUNCTION_VALUE_TARGET);
                    classes.add(ConstantDescs.CD_MethodHandle);
                }
                case BoundExpression.NewFunctionValue value -> {
                    linkedFunctions.add(value.lambda());
                    classes.add(CompilerRuntime.FUNCTION_SLOT);
                    runtimeMembers.addAll(List.of(
                            value.scoped()
                                    ? CompilerRuntime.PIN_STACK_PUSH_SCOPED
                                    : CompilerRuntime.FUNCTION_SLOT_NEW_VALUE,
                            CompilerRuntime.FUNCTION_VALUE_INIT_INT,
                            CompilerRuntime.FUNCTION_VALUE_INIT_FLOAT,
                            CompilerRuntime.FUNCTION_VALUE_INIT_REFERENCE,
                            CompilerRuntime.BORROW_CHECKS_RECORD_CAPTURES));
                }
                case BoundExpression.CaptureRead read -> {
                    runtimeMembers.add(LambdaEmitter.accessorOf(read.kind()));
                    runtimeMembers.add(CompilerRuntime.BORROW_CHECKS_CHECK_CAPTURE);
                }
                case BoundExpression.JavaCallback callback -> {
                    linkedAdapters.add(callback.type().declaredClass().javaClass());
                    runtimeMembers.add(CompilerRuntime.JAVA_ADAPTER_TO_JAVA);
                }
                default -> throw new IllegalArgumentException("not a use of a function: " + expression);
            }
        }

        /// Collects the linkage constant of the module variable, global variable or host array `read` reads, and the
        /// class its value is cast to.
        private void collectVariableRead(BoundExpression read) {
            switch (read) {
                case BoundExpression.ModuleVariableRead variable -> linkedVariables.add(variable.variable());
                case BoundExpression.GlobalVariableRead variable -> linkedGlobals.add(variable.path());
                case BoundExpression.HostArrayRead hostArray -> linkedGlobals.add(hostArray.path());
                default -> throw new IllegalArgumentException("not a read of a variable: " + read);
            }
            addClass(VariableEmitter.castClassOf(read.type()));
        }

        /// Collects the helper `call` calls, a method with those it calls in turn (milestone 5 design 5.3), the runtime
        /// members helpers may call, and the class of the `String` arrays of text helpers.
        private void collectHelper(BoundExpression.HelperCall call) {
            helpers.nameOf(call.helper(), call.collectionType());
            runtimeMembers.addAll(HELPER_MEMBERS);
            classes.add(ConstantDescs.CD_String.arrayType());
        }

        /// Collects the hidden locals a materialised call stores, the linkage constant of its exception mapping,
        /// and the class its error is cast to.
        private void collectMaterialised(BoundStatement.MaterialisedCall call) {
            call.targets().forEach(this::addLocal);
            mappingConstants.add(call.mapping());
            classes.add(CompilerRuntime.EXCEPTION_MAPPING);
            if (call.call().type() instanceof ResultType(var _, JavaClassType errorType)) {
                classes.add(JvmTypes.descriptorOf(errorType));
            }
        }

        /// Collects the retain and the release of `binding`, when one of its scalars is counted.
        private void collectCountedBinding(BoundStatement.LoweredMatch.ArmBinding binding) {
            for (var scalar : binding.scalars()) {
                if (scalar.isCounted()) {
                    runtimeMembers.add(CompilerRuntime.COLUMN_STORAGE_RETAIN);
                    runtimeMembers.add(CompilerRuntime.COLUMN_STORAGE_RELEASE);
                }
            }
        }

        /// Collects the variables the arms of a lowered `match` bind, the retain and the release of its counted
        /// bindings, the bounds and literals its tests load, which may be constants of the pool, the runtime
        /// methods its `f32` and `string` tests call, the classes its type tests name and the enum constants
        /// its enum tests read.
        private void collectMatch(BoundStatement.LoweredMatch match) {
            for (var arm : match.arms()) {
                for (var binding : arm.bindings()) {
                    binding.scalars().forEach(this::addLocal);
                    collectCountedBinding(binding);
                }
            }
            Deque<DecisionTree> pending = new ArrayDeque<>();
            pending.push(match.tree());
            while (!pending.isEmpty()) {
                var tree = pending.pop();
                collectTest(tree);
                for (var child : tree.children()) {
                    pending.push(child);
                }
            }
        }

        /// Collects what the test of `tree`'s own node puts in the pool.
        private void collectTest(DecisionTree tree) {
            switch (tree) {
                case DecisionTree.IntRangeTest rangeTest -> {
                    constants.add(rangeTest.low());
                    constants.add(rangeTest.high());
                }
                case DecisionTree.TypeTest typeTest ->
                    classes.add(typeTest.type().javaClass().describeConstable().orElseThrow());
                case DecisionTree.EnumTest enumTest ->
                    addJavaMember(javaClasses
                            .model(enumTest.enumClass())
                            .field(enumTest.constant())
                            .orElseThrow());
                case DecisionTree.LongRangeTest rangeTest -> {
                    constants.add(rangeTest.low());
                    constants.add(rangeTest.high());
                }
                case DecisionTree.FloatTest floatTest -> collectFloatCheck(floatTest.check());
                case DecisionTree.StringSwitch stringSwitch -> {
                    constants.addAll(stringSwitch.cases().keySet());
                    runtimeMembers.add(CompilerRuntime.STRING_EQUALS);
                    runtimeMembers.add(CompilerRuntime.STRING_HASH_CODE);
                }
                case DecisionTree.StringRangeTest rangeTest -> {
                    constants.add(rangeTest.low());
                    constants.add(rangeTest.high());
                    runtimeMembers.add(CompilerRuntime.STRING_COMPARE_TO);
                }
                default -> {
                    // Other tests put nothing in the pool.
                }
            }
        }

        /// Collects the literals an `f32` test loads and the method an identity test calls.
        private void collectFloatCheck(DecisionTree.FloatCheck check) {
            switch (check) {
                case DecisionTree.FloatCheck.Equals(var value) -> constants.add(value);
                case DecisionTree.FloatCheck.Identical(var value) -> {
                    constants.add(value);
                    runtimeMembers.add(CompilerRuntime.FLOATS_IDENTICAL);
                }
                case DecisionTree.FloatCheck.InRange range -> {
                    constants.add(range.low());
                    constants.add(range.high());
                }
                case DecisionTree.FloatCheck.IsNaN _ -> {
                    // A NaN test compares the value with itself.
                }
            }
        }

        /// Collects the module variables and the scalars of global variables whose cells `targets` stores into.
        private void collectCells(List<ScalarPlace> targets) {
            for (var target : targets) {
                if (target instanceof ScalarPlace.CellPlace(var variable)) {
                    linkedVariables.add(variable);
                } else if (target instanceof ScalarPlace.GlobalCellPlace(var scalar)) {
                    linkedGlobalScalars.add(scalar);
                }
            }
        }

        private void addJavaMember(JavaMember member) {
            javaMembers.add(member);
            classes.add(JavaEmitter.ownerOf(member));
        }

        /// Counts `local`, described in the `LocalVariableTable`, and the class of its values.
        private void addLocal(LocalVariable local) {
            localCount++;
            addValueClass(local.type());
        }

        /// Adds the JVM class of the values of `type`, if they are references; for a mapped call's result, the
        /// class of its value.
        private void addValueClass(Type type) {
            var valueType = type instanceof ResultType result ? result.valueType() : type;
            // A call of a function returning a compound value: its scalars' classes are those of the locals that
            // hold them.
            if (Layouts.isCompound(valueType)) {
                return;
            }
            if (JvmTypes.typeKindOf(valueType) == TypeKind.REFERENCE) {
                classes.add(JvmTypes.descriptorOf(valueType));
            }
        }

        private void addClass(@Nullable ClassDesc type) {
            if (type != null) {
                classes.add(type);
            }
        }

        /// Returns the classes of [#classes] and, for each, its superclasses in the engine's stack map
        /// hierarchy: where two paths meet, a frame names the nearest common superclass of the classes that a
        /// local or a stack slot holds on each, which the code may name nowhere else.
        private Set<ClassDesc> framedClasses() {
            var framed = new HashSet<>(classes);
            for (var type : classes) {
                framed.addAll(javaClasses.stackMapSuperclasses(type));
            }
            return framed;
        }

        /// Returns the estimated number of entries of what was collected.
        long entries() {
            var stringCount =
                    constants.stream().filter(String.class::isInstance).count();
            var longCount = constants.stream().filter(Long.class::isInstance).count();
            var otherCount = constants.size() - stringCount - longCount;
            // A `long` constant takes two entries of the pool (JVMS 4.4.5).
            return ENTRIES_PER_STRING * stringCount
                    + 2 * longCount
                    + otherCount
                    + (long) ENTRIES_PER_FUNCTION * initializerMethodCount
                    + (long) ENTRIES_PER_FUNCTION * helpers.count()
                    + (long) ENTRIES_PER_LINKAGE_CONSTANT
                            * (linkedVariables.size()
                                    + linkedGlobals.size()
                                    + linkedGlobalScalars.size()
                                    + mappingConstants.size()
                                    + linkedFunctions.size()
                                    + linkedAdapters.size()
                                    + linkedSubscribers.size())
                    + (long) ENTRIES_PER_HOST_FUNCTION * calledHostFunctions.size()
                    + (long) ENTRIES_PER_SCRIPT_CALL_SITE * calledScriptFunctions.size()
                    + (long) ENTRIES_PER_VALUE_CALL_TYPE * calledFunctionTypes.size()
                    + (long) ENTRIES_PER_JAVA_MEMBER
                            * (javaMembers.size() + recordAccessors.size() + recordConstructors.size())
                    + (long) ENTRIES_PER_RUNTIME_MEMBER * runtimeMembers.size()
                    + (long) ENTRIES_PER_CLASS * framedClasses().size()
                    + (long) ENTRIES_PER_LOCAL * localCount
                    + (usesRegisters ? REGISTER_ENTRIES : 0);
        }
    }

    /// Follows the local slots the code of a method allocates, scope by scope, and the most it holds at once.
    private static final class PeakSlots implements BoundTreeWalker.Scopes {

        /// The slots allocated when each enclosing scope started, the innermost first.
        private final Deque<Long> starts = new ArrayDeque<>();

        private long current;
        private long peak;

        void allocate(long slots) {
            current += slots;
            peak = Math.max(peak, current);
        }

        void visit(BoundStatement statement) {
            switch (statement) {
                case BoundStatement.VariableDeclaration declaration
                when !declaration.variable().isCounted() -> allocate(slotSize(declaration.variable()));
                case BoundStatement.MaterialisedCall call -> allocate(targetSlots(call.targets()));
                case BoundStatement.LoweredMatch match -> {
                    enterBlock();
                    allocate(matchSlots(match));
                }
                case BoundStatement.CollectionLoop loop -> {
                    enterBlock();
                    allocate(collectionLoopSlots(loop));
                }
                default -> {
                    // It declares no local, or one in the pool.
                }
            }
        }

        @Override
        public void enterBlock() {
            starts.push(current);
        }

        @Override
        public void exitBlock() {
            current = starts.pop();
        }

        /// Ends the scope of a lowered `match` or a collection loop, which [#visit] started.
        @Override
        public void exitStatement(BoundStatement statement) {
            if (statement instanceof BoundStatement.LoweredMatch
                    || statement instanceof BoundStatement.CollectionLoop) {
                exitBlock();
            }
        }
    }
}
