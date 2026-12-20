package be.imgn.script.internal.host;

import be.imgn.script.Export;
import be.imgn.script.Inspection;
import be.imgn.script.TypeInfo;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.StructRecord;
import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructSymbol;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.SumTypeSymbol;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeOrigin;
import be.imgn.script.internal.vm.ModuleExport;
import be.imgn.script.internal.vm.ModuleInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// The exports of a module as the host sees them (design 5.19): each export of its [ModuleInterface] with its kind,
/// the structure of its type and the location of its declaration.
public final class Exports {

    private Exports() {}

    /// Returns the form in which the host reads `what`, an exported constant or variable of type `type`, as the
    /// Java type `javaType` (design 5.19). With `nonNull`, a form that reads `null` is refused
    /// ([HostForm#readsNull()]), with a message that points to `nullableReaders`, the readers that accept it.
    ///
    /// @throws IllegalArgumentException if a value of `type` cannot cross as `javaType`, or with `nonNull`, only
    ///     in a form that reads `null`
    public static HostForm valueForm(
            HostForms forms,
            Type type,
            java.lang.reflect.Type javaType,
            boolean nonNull,
            String what,
            String nullableReaders) {
        HostForm form;
        try {
            form = forms.of(type, javaType, HostForms.Direction.TO_HOST);
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("cannot read " + what + ": " + exception.getMessage(), exception);
        }
        if (nonNull && form.readsNull()) {
            throw new IllegalArgumentException("cannot read " + what + " as " + javaType.getTypeName()
                    + ": a value of type '" + type.displayName() + "' can be or hold null in that form; read it with "
                    + nullableReaders);
        }
        return form;
    }

    /// Returns `value`, the value of a constant as the compiler folded it ([ModuleExport.ConstantExport]), in the
    /// form `form`: a new Java object.
    public static @Nullable Object constantValue(HostForm form, @Nullable Object value) {
        var scalars = value instanceof BoundExpression.CompoundConstant compound
                ? compound.scalars()
                : Collections.singletonList(value);
        return form.read(BoxedScalars.of(scalars), HostForm.consecutive(0, scalars.size()), 0);
    }

    /// Returns the exports of the module whose interface is `moduleInterface`, in source order, compiled for an
    /// engine whose classes and records are `classes`.
    public static List<Export> of(ModuleInterface moduleInterface, JavaClasses classes) {
        var exports = new ArrayList<Export>();
        for (var export : moduleInterface.exports()) {
            var name = export.name();
            var location = Objects.requireNonNull(moduleInterface.location(name), name);
            exports.add(
                    switch (export) {
                        case ModuleExport.FunctionExport(var function) ->
                            new Export(name, Inspection.Kind.FUNCTION, functionInfo(function, classes), location);
                        case ModuleExport.TypeExport(var type, var _) ->
                            new Export(
                                    name,
                                    type instanceof StructSymbol ? Inspection.Kind.STRUCT : Inspection.Kind.ENUM,
                                    typeInfo(type.type(), classes),
                                    location);
                        case ModuleExport.ConstantExport(var _, var type, var _) ->
                            new Export(name, Inspection.Kind.CONSTANT, typeInfo(type, classes), location);
                        case ModuleExport.VariableExport(var _, var type, var mutable) ->
                            new Export(
                                    name,
                                    mutable ? Inspection.Kind.VARIABLE : Inspection.Kind.READ_ONLY_VARIABLE,
                                    typeInfo(type, classes),
                                    location);
                    });
        }
        return List.copyOf(exports);
    }

    /// Returns the structure of `type` on an engine whose classes and records are `classes`.
    public static TypeInfo typeInfo(Type type, JavaClasses classes) {
        return switch (type) {
            case BuiltinType builtin -> new TypeInfo.Builtin(builtin.displayName());
            case StructType(var symbol) -> new TypeInfo.Struct(type.displayName(), recordsOf(symbol, classes));
            case SumType(var symbol) -> enumInfo(type, symbol);
            case ListType(var element) -> new TypeInfo.ListOf(typeInfo(element, classes));
            case ArrayType(var element) -> new TypeInfo.ArrayOf(typeInfo(element, classes));
            case MapType(var key, var value) -> new TypeInfo.MapOf(typeInfo(key, classes), typeInfo(value, classes));
            case OptionType(var value) -> new TypeInfo.OptionOf(typeInfo(value, classes));
            case ResultType(var value, var error) ->
                new TypeInfo.ResultOf(typeInfo(value, classes), typeInfo(error, classes));
            case NullableType(var base) -> new TypeInfo.NullableOf(typeInfo(base, classes));
            case JavaClassType(var declaredClass) ->
                new TypeInfo.JavaClass(declaredClass.scriptName(), declaredClass.javaClass());
            case FunctionType(var parameters, var result) -> functionInfo(parameters, result, classes);
            default -> otherInfo(type);
        };
    }

    /// Returns the structure of a type that has none of its own: an opaque Java type, with its class, or any other
    /// type by its name.
    private static TypeInfo otherInfo(Type type) {
        return type instanceof OpaqueType(var javaClass)
                ? new TypeInfo.Opaque(type.displayName(), javaClass)
                : new TypeInfo.Other(type.displayName());
    }

    private static TypeInfo enumInfo(Type type, SumTypeSymbol symbol) {
        if (!(symbol.origin() instanceof TypeOrigin.ModuleOrigin(var module))) {
            return new TypeInfo.Other(type.displayName());
        }
        var variants = new ArrayList<String>();
        var hasFields = false;
        for (var variant : symbol.variants()) {
            variants.add(variant.name());
            hasFields |= !variant.fields().isEmpty();
        }
        return new TypeInfo.EnumType(symbol.name(), module, variants, hasFields);
    }

    /// Returns the type of `function`: its function type, written after `coroutine` for a coroutine function.
    private static TypeInfo functionInfo(FunctionSymbol function, JavaClasses classes) {
        var info = functionInfo(function.parameterTypes(), function.returnType(), classes);
        return function.coroutine() ? new TypeInfo.Other("coroutine " + info.name()) : info;
    }

    private static TypeInfo functionInfo(List<Type> parameters, Type result, JavaClasses classes) {
        var parameterInfos = new ArrayList<TypeInfo>();
        for (var parameter : parameters) {
            parameterInfos.add(typeInfo(parameter, classes));
        }
        return new TypeInfo.FunctionOf(parameterInfos, typeInfo(result, classes));
    }

    private static List<Class<? extends Record>> recordsOf(StructSymbol symbol, JavaClasses classes) {
        return classes.structRecords().recordsOf(symbol).stream()
                .<Class<? extends Record>>map(StructRecord::record)
                .toList();
    }
}
