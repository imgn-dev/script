package be.imgn.script.internal.java;

import be.imgn.script.internal.java.StructDeclaration.Kind;
import be.imgn.script.internal.layout.Layouts;
import be.imgn.script.internal.layout.Limits;
import be.imgn.script.internal.semantics.BuiltinStructs;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.StructSymbol;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeOrigin;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.syntax.SourceSpan;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import org.jspecify.annotations.Nullable;

/// Builds the [StructRecords] of an engine from the `declareStruct` and `mapRecord` declarations of its builder,
/// with the checks of milestone 4 design 8.1, each failing with an [IllegalArgumentException] that names the record
/// and the reason: a declarable record class without type parameters, declared once, whose components are of the
/// types a struct field can have from Java; for a struct, no containment cycle and the limits of design 1.7; for a
/// mapping, a target struct whose fields match the components exactly. Not thread-safe; used once.
final class StructRecordsBuilder {

    /// The built-in structs a record may be mapped to, by name.
    private static final Map<String, StructSymbol> BUILTIN_TARGETS = Map.of(
            BuiltinStructs.VEC2.name(), BuiltinStructs.VEC2,
            BuiltinStructs.VEC3.name(), BuiltinStructs.VEC3,
            BuiltinStructs.VEC4.name(), BuiltinStructs.VEC4,
            BuiltinStructs.QUAT.name(), BuiltinStructs.QUAT);

    /// The script types of the primitive component types.
    private static final Map<Class<?>, Type> PRIMITIVE_TYPES = Map.of(
            int.class,
            BuiltinType.I32,
            long.class,
            BuiltinType.I64,
            float.class,
            BuiltinType.F32,
            boolean.class,
            BuiltinType.BOOL);

    /// The separator of the steps of a cycle's path, as in E0257.
    private static final String PATH_SEPARATOR = ", then ";

    private final List<StructDeclaration> declarations;
    private final Map<Class<?>, DeclaredClass> declaredClasses;
    private final List<MethodHandles.Lookup> lookups;

    /// The struct each declared or mapped record stands for, by record class.
    private final Map<Class<?>, StructSymbol> structsByRecord = new HashMap<>();

    /// The engine structs, in declaration order, with the declaration of each.
    private final Map<StructSymbol, StructDeclaration> engineStructs = new LinkedHashMap<>();

    /// The nesting depth of each engine struct measured so far.
    private final IdentityHashMap<StructSymbol, Integer> depths = new IdentityHashMap<>();

    private StructRecordsBuilder(
            List<StructDeclaration> declarations,
            Map<Class<?>, DeclaredClass> declaredClasses,
            List<MethodHandles.Lookup> lookups) {
        this.declarations = declarations;
        this.declaredClasses = declaredClasses;
        this.lookups = lookups;
    }

    /// Checks `declarations`, in builder call order, on an engine whose declared classes are `declaredClasses`, by
    /// Java class, whose builder was given `lookups`, and returns the table they make.
    ///
    /// @throws IllegalArgumentException if one is invalid
    static StructRecords build(
            List<StructDeclaration> declarations,
            Map<Class<?>, DeclaredClass> declaredClasses,
            List<MethodHandles.Lookup> lookups) {
        return new StructRecordsBuilder(declarations, declaredClasses, lookups).build();
    }

    private StructRecords build() {
        for (var declaration : declarations) {
            requireDeclarableRecord(declaration);
        }
        // The structs first, so that a mapping may name a struct declared after it.
        for (var kind : List.of(Kind.STRUCT, Kind.MAPPING)) {
            for (var declaration : declarations) {
                if (declaration.kind() == kind) {
                    structsByRecord.put(declaration.record(), structOf(declaration));
                }
            }
        }
        for (var entry : engineStructs.entrySet()) {
            entry.getKey().defineFields(fieldsOf(entry.getValue()));
            entry.getKey().defineMethods(List.of());
            entry.getKey().defineOperators(List.of());
        }
        engineStructs.forEach(this::requireNoCycle);
        engineStructs.forEach(this::requireWithinLimits);
        var records = new ArrayList<StructRecord>();
        for (var declaration : declarations) {
            if (declaration.kind() == Kind.STRUCT) {
                records.add(structRecord(declaration));
            }
        }
        for (var declaration : declarations) {
            if (declaration.kind() == Kind.MAPPING) {
                requireMatchingFields(declaration);
                records.add(structRecord(declaration));
            }
        }
        return new StructRecords(List.copyOf(engineStructs.keySet()), records);
    }

    /// Checks what the record class itself decides: M3's checks of a declared class, a record class without type
    /// parameters, not declared as a class, nor declared or mapped twice.
    private void requireDeclarableRecord(StructDeclaration declaration) {
        var record = declaration.record();
        DeclarableClasses.requireDeclarable(record, declaration.exportCheck(), lookups);
        if (!record.isRecord()) {
            throw invalid(declaration, "it is not a record class");
        }
        if (record.getTypeParameters().length > 0) {
            throw invalid(declaration, "it has type parameters");
        }
        for (var component : record.getRecordComponents()) {
            requireFieldName(declaration, component.getName());
        }
        if (declaredClasses.containsKey(record)) {
            throw invalid(declaration, "it is declared as a class");
        }
        var timesDeclared =
                declarations.stream().filter(other -> other.record() == record).count();
        if (timesDeclared > 1) {
            throw invalid(declaration, "it is declared or mapped more than once; a record stands for one struct");
        }
    }

    /// Checks that `name`, a component's, can name a field in a script (milestone 4 design 8.1): an identifier that
    /// is not a keyword. A name with a `$` could also make the linkage names of two scalars of a global collide.
    private static void requireFieldName(StructDeclaration declaration, String name) {
        if (!Lexer.isIdentifier(name)) {
            throw invalid(
                    declaration,
                    "its component '" + name
                            + "' is not an identifier of the language, so no script could name its field");
        }
        if (Lexer.isKeyword(name)) {
            throw invalid(declaration, "its component '" + name + "' is a keyword, so no script could name its field");
        }
    }

    /// Returns the struct `declaration` makes, or the existing struct it maps its record to.
    private StructSymbol structOf(StructDeclaration declaration) {
        if (declaration.kind() == Kind.STRUCT) {
            var struct = new StructSymbol(declaration.name(), new TypeOrigin.EngineOrigin(), SourceSpan.emptyAt(0));
            engineStructs.put(struct, declaration);
            return struct;
        }
        var target = targetOf(declaration.name());
        if (target == null) {
            throw invalid(
                    declaration,
                    "no built-in struct nor struct declared on the engine is named '" + declaration.name() + "'");
        }
        return target;
    }

    /// Returns the struct named `name` that a record may be mapped to, or `null` if there is none.
    private @Nullable StructSymbol targetOf(String name) {
        var builtin = BUILTIN_TARGETS.get(name);
        if (builtin != null) {
            return builtin;
        }
        for (var declaration : declarations) {
            if (declaration.kind() == Kind.STRUCT && declaration.name().equals(name)) {
                return structsByRecord.get(declaration.record());
            }
        }
        return null;
    }

    /// Returns the fields of the struct `declaration` makes: one per component of its record, in order.
    private List<FieldSymbol> fieldsOf(StructDeclaration declaration) {
        var fields = new ArrayList<FieldSymbol>();
        for (var component : declaration.record().getRecordComponents()) {
            fields.add(new FieldSymbol(component.getName(), componentType(declaration, component), notDeclared()));
        }
        return fields;
    }

    /// Returns the script type of `component`: `i32`, `i64`, `f32` and `bool` for `int`, `long`, `float` and
    /// `boolean`, `string` or `string?` for [String], a declared class `T` or `T?`, a struct `S` or `Option<S>` for
    /// a record declared or mapped as a struct, nullable by M3's rules ([Nullness]).
    private Type componentType(StructDeclaration declaration, RecordComponent component) {
        var javaClass = component.getType();
        var primitive = PRIMITIVE_TYPES.get(javaClass);
        if (primitive != null) {
            return primitive;
        }
        var nullable = Nullness.isComponentNullable(component);
        var struct = structsByRecord.get(javaClass);
        if (struct != null) {
            return nullable ? new OptionType(struct.type()) : struct.type();
        }
        var base = referenceType(javaClass);
        if (base == null) {
            throw invalid(
                    declaration,
                    "its component '" + component.getName() + "' is of type " + javaClass.getTypeName()
                            + ", which is not int, long, float, boolean, String, a declared class, nor a "
                            + "record declared or mapped as a struct");
        }
        return nullable ? new NullableType(base) : base;
    }

    /// Returns `string` for [String], the type of a declared class, or `null` for any other class.
    private @Nullable Type referenceType(Class<?> javaClass) {
        if (javaClass == String.class) {
            return BuiltinType.STRING;
        }
        var declaredClass = declaredClasses.get(javaClass);
        return declaredClass == null ? null : new JavaClassType(declaredClass);
    }

    /// Checks that `struct` does not contain itself (milestone 4 design 1.7).
    private void requireNoCycle(StructSymbol struct, StructDeclaration declaration) {
        var path = new ArrayList<PathStep>();
        Set<StructSymbol> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        if (leadsTo(struct, struct, path, visited)) {
            throw invalid(declaration, "it contains itself through " + describe(path));
        }
    }

    /// Returns whether the fields of `from` lead to `start`, walking them depth first, each struct once; if so,
    /// `path` holds the fields followed from `start`.
    private boolean leadsTo(StructSymbol from, StructSymbol start, List<PathStep> path, Set<StructSymbol> visited) {
        for (var field : from.fields()) {
            var contained = containedEngineStruct(field.type());
            if (contained == null) {
                continue;
            }
            path.add(new PathStep(field.name(), field.type()));
            if (contained == start) {
                return true;
            }
            if (visited.add(contained) && leadsTo(contained, start, path, visited)) {
                return true;
            }
            path.removeLast();
        }
        return false;
    }

    /// Returns the engine struct that a field of type `type` contains, itself or inside an `Option`, or `null`.
    private @Nullable StructSymbol containedEngineStruct(Type type) {
        var base = type instanceof OptionType(var valueType) ? valueType : type;
        return base instanceof StructType(var struct) && engineStructs.containsKey(struct) ? struct : null;
    }

    private static String describe(List<PathStep> path) {
        var steps = new StringJoiner(PATH_SEPARATOR);
        for (var step : path) {
            steps.add("'" + step.fieldName() + "' (" + step.type().displayName() + ")");
        }
        return steps.toString();
    }

    /// Checks that `struct`, which contains no cycle, nests at most 32 levels deep and has at most 127 scalars
    /// (milestone 4 design 1.7).
    private void requireWithinLimits(StructSymbol struct, StructDeclaration declaration) {
        var depth = depthOf(struct);
        if (depth > Limits.MAX_NESTING) {
            throw invalid(
                    declaration, "it nests types too deeply: " + depth + " levels, the limit is " + Limits.MAX_NESTING);
        }
        var scalars = new Layouts().layoutOf(struct.type()).scalars().size();
        if (scalars > Limits.MAX_SCALARS) {
            throw invalid(declaration, "it has too many values: " + scalars + ", the limit is " + Limits.MAX_SCALARS);
        }
    }

    /// Returns the nesting depth of `struct`, as the checker measures a module's struct: 1 for a struct of
    /// scalars, one more than its deepest field, an `Option` counting as one level.
    private int depthOf(StructSymbol struct) {
        var known = depths.get(struct);
        if (known != null) {
            return known;
        }
        var depth = 1;
        for (var field : struct.fields()) {
            depth = Math.max(depth, depthOf(field.type()) + 1);
        }
        depths.put(struct, depth);
        return depth;
    }

    private int depthOf(Type type) {
        return switch (type) {
            case OptionType(var valueType) -> depthOf(valueType) + 1;
            case StructType(var struct) -> depthOf(struct);
            default -> 0;
        };
    }

    /// Checks that the components of the record `declaration` maps match the fields of its target struct exactly,
    /// in name, order and type.
    private void requireMatchingFields(StructDeclaration declaration) {
        var target = requireStructOf(declaration);
        var fields = new ArrayList<String>();
        for (var field : target.fields()) {
            fields.add(field.name() + ": " + field.type().displayName());
        }
        var components = new ArrayList<String>();
        for (var component : declaration.record().getRecordComponents()) {
            components.add(component.getName() + ": "
                    + componentType(declaration, component).displayName());
        }
        if (!components.equals(fields)) {
            throw invalid(
                    declaration,
                    "its components (" + String.join(", ", components) + ") do not match the fields of '"
                            + declaration.name() + "' (" + String.join(", ", fields) + ") in name, order and type");
        }
    }

    private StructRecord structRecord(StructDeclaration declaration) {
        return new StructRecord(
                declaration.record(),
                requireStructOf(declaration),
                List.of(declaration.record().getRecordComponents()));
    }

    private StructSymbol requireStructOf(StructDeclaration declaration) {
        var struct = structsByRecord.get(declaration.record());
        if (struct == null) {
            throw new IllegalStateException(
                    "no struct for " + declaration.record().getName());
        }
        return struct;
    }

    private static SourceSpan notDeclared() {
        // No script declares the fields of an engine struct, so their spans are empty.
        return SourceSpan.emptyAt(0);
    }

    private static IllegalArgumentException invalid(StructDeclaration declaration, String reason) {
        var record = declaration.record().getName();
        var action = declaration.kind() == Kind.STRUCT
                ? "cannot declare " + record + " as a struct"
                : "cannot map " + record + " to '" + declaration.name() + "'";
        return new IllegalArgumentException(action + ": " + reason);
    }

    /// A field followed on the way from a struct to a struct it contains.
    ///
    /// @param fieldName the field's name
    /// @param type its type: `Node` or `Option<Node>`
    private record PathStep(String fieldName, Type type) {}
}
