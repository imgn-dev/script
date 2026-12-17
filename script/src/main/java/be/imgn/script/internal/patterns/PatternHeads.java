package be.imgn.script.internal.patterns;

import be.imgn.script.internal.patterns.Constructor.Interval;
import be.imgn.script.internal.semantics.BoundFieldPattern;
import be.imgn.script.internal.semantics.BoundPattern;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/// Reads the bound patterns of one `match` or `if let` as the usefulness algorithm sees them: each, at the head of
/// a column of a given type, is a wildcard, alternatives, or a constructor with argument patterns (milestone 4
/// design 4.6).
///
/// - `_` and a name are the true wildcard, except at the top of a pattern on a nullable column, where they are the
///   non-null constructor around a wildcard (design 4.3). Every other pattern on a nullable column but `null`
///   (a type pattern, `string s`, a string literal or range, an enum constant) is the non-null constructor around
///   itself, matched against the column's non-null type.
/// - `string s` on a `string` column, and a type pattern naming the column's class or a supertype of it, are
///   wildcards.
/// - Alternatives that bind no name and either have an irrefutable branch or list a complete set of constructors
///   with irrefutable arguments (type patterns that cover every cell of a class column included) are the true
///   wildcard (plan refinement 7: `null | _` on a `T?` column, `true | false`, `Circle _ | Square _` on a sealed
///   `Shape` of those two), so that their expansion costs nothing. Which alternatives qualify is found once, by
///   [#add].
///
/// [#add] recurses once per level of a pattern; patterns follow the levels of their types, so the nesting limit of
/// types bounds it.
final class PatternHeads {

    /// The true wildcard, for the argument columns of a constructor that a wildcard is specialised by.
    static final BoundPattern ANY = new BoundPattern.Wildcard(false, SourceSpan.emptyAt(0));

    private static final Head WILDCARD = new Head.Wildcard();

    private final Columns columns;

    /// The alternatives that are read as the true wildcard.
    private final Set<BoundPattern.Alternatives> wildcardAlternatives =
            Collections.newSetFromMap(new IdentityHashMap<>());

    PatternHeads(Columns columns) {
        this.columns = columns;
    }

    /// Returns what `pattern` is at the head of a column of type `column`.
    Head head(BoundPattern pattern, Type column) {
        return switch (pattern) {
            case BoundPattern.Wildcard wildcard -> wildcardHead(wildcard.nonNull());
            case BoundPattern.Binding binding -> wildcardHead(binding.nonNull());
            case BoundPattern.Alternatives alternatives ->
                wildcardAlternatives.contains(alternatives)
                        ? WILDCARD
                        : new Head.Alternatives(alternatives.alternatives());
            case BoundPattern.Invalid _ -> WILDCARD;
            default ->
                column instanceof NullableType && !(pattern instanceof BoundPattern.Null)
                        ? new Head.Constructed(Columns.NON_NULL, List.of(pattern))
                        : constructedHead(pattern, column);
        };
    }

    private static Head wildcardHead(boolean nonNull) {
        return nonNull ? new Head.Constructed(Columns.NON_NULL, List.of(ANY)) : WILDCARD;
    }

    private static Head constructedHead(BoundPattern pattern, Type column) {
        return switch (pattern) {
            case BoundPattern.Value value -> new Head.Constructed(valueConstructor(value), List.of());
            case BoundPattern.Struct struct -> new Head.Constructed(Columns.SINGLE, fieldPatterns(struct));
            case BoundPattern.Variant variant ->
                new Head.Constructed(new Constructor.Tag(variant.tag()), variant.fields());
            case BoundPattern.EnumConstant constant ->
                new Head.Constructed(new Constructor.EnumConstant(constant.constant()), List.of());
            case BoundPattern.TypeTest test -> typeTestHead(test, column);
            case BoundPattern.NonNullString _,
                    BoundPattern.Wildcard _,
                    BoundPattern.Binding _,
                    BoundPattern.Alternatives _,
                    BoundPattern.Invalid _ -> WILDCARD;
        };
    }

    private static Constructor valueConstructor(BoundPattern.Value value) {
        return switch (value) {
            case BoundPattern.IntLiteral literal -> new Interval(literal.value(), literal.value());
            case BoundPattern.IntRange range -> new Interval(range.low(), range.high());
            case BoundPattern.LongLiteral literal -> new Constructor.LongInterval(literal.value(), literal.value());
            case BoundPattern.LongRange range -> new Constructor.LongInterval(range.low(), range.high());
            case BoundPattern.BoolLiteral literal -> new Constructor.BoolValue(literal.value());
            case BoundPattern.FloatLiteral literal -> new Constructor.FloatValue(literal.value());
            case BoundPattern.FloatRange range ->
                new Constructor.FloatInterval(range.low(), range.high(), range.inclusive());
            case BoundPattern.StringLiteral literal -> new Constructor.StringValue(literal.value());
            case BoundPattern.StringRange range ->
                new Constructor.StringInterval(range.low(), range.high(), range.inclusive());
            case BoundPattern.Null _ -> Columns.NULL;
        };
    }

    private static List<BoundPattern> fieldPatterns(BoundPattern.Struct struct) {
        var patterns = new ArrayList<BoundPattern>(struct.fields().size());
        for (BoundFieldPattern field : struct.fields()) {
            patterns.add(field.pattern());
        }
        return patterns;
    }

    /// Returns a type pattern on a column: a wildcard if every value of the column is of the tested class, else the
    /// cell of that class, which covers the cells of its subclasses ([ClassCells]).
    private static Head typeTestHead(BoundPattern.TypeTest test, Type column) {
        var columnClass = switch (column) {
            case JavaClassType(var declaredClass) -> declaredClass.javaClass();
            case OpaqueType(var javaClass) -> javaClass;
            default -> null;
        };
        if (columnClass != null && test.type().javaClass().isAssignableFrom(columnClass)) {
            return WILDCARD;
        }
        return new Head.Constructed(new Constructor.Cell(test.type()), List.of());
    }

    /// Adds `pattern`, a whole pattern on a column of type `column`, finding which of its alternatives are read as
    /// the true wildcard.
    void add(BoundPattern pattern, Type column) {
        facts(pattern, column);
    }

    private Facts facts(BoundPattern pattern, Type column) {
        if (pattern instanceof BoundPattern.Alternatives alternatives) {
            return alternativesFacts(alternatives, column);
        }
        var bindsName = bindsNameItself(pattern);
        if (!(head(pattern, column) instanceof Head.Constructed(var constructor, var arguments))) {
            return new Facts(true, bindsName, null);
        }
        var argumentTypes = columns.argumentTypes(constructor, column);
        var argumentsIrrefutable = true;
        for (var index = 0; index < arguments.size(); index++) {
            var argument = facts(arguments.get(index), argumentTypes.get(index));
            argumentsIrrefutable &= argument.irrefutable();
            bindsName |= argument.bindsName();
        }
        var irrefutable = argumentsIrrefutable && columns.coverEveryValue(List.of(constructor), column);
        return new Facts(irrefutable, bindsName, argumentsIrrefutable ? constructor : null);
    }

    private Facts alternativesFacts(BoundPattern.Alternatives alternatives, Type column) {
        var bindsName = false;
        var anyIrrefutable = false;
        var constructors = new LinkedHashSet<Constructor>();
        for (var alternative : alternatives.alternatives()) {
            var facts = facts(alternative, column);
            bindsName |= facts.bindsName();
            anyIrrefutable |= facts.irrefutable();
            var constructor = facts.constructor();
            if (constructor != null) {
                constructors.add(constructor);
            }
        }
        var irrefutable = anyIrrefutable || columns.coverEveryValue(constructors, column);
        if (irrefutable && !bindsName) {
            wildcardAlternatives.add(alternatives);
        }
        return new Facts(irrefutable, bindsName, null);
    }

    /// Returns whether `pattern` binds a name itself, not counting its sub-patterns.
    private static boolean bindsNameItself(BoundPattern pattern) {
        return switch (pattern) {
            case BoundPattern.Binding _ -> true;
            case BoundPattern.TypeTest test -> test.binding() != null;
            case BoundPattern.NonNullString test -> test.binding() != null;
            default -> false;
        };
    }

    /// What [#add] finds about a pattern.
    ///
    /// @param irrefutable whether the pattern matches every value of its column
    /// @param bindsName whether it binds a name
    /// @param constructor its constructor, if its argument patterns are all irrefutable; `null` otherwise
    private record Facts(
            boolean irrefutable,
            boolean bindsName,
            @Nullable Constructor constructor) {}
}
