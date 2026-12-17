package be.imgn.script.internal.inspect;

import be.imgn.script.internal.runtime.FunctionIdentity;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.Scheduler;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.runtime.support.Subscription;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.save.ScalarSource;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BuiltinStructs;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.FunctionSymbol;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.semantics.LambdaSymbol;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OpaqueType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.VariantForm;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The inspection text of a value (milestone 9 design 2.2): the language's canonical text form (language 6.10) where
/// the type has one, and otherwise the value as script source would construct it: `Point { x: 1, y: 2 }`,
/// `Shape.Circle { radius: 1.0 }`, `Some(3)`, `["a": 1]`, `fn combat.heal`, `subscription entity.hit`,
/// `<coroutine quests.ask>`, `<Monster>`.
/// A collection shows its first [#MAX_ENTRIES] entries, then how many more it holds; a value nested deeper than
/// [#MAX_DEPTH] levels is written `…`. A text has three totals besides, so that collections sharing their
/// storages, nesting many levels or holding many removed entries never cost more than a debug view can show:
/// once it showed [#MAX_TOTAL_ENTRIES] entries of all its collections, each collection still open shows no more
/// of its entries, and says how many it leaves out, and so does each map once the text skipped
/// [#MAX_REMOVED_SKIPPED] removed map entries; a text longer than [#MAX_CHARACTERS] is cut there, before an
/// escape or a surrogate pair the cut would split, and ends with `…`, a long string being quoted only up to the
/// cut. No script code runs: a declared `toString` is not called.
///
/// Types are named as the caller's scope names them ([be.imgn.script.internal.semantics.CompilingModule]).
public final class InspectionText implements ValueVisitor {

    /// The most entries of a collection the text shows.
    public static final int MAX_ENTRIES = 100;

    /// The most compound values that may enclose a value the text shows.
    public static final int MAX_DEPTH = 16;

    /// The most entries of all its collections together a text shows.
    public static final int MAX_TOTAL_ENTRIES = 1_000;

    /// The most characters of a text, past which it is cut and ends with `…`.
    public static final int MAX_CHARACTERS = 10_000;

    /// The most removed map entries a text skips to reach live ones, past which each map leaves its other entries
    /// out: a map whose entries were mostly removed holds them until its next growth or compaction.
    public static final int MAX_REMOVED_SKIPPED = 100_000;

    private static final String ELISION = "…";

    private static final String SEPARATOR = ", ";

    /// The mark between a lambda's or a handler's name and its ordinal, as a mismatch writes them (`<lambda>#2`).
    private static final String ORDINAL_MARK = "#";

    private final StringBuilder text = new StringBuilder();

    /// For each struct or variant entered and not left, whether its fields are written with their names.
    private final Deque<Boolean> namedFields = new ArrayDeque<>();

    /// How many entries of collections the text showed.
    private int entriesShown;

    /// How many removed map entries the text skipped.
    private int removedSkipped;

    /// Whether the text reached [#MAX_CHARACTERS], which ends it.
    private boolean cut;

    private InspectionText() {}

    /// Returns the text of the value of type `type` whose scalars are at `slots` of entry `entry` in `source`, read
    /// with `walker`.
    public static String of(ValueWalker walker, Type type, ScalarSource source, int[] slots, int entry) {
        var visitor = new InspectionText();
        walker.walk(type, source, slots, entry, visitor);
        if (visitor.cut) {
            visitor.text.append(ELISION);
        }
        return visitor.text.toString();
    }

    /// Returns the text of a value of type `type` held whole in `value`, read with `walker`: a constant's folded
    /// value, an `Integer`, a `Float`, a `Boolean`, a `String` or `null`, a [BoundExpression.CompoundConstant], an
    /// empty collection or a function constant (language 5.2); or a collection's storage.
    public static String ofConstant(ValueWalker walker, Type type, @Nullable Object value) {
        List<@Nullable Object> scalars = value instanceof BoundExpression.CompoundConstant compound
                ? compound.scalars()
                : Collections.singletonList(value);
        var slots = new int[scalars.size()];
        for (var index = 0; index < slots.length; index++) {
            slots[index] = index;
        }
        return of(walker, type, new ConstantScalars(scalars), slots, 0);
    }

    /// Returns how inspection names the function `identity`: its module, then its enclosing functions' names and its
    /// own, outermost first, joined by `.`, each lambda and declared handler followed by `#` and its ordinal, as a
    /// mismatch names them (`combat.heal`, `combat.Money.dollars`, `combat.make.<lambda>#2`, `combat.on hit#1`); a
    /// function taken through a global path is named by the path.
    public static String functionName(FunctionIdentity identity) {
        if (identity.kind() == FunctionIdentity.Kind.GLOBAL_PATH) {
            return identity.name();
        }
        var parts = new ArrayList<String>();
        for (@Nullable FunctionIdentity part = identity; part != null; part = part.enclosing()) {
            var kind = part.kind();
            var hasOrdinal = kind == FunctionIdentity.Kind.LAMBDA || kind == FunctionIdentity.Kind.HANDLER;
            parts.add(hasOrdinal ? part.name() + ORDINAL_MARK + part.ordinal() : part.name());
        }
        parts.add(identity.module());
        Collections.reverse(parts);
        return String.join(".", parts);
    }

    @Override
    public int maxDepth() {
        return MAX_DEPTH;
    }

    @Override
    public boolean visitsEntry(int index) {
        return !cut && index < MAX_ENTRIES && entriesShown < MAX_TOTAL_ENTRIES;
    }

    @Override
    public boolean skipsRemovedEntry() {
        if (removedSkipped == MAX_REMOVED_SKIPPED) {
            return false;
        }
        removedSkipped++;
        return true;
    }

    @Override
    public boolean defersCollection(CollectionType type, Storage storage) {
        return false;
    }

    @Override
    public void visitInt(int value) {
        write(TextForms.of(value));
    }

    @Override
    public void visitLong(long value) {
        write(TextForms.of(value));
    }

    @Override
    public void visitFloat(float value) {
        write(TextForms.of(value));
    }

    @Override
    public void visitBool(boolean value) {
        write(TextForms.of(value));
    }

    @Override
    public void visitUnit() {
        // `Some()` and `Ok()` are constructed without writing their one field: only a positional variant's field can
        // follow an opening parenthesis, the components of a vector never being `()`.
        if (text.isEmpty() || text.charAt(text.length() - 1) != '(') {
            write("()");
        }
    }

    @Override
    public void visitReference(Type type, @Nullable Object value) {
        if (cut) {
            return;
        }
        if (value instanceof String string) {
            // Only what fits is quoted: a long string costs the text its room, not its length.
            cut = !TextForms.appendQuoted(text, string, MAX_CHARACTERS - text.length());
        } else {
            write(referenceText(type, value));
        }
    }

    @Override
    public void visitElided() {
        write(ELISION);
    }

    @Override
    public void enterStruct(StructType type) {
        if (BuiltinStructs.isBuiltin(type)) {
            // `vec3(1.0, 2.0, 3.0)`, the text form of language 6.10.
            write(type.displayName());
            write("(");
            namedFields.push(false);
        } else {
            write(type.displayName());
            write(" { ");
            namedFields.push(true);
        }
    }

    @Override
    public void enterField(int index, String name) {
        if (index > 0) {
            write(SEPARATOR);
        }
        if (Boolean.TRUE.equals(namedFields.peek())) {
            write(name);
            write(": ");
        }
    }

    @Override
    public void exitStruct(StructType type) {
        namedFields.pop();
        write(BuiltinStructs.isBuiltin(type) ? ")" : " }");
    }

    @Override
    public void enterVariant(Type type, int tag) {
        var form = formOf(type, tag);
        if (type instanceof SumType) {
            write(type.displayName());
            write(".");
        }
        write(BuiltinVariants.nameOf(type, tag));
        // `None`, `Outcome.Miss`: a unit variant is its name alone.
        write(
                switch (form) {
                    case NAMED -> " { ";
                    case POSITIONAL -> "(";
                    case UNIT -> "";
                });
        namedFields.push(form == VariantForm.NAMED);
    }

    @Override
    public void exitVariant(Type type, int tag) {
        namedFields.pop();
        write(
                switch (formOf(type, tag)) {
                    case NAMED -> " }";
                    case POSITIONAL -> ")";
                    case UNIT -> "";
                });
    }

    @Override
    public void enterCollection(CollectionType type, int length) {
        write("[");
    }

    @Override
    public void enterEntry(int index) {
        entriesShown++;
        if (index > 0) {
            write(SEPARATOR);
        }
    }

    @Override
    public void enterMapValue() {
        write(": ");
    }

    @Override
    public void exitCollection(CollectionType type, int length, int visited) {
        if (length == 0 && type instanceof MapType) {
            write(":");
        }
        if (visited < length) {
            if (visited > 0) {
                write(SEPARATOR);
            }
            write(ELISION + " " + (length - visited) + " more");
        }
        write("]");
    }

    /// Appends `part` to the text, as much of it as [#MAX_CHARACTERS] leaves room for.
    private void write(String part) {
        if (cut) {
            return;
        }
        var room = MAX_CHARACTERS - text.length();
        if (part.length() <= room) {
            text.append(part);
        } else {
            // Never half a surrogate pair.
            var end = room > 0 && Character.isHighSurrogate(part.charAt(room - 1)) ? room - 1 : room;
            text.append(part, 0, end);
            cut = true;
        }
    }

    /// Returns how the variant of tag `tag` of `type` declares its fields: `Some`, `Ok` and `Err` by position,
    /// `None` none.
    private static VariantForm formOf(Type type, int tag) {
        if (type instanceof SumType(var symbol)) {
            return symbol.variants().get(tag).form();
        }
        return BuiltinVariants.fieldsOf(type, tag).isEmpty() ? VariantForm.UNIT : VariantForm.POSITIONAL;
    }

    private static String referenceText(Type type, @Nullable Object value) {
        return switch (value) {
            case null -> "null";
            case FunctionValue function -> "fn " + functionName(function.slot().identity());
            case BoundExpression.FunctionConstant constant -> "fn " + constantFunctionName(constant);
            case Subscription subscription ->
                subscription.isCancelled() ? "subscription cancelled" : "subscription " + subscription.eventPath();
            case CoroutineHandle coroutine -> coroutineText(coroutine);
            default -> "<" + javaClassName(type, value) + ">";
        };
    }

    /// Returns the text of a coroutine handle (milestone 10 design 2.5): its function, which a coroutine that
    /// ended before a save was taken no longer has once restored.
    private static String coroutineText(CoroutineHandle coroutine) {
        return Scheduler.isEndedShell(coroutine)
                ? "<coroutine ended>"
                : "<coroutine " + functionName(coroutine.resumeSlot().identity()) + ">";
    }

    /// Returns how inspection names the function a folded constant denotes: its module and name, or a lambda's
    /// module and `<lambda>`.
    private static String constantFunctionName(BoundExpression.FunctionConstant constant) {
        return switch (constant.function()) {
            case FunctionSymbol function -> {
                var module = function.module();
                yield module == null ? function.qualifiedName() : module + "." + function.qualifiedName();
            }
            case LambdaSymbol lambda -> lambda.module() + "." + FunctionIdentity.LAMBDA_NAME;
        };
    }

    /// Returns the script name of the class of a Java object of type `type`: the declared class's, or the class's
    /// own name for a type scripts cannot name.
    private static String javaClassName(Type type, Object value) {
        var base = type instanceof NullableType(var nonNull) ? nonNull : type;
        return switch (base) {
            case JavaClassType javaClass -> javaClass.displayName();
            case OpaqueType(var opaqueClass) -> opaqueClass.getName();
            default -> value.getClass().getName();
        };
    }

    /// The scalars of a folded constant, one value per scalar of its type's layout, in layout order.
    private static final class ConstantScalars implements ScalarSource {

        private final List<@Nullable Object> scalars;

        ConstantScalars(List<@Nullable Object> scalars) {
            this.scalars = scalars;
        }

        @Override
        public int intAt(int slot, int entry) {
            return switch (scalars.get(slot)) {
                case Integer value -> value;
                case Boolean value -> value ? 1 : 0;
                case null, default -> throw notOfKind(slot, "an int");
            };
        }

        @Override
        public boolean boolAt(int slot, int entry) {
            if (scalars.get(slot) instanceof Boolean value) {
                return value;
            }
            throw notOfKind(slot, "a bool");
        }

        @Override
        public float floatAt(int slot, int entry) {
            if (scalars.get(slot) instanceof Float value) {
                return value;
            }
            throw notOfKind(slot, "a float");
        }

        @Override
        public long longAt(int slot, int entry) {
            if (scalars.get(slot) instanceof Long value) {
                return value;
            }
            throw notOfKind(slot, "a long");
        }

        @Override
        public @Nullable Object referenceAt(int slot, int entry) {
            return scalars.get(slot);
        }

        private IllegalStateException notOfKind(int slot, String kind) {
            return new IllegalStateException("scalar " + slot + " of a constant does not hold " + kind);
        }
    }
}
