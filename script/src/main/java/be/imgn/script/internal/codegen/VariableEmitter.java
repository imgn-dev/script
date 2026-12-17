package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundSnippet;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CoroutineType;
import be.imgn.script.internal.semantics.CountedType;
import be.imgn.script.internal.semantics.GlobalScalar;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.ScalarPlace;
import be.imgn.script.internal.semantics.SubscriptionType;
import be.imgn.script.internal.semantics.Type;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Emits the reads and stores of module and global variables (design 2.4, 3.2). A variable lives in a cell, which
/// the code loads as a linkage entry and reads or writes with the cell's `get` and `set`: the VM creates a module
/// variable's cell when it installs the module, and owns a global variable's. A global variable of a struct type
/// has one cell per scalar, each its own linkage entry (milestone 4 design 7.6). A module variable's declaration
/// stores the result of the variable's initialiser method, `$init$<name>`, which [ModuleClassEmitter] generates.
///
/// A variable of a Java class, nullable or opaque type lives in a `ReferenceCell`, whose `get` returns an `Object`:
/// the read casts it to the variable's class, unless that is `Object` (milestone 3 design 7.3).
///
/// A host array (milestone 5 design 6.4) has no cell: its linkage entry is the VM's storage of it, which never
/// changes.
final class VariableEmitter {

    private static final Map<Type, CellClass> CELL_CLASSES = Map.of(
            BuiltinType.I32,
            new CellClass(CompilerRuntime.I32_CELL, CompilerRuntime.I32_CELL_GET, CompilerRuntime.I32_CELL_SET),
            BuiltinType.I64,
            new CellClass(CompilerRuntime.I64_CELL, CompilerRuntime.I64_CELL_GET, CompilerRuntime.I64_CELL_SET),
            BuiltinType.F32,
            new CellClass(CompilerRuntime.F32_CELL, CompilerRuntime.F32_CELL_GET, CompilerRuntime.F32_CELL_SET),
            BuiltinType.BOOL,
            new CellClass(CompilerRuntime.BOOL_CELL, CompilerRuntime.BOOL_CELL_GET, CompilerRuntime.BOOL_CELL_SET),
            BuiltinType.STRING,
            new CellClass(
                    CompilerRuntime.STRING_CELL, CompilerRuntime.STRING_CELL_GET, CompilerRuntime.STRING_CELL_SET));

    private static final CellClass REFERENCE_CELL_CLASS = new CellClass(
            CompilerRuntime.REFERENCE_CELL, CompilerRuntime.REFERENCE_CELL_GET, CompilerRuntime.REFERENCE_CELL_SET);

    /// Joins the constant name of a global variable and a scalar's path in the constant name of the scalar's cell.
    private static final String SCALAR_PATH_SEPARATOR = "$";

    private final EmissionContext context;
    private final ExpressionEmitter expressions;

    VariableEmitter(EmissionContext context, ExpressionEmitter expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Returns the name of the method that computes the initial value of `variable`.
    static String initializerName(ModuleVariableSymbol variable) {
        return ScriptStacks.VARIABLE_INITIALIZER_PREFIX + variable.name();
    }

    /// Returns the type of the method that computes the initial value of `variable`: no parameters, and the variable's
    /// type as its result.
    static MethodTypeDesc initializerType(ModuleVariableSymbol variable) {
        return MethodTypeDesc.of(JvmTypes.descriptorOf(variable.type()));
    }

    /// Returns the name of the linkage constant of the global variable `path`, or of a call of the host function
    /// `path`: the path with each `.` replaced by `$`, since such a name cannot contain `.` in a class file (plan
    /// amendment 1). Script identifiers never contain `$`, so the name stays readable and no two paths share one.
    static String constantNameOf(String path) {
        return path.replace('.', '$');
    }

    /// Returns the name of the linkage constant of the cell of the scalar `scalarPath` of the global variable `path`
    /// of a struct type: the variable's constant name and the scalar's path joined by `$`, as `world$spawn$x`
    /// (milestone 4 design 7.6).
    static String constantNameOf(String path, String scalarPath) {
        return constantNameOf(path) + SCALAR_PATH_SEPARATOR + scalarPath;
    }

    /// Pushes the value of the module variable, global variable or host array `read` reads.
    void emitVariableRead(BoundExpression read) {
        switch (read) {
            case BoundExpression.ModuleVariableRead variable -> emitRead(variable);
            case BoundExpression.GlobalVariableRead variable -> emitRead(variable);
            case BoundExpression.HostArrayRead hostArray -> emitRead(hostArray);
            default -> throw new IllegalArgumentException("not a read of a variable: " + read);
        }
    }

    /// Pushes the value of a module variable: from the module's own cell, or from the cell of the module that
    /// exports it (milestone 6 design 6.6), or of the module a console snippet is compiled in, whose constant is
    /// named after that module too.
    void emitRead(BoundExpression.ModuleVariableRead read) {
        var variable = read.variable();
        var module = cellModuleOf(variable);
        var constantName = module == null
                ? variable.name()
                : RuntimeReferences.memberNameOf(module) + SCALAR_PATH_SEPARATOR + variable.name();
        emitCellRead(moduleVariableRequest(variable), constantName, variable.type());
    }

    void emitRead(BoundExpression.GlobalVariableRead read) {
        var request = new LinkageRequest.GlobalVariable(read.path(), read.signature());
        emitCellRead(request, constantNameOf(read.path()), read.type());
    }

    /// Pushes the VM's storage of a host array (milestone 5 design 6.4): the linkage entry itself, with no cell,
    /// since the storage of a host array is never replaced.
    void emitRead(BoundExpression.HostArrayRead read) {
        var request = new LinkageRequest.HostArray(read.path(), read.signature());
        RuntimeReferences.loadHostArray(context, request, constantNameOf(read.path()));
    }

    /// Pushes the value of the cell of one scalar of a global variable of a struct type.
    void emitRead(BoundExpression.GlobalScalarRead read) {
        var scalar = read.scalar();
        emitCellRead(globalScalarRequest(scalar), constantNameOf(scalar.path(), scalar.scalarPath()), scalar.type());
    }

    void emitStore(BoundStatement.ModuleVariableStore store) {
        var variable = store.variable();
        var cell = cellClassOf(variable.type());
        switch (store) {
            case BoundStatement.ModuleVariableDeclaration _ -> {
                // The value comes first: the class resolves the cell's constant only once the initialiser ran,
                // which tells a restore or a reload that runs the whole module initialiser that the cell is
                // declared (milestone 7 plan amendment 144).
                // Stack: value.
                context.code()
                        .invokestatic(context.moduleClass(), initializerName(variable), initializerType(variable));
                // Stack: value, cell -> cell, value. An `i64` takes two slots, any other scalar one.
                RuntimeReferences.loadCell(context, moduleVariableRequest(variable), variable.name(), cell.type());
                if (JvmTypes.typeKindOf(variable.type()).slotSize() == 2) {
                    context.code().dup_x2().pop();
                } else {
                    context.code().swap();
                }
            }
            case BoundStatement.ModuleVariableAssignment assignment -> {
                // Stack: cell.
                RuntimeReferences.loadCell(context, moduleVariableRequest(variable), variable.name(), cell.type());
                // Stack: cell, value.
                expressions.emit(assignment.value());
            }
            case BoundStatement.ModuleVariableCompoundAssignment compound -> throw notLowered(compound);
        }
        // Stack: empty.
        emitSet(cell, variable.type());
    }

    void emitStore(BoundStatement.GlobalVariableStore store) {
        if (!(store instanceof BoundStatement.GlobalVariableAssignment assignment)) {
            throw notLowered(store);
        }
        var cell = cellClassOf(assignment.signature().type());
        var request = new LinkageRequest.GlobalVariable(assignment.path(), assignment.signature());
        // Stack: cell.
        RuntimeReferences.loadCell(context, request, constantNameOf(assignment.path()), cell.type());
        // Stack: cell, value.
        expressions.emit(assignment.value());
        // Stack: empty.
        emitSet(cell, assignment.signature().type());
    }

    /// Pushes the cell of the module variable `variable`, which [#storeInLoadedCell(ModuleVariableSymbol)] then stores
    /// a value in.
    void loadCell(ModuleVariableSymbol variable) {
        var cell = cellClassOf(variable.type());
        RuntimeReferences.loadCell(context, moduleVariableRequest(variable), variable.name(), cell.type());
    }

    /// Stores the value on top of the stack in the cell of `variable`, under it.
    void storeInLoadedCell(ModuleVariableSymbol variable) {
        // Stack: cell, value -> empty.
        emitSet(cellClassOf(variable.type()), variable.type());
    }

    /// Pushes the cell of one scalar of a global variable of a struct type, which
    /// [#storeInLoadedScalarCell(GlobalScalar)] then stores a value in.
    void loadScalarCell(GlobalScalar scalar) {
        var cell = cellClassOf(scalar.type());
        RuntimeReferences.loadCell(
                context, globalScalarRequest(scalar), constantNameOf(scalar.path(), scalar.scalarPath()), cell.type());
    }

    /// Stores the value on top of the stack in the cell of `scalar`, under it.
    void storeInLoadedScalarCell(GlobalScalar scalar) {
        // Stack: cell, value -> empty.
        emitSet(cellClassOf(scalar.type()), scalar.type());
    }

    /// Returns whether a store into `place`, a module or global variable's cell, changes the VM's size: in a
    /// metered compile, for a variable whose value may count in the size (milestone 8 design VS2).
    boolean accountsSize(ScalarPlace place) {
        var type = typeOf(place);
        return !(place instanceof ScalarPlace.LocalPlace) && meteredSetOf(cellClassOf(type), type) != null;
    }

    /// Pushes the value the cell of `place`, a module or global variable's, holds, as an `Object`.
    void readCell(ScalarPlace place) {
        loadCellOf(place);
        RuntimeReferences.invokeVirtual(
                context.code(), cellClassOf(typeOf(place)).get());
    }

    /// Pushes the cell of `place`, a module or global variable's.
    void loadCellOf(ScalarPlace place) {
        switch (place) {
            case ScalarPlace.CellPlace(var variable) -> loadCell(variable);
            case ScalarPlace.GlobalCellPlace(var scalar) -> loadScalarCell(scalar);
            case ScalarPlace.LocalPlace _ -> throw new IllegalArgumentException("a local has no cell: " + place);
        }
    }

    /// Stores the value on top of the stack in the cell of `place` under it with the cell's own `set`: the store of
    /// a value whose change of the VM's size was checked before its first scalar was stored (milestone 8 design 9).
    void storeInLoadedCellChecked(ScalarPlace place) {
        // Stack: cell, value -> empty.
        RuntimeReferences.invokeVirtual(
                context.code(), cellClassOf(typeOf(place)).set());
    }

    private static Type typeOf(ScalarPlace place) {
        return switch (place) {
            case ScalarPlace.LocalPlace(var variable) -> variable.type();
            case ScalarPlace.CellPlace(var variable) -> variable.type();
            case ScalarPlace.GlobalCellPlace(var scalar) -> scalar.type();
        };
    }

    /// Emits the store of the value on top of the stack into the cell `cell` under it, of a variable of `type`: the
    /// cell's `set`, or, in a metered compile, for a variable whose value may count in the size, the meter's store,
    /// which accounts it in the VM's size (milestone 8 design VS2).
    private void emitSet(CellClass cell, Type type) {
        var code = context.code();
        var meteredSet = meteredSetOf(cell, type);
        if (meteredSet == null) {
            // Stack: cell, value -> empty.
            RuntimeReferences.invokeVirtual(code, cell.set());
        } else {
            MeterEmitter.loadMeter(code, context.linkage());
            // Stack: cell, value, meter -> empty.
            RuntimeReferences.invokeStatic(code, meteredSet);
        }
    }

    /// Returns the meter's store that a metered compile calls in place of the `set` of `cell`, of a variable of
    /// `type` whose value may count in the size, `null` for any other variable or in an unmetered compile.
    private @Nullable RuntimeMember meteredSetOf(CellClass cell, Type type) {
        if (context.metering() == null) {
            return null;
        }
        if (cell.type().equals(CompilerRuntime.STRING_CELL)) {
            return CompilerRuntime.METER_SET_STRING;
        }
        if (cell.type().equals(CompilerRuntime.REFERENCE_CELL)
                && MeterEmitter.mayCountInSize(JvmTypes.descriptorOf(type))) {
            return CompilerRuntime.METER_SET_REFERENCE;
        }
        return null;
    }

    private void emitCellRead(LinkageRequest request, String constantName, Type type) {
        var cell = cellClassOf(type);
        // Stack: cell.
        RuntimeReferences.loadCell(context, request, constantName, cell.type());
        // Stack: value.
        RuntimeReferences.invokeVirtual(context.code(), cell.get());
        var castClass = castClassOf(type);
        if (castClass != null) {
            // Stack: value, as an Object -> value, of its class.
            context.code().checkcast(castClass);
        }
    }

    /// Returns the request of the cell of `variable`: the module's own, or that of the module that exports it,
    /// which this module only reads, or that of the module a console snippet is compiled in.
    private LinkageRequest moduleVariableRequest(ModuleVariableSymbol variable) {
        var module = cellModuleOf(variable);
        if (module != null) {
            return new LinkageRequest.ImportedVariable(module, variable.name(), variable.type());
        }
        return new LinkageRequest.ModuleVariable(variable.name(), variable.type());
    }

    /// Returns the module whose cell holds `variable` when it is not the unit's own: the module that exports it, or
    /// the module a console snippet is compiled in, whose variables the snippet reads and writes in that module's
    /// cells (milestone 9 design 5.2), all but the snippet's own hidden result; `null` for a variable of the unit.
    private @Nullable String cellModuleOf(ModuleVariableSymbol variable) {
        var scopeModule = context.scopeModule();
        if (variable.importedFrom() == null
                && scopeModule != null
                && !BoundSnippet.isConsoleResultCell(variable.name())) {
            return scopeModule;
        }
        return variable.importedFrom();
    }

    private static LinkageRequest globalScalarRequest(GlobalScalar scalar) {
        return new LinkageRequest.GlobalScalar(scalar.path(), scalar.signature(), scalar.index());
    }

    /// Returns the class of the cells of variables of `type`, and its accessors.
    static CellClass cellClassOf(Type type) {
        if (isReference(type)) {
            return REFERENCE_CELL_CLASS;
        }
        var cell = CELL_CLASSES.get(type);
        if (cell == null) {
            throw new IllegalStateException("no cell class for a variable of type " + type.displayName());
        }
        return cell;
    }

    /// Returns the class a read of a variable of `type` casts the value of its cell to, or `null` if the read needs
    /// no cast: the cell is not a `ReferenceCell`, or the variable's class is `Object`.
    static @Nullable ClassDesc castClassOf(Type type) {
        if (!isReference(type)) {
            return null;
        }
        var valueClass = JvmTypes.descriptorOf(type);
        return valueClass.equals(ConstantDescs.CD_Object) ? null : valueClass;
    }

    /// Returns whether a variable of `type` lives in a `ReferenceCell`: a Java reference, a counted object
    /// (milestone 5 design 2.2), a subscription (milestone 6 design 9.3) or a coroutine's handle.
    private static boolean isReference(Type type) {
        return type instanceof JavaClassType
                || type instanceof NullableType
                || type instanceof OpaqueType
                || type instanceof CountedType
                || type instanceof SubscriptionType
                || type instanceof CoroutineType;
    }

    private static IllegalStateException notLowered(BoundStatement statement) {
        return new IllegalStateException("code generation reached a statement lowering removes: " + statement);
    }

    /// The class of the cells of one variable type, and its accessors.
    record CellClass(ClassDesc type, RuntimeMember get, RuntimeMember set) {}
}
