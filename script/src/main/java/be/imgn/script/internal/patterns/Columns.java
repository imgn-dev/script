package be.imgn.script.internal.patterns;

import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.patterns.Constructor.Interval;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.NullType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The constructors of each type of column (milestone 4 design 4.6, "Constructors per type"): their arguments,
/// whether a set of them is complete, and which value a set misses.
///
/// | Type                         | Complete set                                     |
/// |------------------------------|--------------------------------------------------|
/// | `bool`                       | `true` and `false`                               |
/// | struct, `()`                 | its one constructor                              |
/// | sum type, `Option`, `Result` | every variant                                    |
/// | `T?`                         | `null` and non-null                              |
/// | the type of `null`           | `null`                                           |
/// | `i32`                        | intervals covering every value                   |
/// | declared Java enum           | every constant, if scripts can see every one     |
/// | declared Java class          | its cells ([ClassCells]), given a type pattern   |
/// | `f32`, `string`, opaque type | never: a wildcard is needed                      |
/// | `Array<T>`, `List<T>`        | never: only a name or `_` matches a collection   |
final class Columns {

    static final Constructor SINGLE = new Constructor.Single();
    static final Constructor NULL = new Constructor.Null();
    static final Constructor NON_NULL = new Constructor.NonNull();
    private static final Constructor FALSE = new Constructor.BoolValue(false);
    private static final Constructor TRUE = new Constructor.BoolValue(true);

    private final EnumConstants enumConstants;
    private final ClassCells classCells;

    /// The constants of each enum met so far, the visible ones, or `null` when scripts cannot see every one.
    private final Map<DeclaredClass, @Nullable List<Constructor>> enumSets = new HashMap<>();

    Columns(EnumConstants enumConstants, ClassLookup classes) {
        this.enumConstants = enumConstants;
        this.classCells = new ClassCells(classes);
    }

    /// Returns the types of the arguments of `constructor` on a column of type `column`: the fields of a struct or
    /// of a variant, and the non-null type of a nullable column.
    List<Type> argumentTypes(Constructor constructor, Type column) {
        return switch (constructor) {
            case Constructor.Single _ ->
                column instanceof StructType(var symbol) ? typesOf(symbol.fields()) : List.of();
            case Constructor.Tag(var tag) -> typesOf(BuiltinVariants.fieldsOf(column, tag));
            case Constructor.NonNull _ -> List.of(NullableType.nonNullBase(column));
            default -> List.of();
        };
    }

    private static List<Type> typesOf(List<FieldSymbol> fields) {
        var types = new ArrayList<Type>(fields.size());
        for (var field : fields) {
            types.add(field.type());
        }
        return types;
    }

    /// Returns the constructors to specialise by when `present`, the distinct constructors at the head of a column
    /// of type `column`, form a complete set, in the order witnesses are searched; or `null` if they do not. The
    /// intervals of an `i32` column are split into disjoint ones. A column of a Java class that is not an enum is
    /// split into its cells, which always form a complete set, once a type pattern names a class there.
    @Nullable
    List<Constructor> completeSet(Collection<Constructor> present, Type column) {
        if (present.isEmpty()) {
            return null;
        }
        return switch (column) {
            case BuiltinType builtin -> completeBuiltinSet(present, builtin);
            case StructType _ -> List.of(SINGLE);
            case SumType _, OptionType _, ResultType _ -> completeVariantSet(present, column);
            case NullableType _ -> present.size() == 2 ? List.of(NULL, NON_NULL) : null;
            case NullType _ -> List.of(NULL);
            case JavaClassType(var declaredClass) ->
                declaredClass.javaClass().isEnum()
                        ? completeEnumSet(present, declaredClass)
                        : cellsOf(present, declaredClass).constructors();
            default -> null;
        };
    }

    /// Returns the cells of the class columns, which share their sealed closures with the decision trees.
    ClassCells classCells() {
        return classCells;
    }

    /// Returns whether the constructors `present` together match every value of a column of type `column`: they
    /// form a complete set or, on a column of a Java class, their type patterns cover every cell.
    boolean coverEveryValue(Collection<Constructor> present, Type column) {
        if (column instanceof JavaClassType(var declaredClass)
                && !declaredClass.javaClass().isEnum()) {
            return !present.isEmpty() && cellsOf(present, declaredClass).coveredBy(classesOf(present));
        }
        return completeSet(present, column) != null;
    }

    /// Returns the cells to specialise by for a row whose head is `typeTest`, a type pattern on a column of type
    /// `column` whose matrix has the constructors `present` at its head: the cells the pattern covers or may
    /// match. Returns `null` on a column of an opaque type, whose one cell only a wildcard covers (design 4.6):
    /// there a type pattern may match the cell and covers nothing.
    @Nullable
    List<Constructor> cellsMatchedBy(Constructor.Cell typeTest, Collection<Constructor> present, Type column) {
        if (!(column instanceof JavaClassType(var declaredClass))) {
            return null;
        }
        var named = new ArrayList<Constructor>(present);
        named.add(typeTest);
        return cellsOf(named, declaredClass).matchedBy(typeTest.cls());
    }

    private ClassCells.Cells cellsOf(Collection<Constructor> present, DeclaredClass column) {
        return classCells.of(column, classesOf(present));
    }

    /// Returns the classes the type patterns among `constructors` name, in order.
    private static List<DeclaredClass> classesOf(Collection<Constructor> constructors) {
        var classes = new ArrayList<DeclaredClass>();
        for (var constructor : constructors) {
            if (constructor instanceof Constructor.Cell(var cls)) {
                classes.add(cls);
            }
        }
        return classes;
    }

    private static @Nullable List<Constructor> completeBuiltinSet(Collection<Constructor> present, BuiltinType column) {
        return switch (column) {
            case BOOL -> present.size() == 2 ? List.of(FALSE, TRUE) : null;
            case UNIT -> List.of(SINGLE);
            case I32 -> {
                var split = IntervalSplit.of(intervalsOf(present));
                yield split.firstUncovered(intervalsOf(present)) == null ? List.copyOf(split.intervals()) : null;
            }
            default -> null;
        };
    }

    private static @Nullable List<Constructor> completeVariantSet(Collection<Constructor> present, Type column) {
        var variantCount = BuiltinVariants.variantCount(column);
        if (present.size() != variantCount) {
            return null;
        }
        var tags = new ArrayList<Constructor>(variantCount);
        for (var tag = 0; tag < variantCount; tag++) {
            tags.add(new Constructor.Tag(tag));
        }
        return tags;
    }

    private @Nullable List<Constructor> completeEnumSet(Collection<Constructor> present, DeclaredClass column) {
        var constants = enumSetOf(column);
        return constants != null && present.containsAll(constants) ? constants : null;
    }

    /// Returns a witness of a value of a column of type `column` that no constructor of `present` builds, when they
    /// do not form a complete set: any value when there is none, else the first missing variant, `bool` value,
    /// visible enum constant, `null` or non-null, or the smallest value no interval contains.
    Witness missing(Collection<Constructor> present, Type column) {
        var constructor = present.isEmpty() ? null : missingConstructor(present, column);
        if (constructor == null) {
            return Witness.any(column);
        }
        var arguments = new ArrayList<Witness>();
        for (var argumentType : argumentTypes(constructor, column)) {
            arguments.add(Witness.any(argumentType));
        }
        return new Witness(constructor, column, arguments);
    }

    private @Nullable Constructor missingConstructor(Collection<Constructor> present, Type column) {
        return switch (column) {
            case BuiltinType builtin when builtin == BuiltinType.BOOL -> present.contains(FALSE) ? TRUE : FALSE;
            case BuiltinType builtin when builtin == BuiltinType.I32 -> smallestUncovered(present);
            case SumType _, OptionType _, ResultType _ -> firstMissingTag(present, column);
            case NullableType _ -> present.contains(NULL) ? NON_NULL : NULL;
            case JavaClassType(var declaredClass) -> firstMissingConstant(present, declaredClass);
            default -> null;
        };
    }

    private static @Nullable Constructor smallestUncovered(Collection<Constructor> present) {
        var intervals = intervalsOf(present);
        var uncovered = IntervalSplit.of(intervals).firstUncovered(intervals);
        return uncovered == null ? null : new Interval(uncovered.low(), uncovered.low());
    }

    private static @Nullable Constructor firstMissingTag(Collection<Constructor> present, Type column) {
        for (var tag = 0; tag < BuiltinVariants.variantCount(column); tag++) {
            var constructor = new Constructor.Tag(tag);
            if (!present.contains(constructor)) {
                return constructor;
            }
        }
        return null;
    }

    private @Nullable Constructor firstMissingConstant(Collection<Constructor> present, DeclaredClass column) {
        if (!column.javaClass().isEnum()) {
            return null;
        }
        for (var name : enumConstants.visibleConstants(column)) {
            var constructor = new Constructor.EnumConstant(name);
            if (!present.contains(constructor)) {
                return constructor;
            }
        }
        return null;
    }

    /// Returns the constants of `column` as constructors, in declaration order, if it is an enum whose every
    /// constant scripts can see; `null` otherwise.
    private @Nullable List<Constructor> enumSetOf(DeclaredClass column) {
        if (!column.javaClass().isEnum()) {
            return null;
        }
        if (!enumSets.containsKey(column)) {
            enumSets.put(column, visibleEnumSet(column));
        }
        return enumSets.get(column);
    }

    private @Nullable List<Constructor> visibleEnumSet(DeclaredClass column) {
        var visible = enumConstants.visibleConstants(column);
        if (visible.size() != declaredConstantCount(column.javaClass())) {
            return null;
        }
        var constants = new ArrayList<Constructor>(visible.size());
        for (var name : visible) {
            constants.add(new Constructor.EnumConstant(name));
        }
        return List.copyOf(constants);
    }

    /// Returns the number of constants `enumClass` declares. It reads the declared fields, which does not
    /// initialise the class.
    private static int declaredConstantCount(Class<?> enumClass) {
        var count = 0;
        for (var field : enumClass.getDeclaredFields()) {
            if (field.isEnumConstant()) {
                count++;
            }
        }
        return count;
    }

    private static List<Interval> intervalsOf(Collection<Constructor> constructors) {
        var intervals = new ArrayList<Interval>();
        for (var constructor : constructors) {
            if (constructor instanceof Interval interval) {
                intervals.add(interval);
            }
        }
        return intervals;
    }
}
