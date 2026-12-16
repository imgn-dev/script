package be.imgn.script.internal.semantics;

import static java.util.Objects.requireNonNull;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.semantics.LocalVariable.LocalKind;
import be.imgn.script.internal.semantics.PredeclaredNames.NameKind;
import be.imgn.script.internal.syntax.Pattern;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.TypeSyntax;
import be.imgn.script.internal.syntax.VariantForm;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import org.jspecify.annotations.Nullable;

/// Binds a pattern against the type of the value it matches, its *expected type*, collecting the variables it binds
/// (milestone 4 design 4.2, 4.3).
///
/// At the top of a pattern (the whole pattern or one of its top-level alternatives) on a nullable `T?`, `_` and a
/// name match only a non-null value, and a name binds it as a `T`; elsewhere they match every value of their
/// position. Every mismatch is E0210, the pattern's type first.
///
/// A pattern with an error is reported once, at its first erroneous sub-pattern, and binds as
/// [BoundPattern.Invalid]; the names it would bind are then variables of the error type, so that their uses in the
/// arm report nothing more. A name is bound at most once in a pattern (E0271).
///
/// Binding recurses once per level of nesting of the patterns that take a value apart (struct and variant patterns),
/// through [#bindAt(Pattern, Type, boolean)] and the method that binds their fields, and no deeper.
final class PatternBinder {

    /// The name of the type that `string s` tests for.
    private static final String STRING_TYPE_NAME = "string";

    private final BindingContext context;
    private final ValuePatternBinder values;
    private final PatternPaths paths;

    /// The variables bound so far by the pattern being bound, by name, in written order.
    private SequencedMap<String, LocalVariable> bound = new LinkedHashMap<>();

    /// While an alternative after the first is bound: the variables the first one bound, which this one binds
    /// again; `null` otherwise.
    private @Nullable SequencedMap<String, LocalVariable> boundByFirstAlternative;

    /// Whether an error was reported in the pattern being bound.
    private boolean failed;

    /// While the pattern of a field of type `()` is bound: the path of its variant, as written, which E0256 names;
    /// `null` otherwise.
    private @Nullable String unitFieldHolder;

    PatternBinder(BindingContext context) {
        this.context = context;
        this.values = new ValuePatternBinder(context);
        this.paths = new PatternPaths(context);
    }

    /// Binds `pattern`, the whole pattern of an arm or an `if let`, against a value of type `expected`. The bindings
    /// are checked to be declarable (E0214, E0215, W0001) but not declared.
    Result bind(Pattern pattern, Type expected) {
        if (expected == NeverType.NEVER) {
            return bindUnchecked(pattern);
        }
        bound = new LinkedHashMap<>();
        boundByFirstAlternative = null;
        failed = false;
        unitFieldHolder = null;
        var boundPattern = bindAt(pattern, expected, true);
        if (failed) {
            return new Result(new BoundPattern.Invalid(pattern.span()), erroneousBindings(pattern));
        }
        return new Result(boundPattern, List.copyOf(bound.values()));
    }

    /// Binds `pattern` against a value of type `never`, which never exists, so that the pattern is never tested
    /// (milestone 4 design 3.5): as against an erroneous value, its types are not checked, and the names it binds
    /// are variables of type `never`, whose uses are not checked either. The pattern itself is a wildcard, which
    /// nothing reads, since the `match` or `if let` lowers to its scrutinee alone.
    private Result bindUnchecked(Pattern pattern) {
        var unchecked = bind(pattern, BuiltinType.ERROR);
        var bindings = new ArrayList<LocalVariable>();
        for (var binding : unchecked.bindings()) {
            bindings.add(new LocalVariable(binding.name(), NeverType.NEVER, binding.kind(), binding.declarationSpan()));
        }
        return new Result(new BoundPattern.Wildcard(false, pattern.span()), bindings);
    }

    /// Binds `pattern` against a value of type `expected`, at the top of the whole pattern if `top`.
    private BoundPattern bindAt(Pattern pattern, Type expected, boolean top) {
        var boundPattern = switch (pattern) {
            case Pattern.WildcardPattern wildcard ->
                new BoundPattern.Wildcard(isNonNullTest(expected, top), wildcard.span());
            case Pattern.BindingPattern name -> bindName(name, expected, top);
            case Pattern.ValuePattern value -> values.bind(value, expected);
            case Pattern.TypePattern typePattern -> bindTypePattern(typePattern, expected);
            case Pattern.PathPattern path -> bindPath(path, expected);
            case Pattern.AlternativePattern alternatives -> bindAlternatives(alternatives, expected, top);
            case Pattern.StructPattern struct -> bindStruct(struct, expected);
            case Pattern.VariantPattern variant -> bindPositional(variant, expected);
        };
        if (boundPattern instanceof BoundPattern.Invalid) {
            failed = true;
        }
        return boundPattern;
    }

    /// Returns whether `_` or a name at this place matches only non-null values: at the top of the pattern, on a
    /// nullable value (design 4.3).
    private static boolean isNonNullTest(Type expected, boolean top) {
        return top && expected instanceof NullableType;
    }

    /// Binds a single name: a unit variant if it names a variant of the expected sum type or a built-in variant,
    /// else a binding (design 4.2, "Names and variants"). A field of type `()` cannot be bound (E0256).
    private BoundPattern bindName(Pattern.BindingPattern name, Type expected, boolean top) {
        if (VariantBinder.isBuiltinVariant(name.name()) || namesVariant(expected, name.name())) {
            return bindUnitVariant(List.of(name.name()), expected, name.span());
        }
        var holder = unitFieldHolder;
        if (holder != null && expected.equals(BuiltinType.UNIT)) {
            context.report(DiagnosticCode.NO_VALUE_TO_BIND, name.span(), holder, name.name(), holder, holder);
            return new BoundPattern.Invalid(name.span());
        }
        var nonNull = isNonNullTest(expected, top);
        var type = nonNull ? NullableType.nonNullBase(expected) : expected;
        var variable = bindVariable(name.name(), type, name.span());
        if (variable == null) {
            return new BoundPattern.Invalid(name.span());
        }
        if (boundByFirstAlternative == null) {
            warnIfLooksLikeConstant(name, expected);
        }
        return new BoundPattern.Binding(variable, nonNull, name.span());
    }

    /// Returns whether `name` is a variant of `expected`, a sum type.
    private static boolean namesVariant(Type expected, String name) {
        return expected instanceof SumType(var symbol) && symbol.variant(name) != null;
    }

    /// Returns the variable `name` binds, of type `type`, declared at `span`, and records it as bound; or `null`
    /// after reporting that the pattern binds it already (E0271) or that it cannot be declared. An
    /// alternative after the first binds the same variable as the first when its name and type are the same, so
    /// that every alternative stores into the same local.
    private @Nullable LocalVariable bindVariable(String name, Type type, SourceSpan span) {
        if (bound.containsKey(name)) {
            context.report(DiagnosticCode.NAME_BOUND_TWICE, span, name);
            return null;
        }
        var first = boundByFirstAlternative;
        var shared = first == null ? null : first.get(name);
        LocalVariable variable;
        if (shared != null && shared.type().equals(type)) {
            variable = shared;
        } else if (first == null && !context.checkDeclarable(name, span)) {
            return null;
        } else {
            // A name of a later alternative that differs from the first is reported once all are bound (E0270).
            variable = new LocalVariable(name, type, LocalKind.LET, span);
        }
        bound.put(name, variable);
        return variable;
    }

    /// Warns when the binding `name` looks like a comparison with a constant or a type test (W0005, design 4.2): its
    /// name is a constant of the expected Java enum, a constant in scope (of the module or the global scope), or a
    /// declared Java class.
    private void warnIfLooksLikeConstant(Pattern.BindingPattern name, Type expected) {
        var detail = lookAlikeDetail(name.name(), expected);
        if (detail != null) {
            context.report(DiagnosticCode.BINDING_LOOKS_LIKE_CONSTANT, name.span(), name.name(), detail);
        }
    }

    private @Nullable String lookAlikeDetail(String name, Type expected) {
        if (NullableType.nonNullBase(expected) instanceof JavaClassType(var declaredClass)
                && context.isVisibleEnumConstant(declaredClass, name)) {
            return "it does not compare with the constant '" + declaredClass.scriptName() + "." + name + "'";
        }
        var symbol = context.scope().lookup(name);
        if (symbol instanceof ConstantSymbol || (symbol == null && context.isGlobalConstant(name))) {
            return "it does not compare with the constant '" + name + "'";
        }
        if (symbol == null && context.isGlobalClass(name)) {
            return "to test the type, write '" + name + " _'";
        }
        return null;
    }

    /// Binds `Type name`, `Type _`, `string s` or `string _` (design 4.2, "Type patterns"). A declared class must be
    /// tested on a value of a Java class type (E0210) whose class is not provably disjoint from it (E0275);
    /// `string` on a `string?`.
    private BoundPattern bindTypePattern(Pattern.TypePattern pattern, Type expected) {
        var typeSyntax = pattern.type();
        if (typeSyntax.name().equals(STRING_TYPE_NAME) && typeSyntax.arguments().isEmpty()) {
            return bindNonNullString(pattern, expected);
        }
        var declaredClass = declaredClassNamed(typeSyntax);
        if (declaredClass == null) {
            context.reportUnknown(DiagnosticCode.UNKNOWN_TYPE, typeSyntax.span(), typeSyntax.name());
            return new BoundPattern.Invalid(pattern.span());
        }
        context.recordJavaClass(typeSyntax.span(), declaredClass);
        if (!canBeTestedFor(expected, declaredClass, pattern.span())) {
            return new BoundPattern.Invalid(pattern.span());
        }
        var name = pattern.binding();
        var variable = name == null ? null : bindVariable(name, new JavaClassType(declaredClass), bindingSpan(pattern));
        return name != null && variable == null
                ? new BoundPattern.Invalid(pattern.span())
                : new BoundPattern.TypeTest(declaredClass, variable, pattern.span());
    }

    /// Returns whether a value of type `expected` can be tested for `declaredClass`, or reports at `span` why not: it
    /// is not of a Java class type (E0210), or its class and `declaredClass` are provably disjoint (E0275).
    private boolean canBeTestedFor(Type expected, DeclaredClass declaredClass, SourceSpan span) {
        var expectedBase = NullableType.nonNullBase(expected);
        var valueClass = javaClassOf(expectedBase);
        if (!expected.isError() && valueClass == null) {
            reportMismatch(declaredClass.scriptName(), expected, span);
            return false;
        }
        if (valueClass != null && TypeRelations.provablyDisjoint(valueClass, declaredClass.javaClass())) {
            context.report(
                    DiagnosticCode.TYPE_PATTERN_NEVER_MATCHES,
                    span,
                    expectedBase.displayName(),
                    declaredClass.scriptName());
            return false;
        }
        return true;
    }

    /// Binds `string s` or `string _`, which only a `string?` can be tested for.
    private BoundPattern bindNonNullString(Pattern.TypePattern pattern, Type expected) {
        var nullableString = new NullableType(BuiltinType.STRING);
        if (!expected.isError() && !expected.equals(nullableString)) {
            reportMismatch(nullableString.displayName(), expected, pattern.span());
            return new BoundPattern.Invalid(pattern.span());
        }
        var name = pattern.binding();
        var variable = name == null ? null : bindVariable(name, BuiltinType.STRING, bindingSpan(pattern));
        return name != null && variable == null
                ? new BoundPattern.Invalid(pattern.span())
                : new BoundPattern.NonNullString(variable, pattern.span());
    }

    /// Returns the declared class that a type pattern names, or `null` if it names none: a type of the module hides a
    /// declared class of the same name, and type arguments belong to script types only.
    private @Nullable DeclaredClass declaredClassNamed(TypeSyntax.Named type) {
        if (!type.arguments().isEmpty() || context.scope().lookup(type.name()) instanceof TypeSymbol) {
            return null;
        }
        return context.globalClass(type.name());
    }

    /// Returns the Java class of the values of `type` that a type pattern can test, or `null` if `type` is not a
    /// Java class type or an opaque type.
    private static @Nullable Class<?> javaClassOf(Type type) {
        return switch (type) {
            case JavaClassType(var declaredClass) -> declaredClass.javaClass();
            case OpaqueType(var javaClass) -> javaClass;
            default -> null;
        };
    }

    /// Returns the span of the name that ends `pattern`, a type pattern with a binding.
    private static SourceSpan bindingSpan(Pattern.TypePattern pattern) {
        var end = pattern.span().end();
        return new SourceSpan(end - requireNonNull(pattern.binding()).length(), end);
    }

    /// Binds a path of two or more names (design 4.2, "Qualified paths"): a unit variant if its type part names a sum
    /// type or starts with an imported module, else a constant of the expected Java enum.
    private BoundPattern bindPath(Pattern.PathPattern pattern, Type expected) {
        var path = pattern.path();
        var typeName = String.join(".", path.subList(0, path.size() - 1));
        if (context.scope().lookup(typeName) instanceof SumTypeSymbol
                || context.scope().lookup(path.getFirst()) instanceof ModuleSymbol) {
            // A sum type of the module, or a path through an imported module (milestone 6 design 6.2).
            return bindUnitVariant(path, expected, pattern.span());
        }
        var enumClass = expected.isError() ? null : expectedClassNamed(typeName, expected, pattern.span());
        if (enumClass == null) {
            return new BoundPattern.Invalid(pattern.span());
        }
        var constant = path.getLast();
        if (!context.isVisibleEnumConstant(enumClass, constant)) {
            context.report(DiagnosticCode.MEMBER_NOT_FOUND, pattern.span(), typeName, constant);
            return new BoundPattern.Invalid(pattern.span());
        }
        context.recordJavaClass(pattern.span(), enumClass);
        context.javaClasses()
                .model(enumClass)
                .field(constant)
                .ifPresent(field -> context.recordJavaMember(pattern.span(), field));
        return new BoundPattern.EnumConstant(enumClass, constant, pattern.span());
    }

    /// Binds a unit variant written as `path`: `Miss`, `None`, `Outcome.Miss`.
    private BoundPattern bindUnitVariant(List<String> path, Type expected, SourceSpan span) {
        var target = paths.resolve(path, VariantForm.UNIT, expected, span);
        return target == null
                ? new BoundPattern.Invalid(span)
                : new BoundPattern.Variant(target.type(), target.tag(), List.of(), span);
    }

    /// Binds `Path { field: pattern, ... }`, a struct or a variant with named fields (design 4.2, "Fields"): each
    /// field at most once (E0261), and every field unless `..` ends the list (E0274); `x` alone stands for `x: x`.
    /// The fields the pattern does not mention match every value.
    private BoundPattern bindStruct(Pattern.StructPattern pattern, Type expected) {
        var span = pattern.span();
        var target = paths.resolve(pattern.path(), VariantForm.NAMED, expected, span);
        if (target == null) {
            return new BoundPattern.Invalid(span);
        }
        var fields = target.fields();
        var fieldPatterns = new ArrayList<BoundPattern>();
        for (var index = 0; index < fields.size(); index++) {
            fieldPatterns.add(new BoundPattern.Wildcard(false, span));
        }
        var given = new boolean[fields.size()];
        for (var fieldPattern : pattern.fields()) {
            var index = indexOfField(fields, fieldPattern.name());
            if (!namesFieldNotGiven(target, index, given, fieldPattern)) {
                failed = true;
                break;
            }
            given[index] = true;
            recordField(target, fields.get(index), fieldPattern.nameSpan());
            fieldPatterns.set(
                    index, bindAt(patternOf(fieldPattern), fields.get(index).type(), false));
            if (failed) {
                break;
            }
        }
        if (!failed && !pattern.rest() && reportedMissingField(target, given, span)) {
            failed = true;
        }
        return failed ? new BoundPattern.Invalid(span) : structuralPattern(target, fieldPatterns, span);
    }

    /// Records for an editor that the name written at `span` refers to `field` of `target`, a struct or a variant
    /// of a sum type; a field of a built-in variant is not recorded.
    private void recordField(PatternPaths.Target target, FieldSymbol field, SourceSpan span) {
        var owner = TypeSymbol.of(target.type());
        if (owner instanceof SumTypeSymbol sum) {
            context.recordField(span, field, sum, sum.variants().get(target.tag()));
        } else if (owner != null) {
            context.recordField(span, field, owner, null);
        }
    }

    /// Returns the index of the field named `name` among `fields`, or `-1` if there is none.
    private static int indexOfField(List<FieldSymbol> fields, String name) {
        for (var index = 0; index < fields.size(); index++) {
            if (fields.get(index).name().equals(name)) {
                return index;
            }
        }
        return -1;
    }

    /// Returns whether `fieldPattern` names a field of `target`, the one at `index`, that the pattern has not
    /// `given` yet; or reports that it names none (E0230) or one already given (E0261).
    private boolean namesFieldNotGiven(
            PatternPaths.Target target, int index, boolean[] given, Pattern.FieldPattern fieldPattern) {
        if (index < 0) {
            context.report(
                    DiagnosticCode.MEMBER_NOT_FOUND, fieldPattern.nameSpan(), target.path(), fieldPattern.name());
            return false;
        }
        if (given[index]) {
            context.report(DiagnosticCode.FIELD_GIVEN_TWICE, fieldPattern.nameSpan(), fieldPattern.name());
            return false;
        }
        return true;
    }

    /// Returns the pattern of a field: the one written, or the name of the field for the shorthand `x`.
    private static Pattern patternOf(Pattern.FieldPattern fieldPattern) {
        var pattern = fieldPattern.pattern();
        return pattern == null ? new Pattern.BindingPattern(fieldPattern.name(), fieldPattern.nameSpan()) : pattern;
    }

    /// Reports, at `span`, the first field of `target` in declaration order that is not `given` (E0274), and
    /// returns whether there is one.
    private boolean reportedMissingField(PatternPaths.Target target, boolean[] given, SourceSpan span) {
        for (var index = 0; index < given.length; index++) {
            if (!given[index]) {
                var field = target.fields().get(index);
                context.report(DiagnosticCode.PATTERN_FIELD_MISSING, span, target.path(), field.name());
                return true;
            }
        }
        return false;
    }

    /// Returns the pattern matching `target`, a struct or a variant, whose fields in declaration order match
    /// `fieldPatterns`.
    private static BoundPattern structuralPattern(
            PatternPaths.Target target, List<BoundPattern> fieldPatterns, SourceSpan span) {
        if (!(target.type() instanceof StructType structType)) {
            return new BoundPattern.Variant(target.type(), target.tag(), fieldPatterns, span);
        }
        var fields = new ArrayList<BoundFieldPattern>();
        for (var index = 0; index < fieldPatterns.size(); index++) {
            fields.add(new BoundFieldPattern(target.fields().get(index), fieldPatterns.get(index)));
        }
        return new BoundPattern.Struct(structType, fields, span);
    }

    /// Binds `Path(pattern, ...)`, a variant with positional fields: one pattern per field (E0273). `Some()`, `Ok()`
    /// and `Err()` match a field of type `()`, which `Ok(_)` also matches but which no name can bind (E0256, design
    /// 3.7).
    private BoundPattern bindPositional(Pattern.VariantPattern pattern, Type expected) {
        var span = pattern.span();
        var target = paths.resolve(pattern.path(), VariantForm.POSITIONAL, expected, span);
        if (target == null || !hasPatternPerField(target, pattern.arguments(), span)) {
            return new BoundPattern.Invalid(span);
        }
        var fields = target.fields();
        var arguments = pattern.arguments();
        var fieldPatterns = new ArrayList<BoundPattern>();
        var outerHolder = unitFieldHolder;
        for (var index = 0; index < arguments.size() && !failed; index++) {
            var fieldType = fields.get(index).type();
            unitFieldHolder = fieldType.equals(BuiltinType.UNIT) ? target.path() : null;
            fieldPatterns.add(bindAt(arguments.get(index), fieldType, false));
        }
        unitFieldHolder = outerHolder;
        if (arguments.isEmpty() && !fields.isEmpty()) {
            fieldPatterns.add(new BoundPattern.Wildcard(false, span));
        }
        return failed
                ? new BoundPattern.Invalid(span)
                : new BoundPattern.Variant(target.type(), target.tag(), fieldPatterns, span);
    }

    /// Returns whether `arguments` give one pattern per field of `target`, or none for a single field of type `()`;
    /// or reports that they do not: E0210 for `Some()`, `Ok()` or `Err()` on a field of another type, as for their
    /// constructions, and E0273 otherwise.
    private boolean hasPatternPerField(PatternPaths.Target target, List<Pattern> arguments, SourceSpan span) {
        var fields = target.fields();
        if (arguments.size() == fields.size()) {
            return true;
        }
        var fieldType = fields.size() == 1 ? fields.getFirst().type() : null;
        if (arguments.isEmpty() && BuiltinType.UNIT.equals(fieldType)) {
            return true;
        }
        if (arguments.isEmpty() && fieldType != null && !(target.type() instanceof SumType)) {
            reportMismatch(fieldType.displayName(), BuiltinType.UNIT, span);
            return false;
        }
        var plural = fields.size() == 1 ? "" : "s";
        context.report(
                DiagnosticCode.PATTERN_FIELD_COUNT, span, target.path(), fields.size(), plural, arguments.size());
        return false;
    }

    /// Returns the declared class `typeName` names when it is the class of the values of type `expected`, or `null`
    /// after reporting at `span` that it names no type (E0229) or another type (E0210).
    private @Nullable DeclaredClass expectedClassNamed(String typeName, Type expected, SourceSpan span) {
        var namedClass = context.scope().lookup(typeName) == null ? context.globalClass(typeName) : null;
        if (namedClass == null && !namesType(typeName)) {
            context.reportUnknown(DiagnosticCode.UNKNOWN_TYPE, span, typeName);
            return null;
        }
        if (namedClass == null || !NullableType.nonNullBase(expected).equals(new JavaClassType(namedClass))) {
            reportMismatch(typeName, expected, span);
            return null;
        }
        return namedClass;
    }

    /// Returns whether `name` names a type in scope that is not a declared class: a type of the module, or a built-in
    /// type.
    private boolean namesType(String name) {
        var predeclared = PredeclaredNames.lookup(name);
        return context.scope().lookup(name) instanceof TypeSymbol
                || (predeclared != null && predeclared.kind() == NameKind.TYPE);
    }

    /// Binds alternatives (design 4.2, "Alternatives"): each binds the same names with the same types as the first,
    /// the same variables (E0270 on the first alternative that differs).
    private BoundPattern bindAlternatives(Pattern.AlternativePattern pattern, Type expected, boolean top) {
        var outer = bound;
        var outerFirst = boundByFirstAlternative;
        SequencedMap<String, LocalVariable> firstBindings = null;
        var alternatives = new ArrayList<BoundPattern>();
        try {
            for (var alternative : pattern.alternatives()) {
                bound = new LinkedHashMap<>(outer);
                boundByFirstAlternative = firstBindings;
                var boundAlternative = bindAt(alternative, expected, top);
                if (failed) {
                    return new BoundPattern.Invalid(pattern.span());
                }
                var added = addedTo(outer, bound);
                if (firstBindings == null) {
                    firstBindings = added;
                } else if (reportedDifference(firstBindings, added, alternative.span())) {
                    return new BoundPattern.Invalid(pattern.span());
                }
                alternatives.add(boundAlternative);
            }
        } finally {
            bound = outer;
            boundByFirstAlternative = outerFirst;
        }
        if (firstBindings != null) {
            bound.putAll(firstBindings);
        }
        return new BoundPattern.Alternatives(alternatives, pattern.span());
    }

    /// Returns the variables of `all` that `before` does not hold, in order.
    private static SequencedMap<String, LocalVariable> addedTo(
            SequencedMap<String, LocalVariable> before, SequencedMap<String, LocalVariable> all) {
        var added = new LinkedHashMap<String, LocalVariable>();
        all.forEach((name, variable) -> {
            if (!before.containsKey(name)) {
                added.put(name, variable);
            }
        });
        return added;
    }

    /// Reports, at `span`, the first difference between the variables of the first alternative and those of a later
    /// one (E0270), and returns whether there is one.
    private boolean reportedDifference(
            SequencedMap<String, LocalVariable> first, SequencedMap<String, LocalVariable> later, SourceSpan span) {
        var difference = firstDifference(first, later);
        if (difference != null) {
            context.report(DiagnosticCode.ALTERNATIVES_BIND_DIFFERENTLY, span, difference);
        }
        return difference != null;
    }

    /// Returns the first difference between the variables of the first alternative and those of a later one, or
    /// `null` if there is none: in the later alternative's order, a name the first does not bind or binds with
    /// another type, then a name of the first that the later one does not bind.
    private static @Nullable String firstDifference(
            SequencedMap<String, LocalVariable> first, SequencedMap<String, LocalVariable> later) {
        for (var variable : later.values()) {
            var difference = differenceFrom(first.get(variable.name()), variable);
            if (difference != null) {
                return difference;
            }
        }
        for (var name : first.sequencedKeySet()) {
            if (!later.containsKey(name)) {
                return notBoundEverywhere(name);
            }
        }
        return null;
    }

    /// Returns how `variable`, bound by a later alternative, differs from `firstVariable`, the variable of its name
    /// that the first alternative binds, if any; `null` if it does not.
    private static @Nullable String differenceFrom(@Nullable LocalVariable firstVariable, LocalVariable variable) {
        if (firstVariable == null) {
            return notBoundEverywhere(variable.name());
        }
        if (firstVariable.type().equals(variable.type())) {
            return null;
        }
        return "'" + variable.name() + "' has type '" + firstVariable.type().displayName()
                + "' in one alternative and '" + variable.type().displayName() + "' in another";
    }

    private static String notBoundEverywhere(String name) {
        return "'" + name + "' is not bound in every alternative";
    }

    /// Reports a pattern of the type named `patternType` on a value of type `expected` (E0210, the pattern's type
    /// first).
    private void reportMismatch(String patternType, Type expected, SourceSpan span) {
        context.report(DiagnosticCode.TYPE_MISMATCH, span, patternType, expected.displayName());
    }

    /// Returns a variable of the error type for each name that `pattern`, which has an error, would bind, once each,
    /// in written order: a name that may be declared, neither a predeclared name nor a type of the module, and
    /// not a built-in variant. It walks the syntax with an explicit stack rather than by recursion.
    private List<LocalVariable> erroneousBindings(Pattern pattern) {
        var variables = new LinkedHashMap<String, LocalVariable>();
        var pending = new ArrayDeque<Pattern>();
        pending.push(pattern);
        while (!pending.isEmpty()) {
            var current = pending.pop();
            var name = boundName(current);
            if (name != null && isDeclarableSilently(name) && !variables.containsKey(name)) {
                variables.put(name, new LocalVariable(name, BuiltinType.ERROR, LocalKind.LET, current.span()));
            }
            var parts = partsOf(current);
            for (var index = parts.size() - 1; index >= 0; index--) {
                pending.push(parts.get(index));
            }
        }
        return List.copyOf(variables.values());
    }

    private static @Nullable String boundName(Pattern pattern) {
        return switch (pattern) {
            case Pattern.BindingPattern name -> VariantBinder.isBuiltinVariant(name.name()) ? null : name.name();
            case Pattern.TypePattern typePattern -> typePattern.binding();
            default -> null;
        };
    }

    /// Returns the sub-patterns of `pattern`, in written order; a field written alone, `x`, stands for `x: x`.
    private static List<Pattern> partsOf(Pattern pattern) {
        return switch (pattern) {
            case Pattern.AlternativePattern alternatives -> alternatives.alternatives();
            case Pattern.VariantPattern variant -> variant.arguments();
            case Pattern.StructPattern struct -> {
                var parts = new ArrayList<Pattern>();
                for (var field : struct.fields()) {
                    var fieldPattern = field.pattern();
                    parts.add(
                            fieldPattern == null
                                    ? new Pattern.BindingPattern(field.name(), field.nameSpan())
                                    : fieldPattern);
                }
                yield parts;
            }
            default -> List.of();
        };
    }

    private boolean isDeclarableSilently(String name) {
        return PredeclaredNames.lookup(name) == null && !(context.scope().lookup(name) instanceof TypeSymbol);
    }

    /// A pattern bound against the type of the value it matches.
    ///
    /// @param pattern the bound pattern, [BoundPattern.Invalid] after an error
    /// @param bindings the variables it binds, in written order, to be declared for its arm; after an error, a
    ///     variable of the error type for each name it would bind
    record Result(BoundPattern pattern, List<LocalVariable> bindings) {

        Result {
            bindings = List.copyOf(bindings);
        }
    }
}
