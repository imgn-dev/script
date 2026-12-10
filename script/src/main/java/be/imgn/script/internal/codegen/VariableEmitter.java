package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.ModuleVariableSymbol;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.Type;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Emits the reads and stores of module and global variables (design 2.4, 3.2). A variable lives in a cell, which
/// the code loads as a linkage entry and reads or writes with the cell's `get` and `set`: the VM creates a module
/// variable's cell when it installs the module, and owns a global variable's. A module variable's declaration
/// stores the result of the variable's initialiser method, `$init$<name>`, which [ModuleClassEmitter] generates.
///
/// A variable of a Java class, nullable or opaque type lives in a `ReferenceCell`, whose `get` returns an `Object`:
/// the read casts it to the variable's class, unless that is `Object` (milestone 3 design 7.3).
final class VariableEmitter {

    private static final Map<Type, CellClass> CELL_CLASSES = Map.of(
            BuiltinType.I32,
            new CellClass(CompilerRuntime.I32_CELL, CompilerRuntime.I32_CELL_GET, CompilerRuntime.I32_CELL_SET),
            BuiltinType.F32,
            new CellClass(CompilerRuntime.F32_CELL, CompilerRuntime.F32_CELL_GET, CompilerRuntime.F32_CELL_SET),
            BuiltinType.BOOL,
            new CellClass(CompilerRuntime.BOOL_CELL, CompilerRuntime.BOOL_CELL_GET, CompilerRuntime.BOOL_CELL_SET),
            BuiltinType.STRING,
            new CellClass(
                    CompilerRuntime.STRING_CELL, CompilerRuntime.STRING_CELL_GET, CompilerRuntime.STRING_CELL_SET));

    private static final CellClass REFERENCE_CELL_CLASS = new CellClass(
            CompilerRuntime.REFERENCE_CELL, CompilerRuntime.REFERENCE_CELL_GET, CompilerRuntime.REFERENCE_CELL_SET);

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

    void emitRead(BoundExpression.ModuleVariableRead read) {
        var variable = read.variable();
        emitCellRead(moduleVariableRequest(variable), variable.name(), variable.type());
    }

    void emitRead(BoundExpression.GlobalVariableRead read) {
        var request = new LinkageRequest.GlobalVariable(read.path(), read.signature());
        emitCellRead(request, constantNameOf(read.path()), read.type());
    }

    void emitStore(BoundStatement.ModuleVariableStore store) {
        var variable = store.variable();
        var cell = cellClassOf(variable.type());
        // Stack: cell.
        RuntimeReferences.loadCell(context, moduleVariableRequest(variable), variable.name(), cell.type());
        // Stack: cell, value.
        switch (store) {
            case BoundStatement.ModuleVariableDeclaration _ ->
                context.code()
                        .invokestatic(context.moduleClass(), initializerName(variable), initializerType(variable));
            case BoundStatement.ModuleVariableAssignment assignment -> expressions.emit(assignment.value());
            case BoundStatement.ModuleVariableCompoundAssignment compound -> throw notLowered(compound);
        }
        // Stack: empty.
        RuntimeReferences.invokeVirtual(context.code(), cell.set());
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
        RuntimeReferences.invokeVirtual(context.code(), cell.set());
    }

    /// Pushes the cell of the module variable `variable`, which [#storeInLoadedCell(ModuleVariableSymbol)] then stores
    /// a
    /// value in.
    void loadCell(ModuleVariableSymbol variable) {
        var cell = cellClassOf(variable.type());
        RuntimeReferences.loadCell(context, moduleVariableRequest(variable), variable.name(), cell.type());
    }

    /// Stores the value on top of the stack in the cell of `variable`, under it.
    void storeInLoadedCell(ModuleVariableSymbol variable) {
        // Stack: cell, value -> empty.
        RuntimeReferences.invokeVirtual(
                context.code(), cellClassOf(variable.type()).set());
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

    private static LinkageRequest moduleVariableRequest(ModuleVariableSymbol variable) {
        return new LinkageRequest.ModuleVariable(variable.name(), variable.type());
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

    /// Returns whether a variable of `type` lives in a `ReferenceCell`.
    private static boolean isReference(Type type) {
        return type instanceof JavaClassType || type instanceof NullableType || type instanceof OpaqueType;
    }

    private static IllegalStateException notLowered(BoundStatement statement) {
        return new IllegalStateException("code generation reached a statement lowering removes: " + statement);
    }

    /// The class of the cells of one variable type, and its accessors.
    record CellClass(ClassDesc type, RuntimeMember get, RuntimeMember set) {}
}
