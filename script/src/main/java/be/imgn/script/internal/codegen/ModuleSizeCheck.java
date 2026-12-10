package be.imgn.script.internal.codegen;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.JavaMember;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundCondition;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundFunction;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundModule;
import be.imgn.script.internal.semantics.BoundSnippet;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.LocalVariable;
import be.imgn.script.internal.semantics.MappingConstant;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.ModifiedUtf8;
import be.imgn.script.internal.syntax.SourceSpan;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/// Keeps generated classes inside the JVM's limits (`docs/design/03-05-emitter.md` 3.5): a method has at most
/// 64 KiB of code and 65535 local slots, and a class at most 65535 constant-pool entries.
///
/// The module initialiser is split into several methods, each holding a group of statements whose code is estimated
/// to stay well below the limit. The estimate is deliberately generous: every node of the bound tree is counted as
/// [#BYTES_PER_NODE] bytes, more than any node emits; a scalar assignment counts as a node, and each of its sources
/// as another. A single statement or function too large for one method, a function or snippet with too many local
/// slots (its struct locals take one slot per scalar), or a module with too many constants or too much constant
/// text, is reported as a diagnostic, never as a JVM error.
public final class ModuleSizeCheck {

    /// More bytes than the code of any bound node: the largest, a string ordering, emits eleven (checked by
    /// `ModuleSizeCheckTest`).
    private static final int BYTES_PER_NODE = 16;

    /// The bytes a Java method or constructor call may emit beyond [#BYTES_PER_NODE] (milestone 3 design 7.7): its
    /// invoke instruction (five bytes for `invokeinterface`), the cast and the null check of its result, the jump
    /// over its handler and the handler, at most 19 bytes in all (checked by `ModuleSizeCheckTest`).
    private static final int JAVA_CALL_ALLOWANCE = 16;

    /// The bytes an arm of an `if let` (milestone 3 design 4.6) emits beyond [#BYTES_PER_NODE] for its `if`: the
    /// store and load of its hidden variable, the load of the scrutinee and its store in the binding, four
    /// bytes each at most (with `wide`), and its `ifnull`: at most 19 bytes in all (checked by
    /// `ModuleSizeCheckTest`).
    private static final int IF_LET_ALLOWANCE = 20;

    /// The bytes an arm of an `if let` over a call that maps exceptions to results (milestone 3 design 7.5) emits
    /// beyond [#IF_LET_ALLOWANCE] and the call's own: the test of the mapping in its handler (`dup`, `ldc_w`,
    /// `swap`, `invokevirtual`, `ifeq`: 11 bytes), the conversion of the error (3), its store (4 at most, with
    /// `wide`) and the jump (3), at most 21 bytes in all (checked by `ModuleSizeCheckTest`).
    private static final int MAPPED_HANDLER_ALLOWANCE = 24;

    /// The bytes a transfer through a return register (milestone 4 design 7.4) emits beyond [#BYTES_PER_NODE]: the
    /// registers' `ldc_w`, the index's `bipush`, the accessor's `invokevirtual`, a `checkcast` and the store
    /// or load of its local, at most 15 bytes in all (milestone 4 design 7.11).
    private static final int REGISTER_TRANSFER_ALLOWANCE = 16;

    /// The bytes the store of one scalar of a whole-value assignment in a module variable's cell emits beyond its
    /// source's node (milestone 4 design 7.6): the cell's `ldc_w` and the `invokevirtual` of its setter, 6 bytes.
    private static final int CELL_STORE_ALLOWANCE = 8;

    /// The bytes a switch value (milestone 4 design 7.5, rule 5) emits beyond [#BYTES_PER_NODE] and its cases' nodes:
    /// its `tableswitch` without the jump offsets of its cases, at most 3 bytes of padding and 13 more.
    private static final int SWITCH_ALLOWANCE = 16;

    /// The bytes each case of a switch value emits beyond its node: its jump offset in the `tableswitch` and its
    /// `goto` to the end, 7 bytes.
    private static final int SWITCH_CASE_ALLOWANCE = 8;

    /// The most local slots a JVM method can use (JVMS 4.7.3, `max_locals`).
    private static final int MAXIMUM_LOCAL_SLOTS = 65_535;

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
    /// name and its descriptor, and one more. Its owner class is counted as a referenced class.
    private static final int ENTRIES_PER_JAVA_MEMBER = 5;

    /// Pool entries of a string constant: the string and its UTF-8 text.
    private static final int ENTRIES_PER_STRING = 2;

    /// The most modified UTF-8 bytes the distinct string constants of a class may take in total (design 3.2), so that
    /// the Class-File API never has to build an unreasonably large class.
    private static final long MAXIMUM_STRING_BYTES = 8L << 20;

    private ModuleSizeCheck() {}

    /// Reports statements and modules that cannot fit in a class file, compiled for an engine whose declared
    /// classes are `javaClasses`; returns whether the module fits.
    public static boolean check(BoundModule module, JavaClasses javaClasses, DiagnosticBag diagnostics) {
        var fits = true;
        for (var statement : module.statements()) {
            if (estimateBytes(statement) > METHOD_CODE_BUDGET) {
                diagnostics.report(
                        DiagnosticCode.MODULE_TOO_LARGE, statement.span(), "this statement generates too much code");
                fits = false;
            }
        }
        for (var function : module.functions()) {
            var reason = whyTooLarge(function);
            if (reason != null) {
                diagnostics.report(
                        DiagnosticCode.MODULE_TOO_LARGE, function.symbol().nameSpan(), reason);
                fits = false;
            }
        }
        return fits
                && checkConstants(
                        rootsOf(module),
                        estimateConstantPoolEntries(module, javaClasses),
                        SourceSpan.emptyAt(0),
                        diagnostics);
    }

    /// Reports a snippet that cannot fit in a class file (milestone 2 design 6.2, plan amendment 26): its one method
    /// is estimated like a function's, and the diagnostics are at the snippet's start; returns whether it fits.
    public static boolean check(BoundSnippet snippet, JavaClasses javaClasses, DiagnosticBag diagnostics) {
        var body = bodyOf(snippet);
        var start = SourceSpan.emptyAt(snippet.body().span().start());
        if (localSlots(List.of(), body) > MAXIMUM_LOCAL_SLOTS) {
            var reason = "the snippet needs more than " + MAXIMUM_LOCAL_SLOTS + " local slots";
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, start, reason);
            return false;
        }
        if (estimateBytes(body) > METHOD_CODE_BUDGET) {
            diagnostics.report(DiagnosticCode.MODULE_TOO_LARGE, start, "the snippet generates too much code");
            return false;
        }
        return checkConstants(List.of(body), estimateConstantPoolEntries(snippet, javaClasses), start, diagnostics);
    }

    /// Returns why the method of `function` cannot fit in a class file, or `null` if it can: too many local slots
    /// (milestone 4 design 7.11), or too much code.
    private static @Nullable String whyTooLarge(BoundFunction function) {
        var method = describe(function);
        var body = bodyOf(function);
        if (localSlots(function.parameters(), body) > MAXIMUM_LOCAL_SLOTS) {
            return method + " needs more than " + MAXIMUM_LOCAL_SLOTS + " local slots";
        }
        if (estimateBytes(body) > METHOD_CODE_BUDGET) {
            return method + " generates too much code";
        }
        return null;
    }

    /// Returns how a diagnostic names the method of `function`: `function 'f'`, or `this statement` for the initialiser
    /// of a compound module variable, which lowering made a function of its own (milestone 4 design 7.6) and whose
    /// diagnostics are at its declaration, as for the initialiser of a scalar variable.
    private static String describe(BoundFunction function) {
        var name = function.symbol().qualifiedName();
        return name.startsWith(ScriptStacks.VARIABLE_INITIALIZER_PREFIX) ? "this statement" : "function '" + name + "'";
    }

    /// Returns the local slots a method with `parameters` and the code `body` uses at most: one per scalar local it
    /// declares, as if none were ever free again. That overestimates only a method whose code is too large anyway:
    /// every local is stored at least once, by an instruction of at least one byte.
    private static long localSlots(List<LocalVariable> parameters, BoundStatement body) {
        var slots = new long[] {0};
        for (var parameter : parameters) {
            slots[0] += slotSize(parameter);
        }
        new BoundTreeWalker(
                        statement -> slots[0] += declaredSlots(statement),
                        expression -> slots[0] += declaredSlots(expression))
                .walk(body);
        return slots[0];
    }

    /// Returns the slots of the locals `statement` itself declares.
    private static long declaredSlots(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.VariableDeclaration declaration -> slotSize(declaration.variable());
            case BoundStatement.If ifStatement -> bindingSlots(ifStatement.arms());
            default -> 0;
        };
    }

    /// Returns the slots of the locals `expression` itself declares.
    private static long declaredSlots(BoundExpression expression) {
        return expression instanceof BoundExpression.IfValue ifValue ? bindingSlots(ifValue.arms()) : 0;
    }

    /// Returns the slots of the locals the `if let` arms among `arms` declare: the scrutinee's hidden local and the
    /// binding.
    private static long bindingSlots(List<BoundIfArm> arms) {
        var slots = 0L;
        for (var arm : arms) {
            if (arm.condition() instanceof BoundCondition.NonNullMatch match) {
                slots += slotSize(match.scrutinee());
            }
            var binding = arm.condition().binding();
            if (binding != null) {
                slots += slotSize(binding);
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
        var bytes = new int[1];
        new BoundTreeWalker(node -> bytes[0] += nodeBytes(node), expression -> bytes[0] += estimateBytes(expression))
                .walk(statement);
        return bytes[0];
    }

    /// Returns the estimated size of the code of `expression` itself, without its operands.
    private static int estimateBytes(BoundExpression expression) {
        return switch (expression) {
            case BoundExpression.JavaNew _, BoundExpression.JavaCall _ -> BYTES_PER_NODE + JAVA_CALL_ALLOWANCE;
            case BoundExpression.IfValue ifValue -> BYTES_PER_NODE + armBytes(ifValue.arms());
            case BoundExpression.RegisterRead _ -> BYTES_PER_NODE + REGISTER_TRANSFER_ALLOWANCE;
            case BoundExpression.SwitchValue switchValue ->
                BYTES_PER_NODE
                        + SWITCH_ALLOWANCE
                        + SWITCH_CASE_ALLOWANCE * switchValue.cases().size();
            default -> BYTES_PER_NODE;
        };
    }

    /// Returns the estimated size of the code of `statement` itself, without its parts.
    private static int nodeBytes(BoundStatement statement) {
        return switch (statement) {
            case BoundStatement.If ifStatement -> BYTES_PER_NODE + armBytes(ifStatement.arms());
            case BoundStatement.RegisterWrite _ -> BYTES_PER_NODE + REGISTER_TRANSFER_ALLOWANCE;
            case BoundStatement.ScalarAssignment assignment ->
                BYTES_PER_NODE + CELL_STORE_ALLOWANCE * cellCount(assignment.targets());
            default -> BYTES_PER_NODE;
        };
    }

    /// Returns how many of `targets` are cells of module variables.
    private static int cellCount(List<ScalarPlace> targets) {
        var count = 0;
        for (var target : targets) {
            if (target instanceof ScalarPlace.CellPlace) {
                count++;
            }
        }
        return count;
    }

    /// Returns the bytes the `if let` arms among `arms` emit beyond the nodes of their conditions and blocks.
    private static int armBytes(List<BoundIfArm> arms) {
        return IF_LET_ALLOWANCE * letArmCount(arms) + MAPPED_HANDLER_ALLOWANCE * resultArmCount(arms);
    }

    /// Returns how many of `arms` are arms of an `if let` over a call that maps exceptions to results.
    private static int resultArmCount(List<BoundIfArm> arms) {
        return count(arms, condition -> condition instanceof BoundCondition.ResultMatch);
    }

    /// Returns how many of `arms` are arms of an `if let`.
    private static int letArmCount(List<BoundIfArm> arms) {
        return count(arms, condition -> !(condition instanceof BoundCondition.BooleanCondition));
    }

    /// Returns how many of `arms` have a condition that `test` accepts.
    private static int count(List<BoundIfArm> arms, Predicate<BoundCondition> test) {
        var count = 0;
        for (var arm : arms) {
            if (test.test(arm.condition())) {
                count++;
            }
        }
        return count;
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
        return estimateConstantPoolEntries(rootsOf(module), methodEntries, parameters, javaClasses);
    }

    /// Returns the estimated number of constant-pool entries of the class of `snippet`, never less than the real
    /// number: its one method counts like a function's.
    static int estimateConstantPoolEntries(BoundSnippet snippet, JavaClasses javaClasses) {
        return estimateConstantPoolEntries(List.of(bodyOf(snippet)), ENTRIES_PER_FUNCTION, List.of(), javaClasses);
    }

    /// Returns the estimated number of constant-pool entries of a class whose code is `roots`, with `methodEntries`
    /// entries for its methods besides the module variables' initialisers, and the parameters of its functions.
    private static int estimateConstantPoolEntries(
            List<BoundStatement> roots, long methodEntries, List<LocalVariable> parameters, JavaClasses javaClasses) {
        var uses = new ConstantPoolUses(parameters, javaClasses);
        var collector = new BoundTreeWalker(uses::collect, uses::collect);
        roots.forEach(collector::walk);
        return Math.toIntExact(FIXED_CONSTANT_ENTRIES + methodEntries + uses.entries());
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
        private final Set<String> calledHostFunctions = new HashSet<>();
        private final Set<JavaMember> javaMembers = new HashSet<>();

        /// The exception mapping constants of the mapped calls `if let` matches (milestone 3 design 7.5).
        private final Set<MappingConstant> mappingConstants = new HashSet<>();

        /// The classes the code casts to, the owners of the Java members it references, and the classes of
        /// its reference values, parameters and locals, which stack map frames name even if nothing casts
        /// to them.
        private final Set<ClassDesc> classes = new HashSet<>();

        private final JavaClasses javaClasses;

        ConstantPoolUses(List<LocalVariable> parameters, JavaClasses javaClasses) {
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
                case BoundStatement.If ifStatement -> collectArms(ifStatement.arms());
                default -> {
                    // Other statements add no entries of their own.
                }
            }
        }

        void collect(BoundExpression expression) {
            addValueClass(expression.type());
            switch (expression) {
                case BoundExpression.ModuleVariableRead read -> {
                    linkedVariables.add(read.variable());
                    addClass(VariableEmitter.castClassOf(read.type()));
                }
                case BoundExpression.GlobalVariableRead read -> {
                    linkedGlobals.add(read.path());
                    addClass(VariableEmitter.castClassOf(read.type()));
                }
                case BoundExpression.HostFunctionCall call -> calledHostFunctions.add(call.path());
                case BoundExpression.IfValue ifValue -> collectArms(ifValue.arms());
                case BoundExpression.RegisterRead _ -> usesRegisters = true;
                case BoundExpression.JavaNew construction -> addJavaMember(construction.constructor());
                case BoundExpression.JavaCall call -> {
                    addJavaMember(call.method());
                    addClass(JavaEmitter.castClassOf(call.method().result().descriptor(), call.valueType()));
                }
                case BoundExpression.JavaFieldRead read -> {
                    addJavaMember(read.field());
                    addClass(JavaEmitter.castClassOf(read.field().descriptor(), read.type()));
                }
                default -> collectConstant(expression, constants);
            }
        }

        /// Collects the variables `if let` arms bind, and for those over calls that map exceptions to results, their
        /// exception mapping constants and the classes their errors are cast to.
        private void collectArms(List<BoundIfArm> arms) {
            for (var arm : arms) {
                var armBinding = arm.condition().binding();
                if (armBinding != null) {
                    addLocal(armBinding);
                }
                if (arm.condition() instanceof BoundCondition.ResultMatch match) {
                    mappingConstants.add(match.mapping());
                    classes.add(CompilerRuntime.EXCEPTION_MAPPING);
                    var binding = match.binding();
                    var isError = match.variant() == BoundCondition.ResultVariant.ERR;
                    if (isError && binding != null && binding.type() instanceof JavaClassType errorType) {
                        classes.add(JvmTypes.descriptorOf(errorType));
                    }
                }
            }
        }

        /// Collects the module variables whose cells `targets` stores into.
        private void collectCells(List<ScalarPlace> targets) {
            for (var target : targets) {
                if (target instanceof ScalarPlace.CellPlace(var variable)) {
                    linkedVariables.add(variable);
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
            var otherCount = constants.size() - stringCount;
            return ENTRIES_PER_STRING * stringCount
                    + otherCount
                    + (long) ENTRIES_PER_FUNCTION * initializerMethodCount
                    + (long) ENTRIES_PER_LINKAGE_CONSTANT
                            * (linkedVariables.size() + linkedGlobals.size() + mappingConstants.size())
                    + (long) ENTRIES_PER_HOST_FUNCTION * calledHostFunctions.size()
                    + (long) ENTRIES_PER_JAVA_MEMBER * javaMembers.size()
                    + (long) ENTRIES_PER_CLASS * framedClasses().size()
                    + (long) ENTRIES_PER_LOCAL * localCount
                    + (usesRegisters ? REGISTER_ENTRIES : 0);
        }
    }
}
