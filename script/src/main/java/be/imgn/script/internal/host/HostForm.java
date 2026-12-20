package be.imgn.script.internal.host;

import be.imgn.script.internal.layout.ColumnLayout;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.save.ScalarSource;
import be.imgn.script.internal.save.StorageScalars;
import be.imgn.script.internal.semantics.Type;
import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/// How a value of one script type crosses to one Java form and back (design 5.19): read from its scalars into a
/// new Java object, never a view of VM storage, or written from a Java object into scalars, new storages
/// included.
///
/// A value is named by the **slots** of its scalars in its source or sink: the position there of each scalar of
/// its type's layout, in layout order, so that a field's or a variant's value is read through the slots its
/// parent gives it. Forms are immutable; [HostForms] builds them.
public abstract sealed class HostForm {

    private final Type type;

    HostForm(Type type) {
        this.type = type;
    }

    /// Returns the script type of the values this form converts.
    public Type type() {
        return type;
    }

    /// Returns the value of entry `entry` of `source` whose scalars are at `slots`, as a new Java object.
    ///
    /// @throws IllegalStateException if a collection's storage is missing, as in a variable whose initialiser
    ///     has not run
    public abstract @Nullable Object read(ScalarSource source, int[] slots, int entry);

    /// Returns whether a value read in this form can be `null`, or hold `null` as an element of the Java array or
    /// list it is: the form of a nullable type, of an `Option` as its payload's class, or of a collection of those.
    public boolean readsNull() {
        return false;
    }

    /// Returns whether a value read in this form can lose a `null`: an `Option` read as an [Optional] whose payload
    /// reads `null`, so that its `Some(null)` reads as empty, or a collection or map of those.
    public boolean dropsNull() {
        return false;
    }

    /// Writes `value` into the scalars of entry `entry` of `sink` at `slots`, creating the storages of its
    /// collections through `shapes`, each held once: by the sink. `what` names the value in messages, such as
    /// `argument 1 ('defs') of function 'spawn'`.
    ///
    /// @throws NullPointerException if `value`, or a part of it, is `null` where its type is not nullable
    /// @throws IllegalArgumentException if `value`, or a part of it, is not a value of its type
    public abstract void write(
            @Nullable Object value, ScalarSink sink, int[] slots, int entry, Shapes shapes, String what);

    /// Returns the slots of a part of a value whose slots are `slots`, the part's scalars being at `positions`
    /// of the value's layout.
    static int[] partSlots(int[] slots, int[] positions) {
        var part = new int[positions.length];
        for (var index = 0; index < positions.length; index++) {
            part[index] = slots[positions[index]];
        }
        return part;
    }

    static int[] consecutive(int from, int count) {
        var slots = new int[count];
        for (var index = 0; index < count; index++) {
            slots[index] = from + index;
        }
        return slots;
    }

    static NullPointerException nullValue(String what, Type type) {
        return new NullPointerException(what + " is null, but its type '" + type.displayName() + "' is not nullable");
    }

    static IllegalArgumentException wrongValue(String what, Type type, String expected, Object value) {
        return new IllegalArgumentException(what + " must be " + expected + " for type '" + type.displayName()
                + "', not " + value.getClass().getName());
    }

    /// Returns the error of a collection read where its storage is missing.
    static IllegalStateException missingStorage(Type type) {
        return new IllegalStateException(
                "a value of type '" + type.displayName() + "' is not initialised: its initialiser has not run");
    }

    /// A value of one scalar: an `i32`, an `i64`, an `f32`, a `bool`, a `string`, or an object of a Java class,
    /// the last two nullable or not. It reads as its box or the object itself.
    static final class ScalarForm extends HostForm {

        /// What the scalar is.
        enum Kind {
            I32,
            I64,
            F32,
            BOOL,
            REFERENCE
        }

        private final Kind kind;

        /// For a reference, the class its objects are instances of.
        private final Class<?> referenceClass;

        private final boolean nullable;

        ScalarForm(Type type, Kind kind, Class<?> referenceClass, boolean nullable) {
            super(type);
            this.kind = kind;
            this.referenceClass = referenceClass;
            this.nullable = nullable;
        }

        @Override
        public @Nullable Object read(ScalarSource source, int[] slots, int entry) {
            return switch (kind) {
                case I32 -> source.intAt(slots[0], entry);
                case I64 -> source.longAt(slots[0], entry);
                case F32 -> source.floatAt(slots[0], entry);
                case BOOL -> source.boolAt(slots[0], entry);
                case REFERENCE -> source.referenceAt(slots[0], entry);
            };
        }

        @Override
        public void write(@Nullable Object value, ScalarSink sink, int[] slots, int entry, Shapes shapes, String what) {
            if (value == null) {
                if (kind != Kind.REFERENCE || !nullable) {
                    throw nullValue(what, type());
                }
                sink.setReference(slots[0], entry, null);
                return;
            }
            if (!referenceClass.isInstance(value)) {
                throw wrongValue(what, type(), expected(), value);
            }
            switch (kind) {
                case I32 -> sink.setInt(slots[0], entry, (Integer) value);
                case I64 -> sink.setLong(slots[0], entry, (Long) value);
                case F32 -> sink.setFloat(slots[0], entry, (Float) value);
                case BOOL -> sink.setBool(slots[0], entry, (Boolean) value);
                default -> sink.setReference(slots[0], entry, value);
            }
        }

        @Override
        public boolean readsNull() {
            return nullable;
        }

        /// Returns what a value of this form must be.
        private String expected() {
            return switch (kind) {
                case I32 -> "an Integer";
                case I64 -> "a Long";
                case F32 -> "a Float";
                case BOOL -> "a Boolean";
                case REFERENCE -> "an instance of " + referenceClass.getName();
            };
        }
    }

    /// A struct, as one of its records: built from its fields' values in a new record through its canonical
    /// constructor, and read back through its accessors, every accessor called before any scalar is written. Both
    /// are called through proxies of their method handles, found with the lookup that opened the record if it is
    /// not public (design 5.15): an exception either throws, unchecked (JLS 8.10.3, 8.10.4), reaches the host
    /// unchanged.
    static final class RecordForm extends HostForm {

        private final Class<?> record;
        private final RecordConstructor constructor;
        private final List<ComponentReader> accessors;
        private final List<String> componentNames;
        private final List<HostForm> components;
        private final List<int[]> positions;

        RecordForm(
                Type type,
                Class<?> record,
                RecordConstructor constructor,
                List<ComponentReader> accessors,
                List<String> componentNames,
                List<HostForm> components,
                List<int[]> positions) {
            super(type);
            this.record = record;
            this.constructor = constructor;
            this.accessors = List.copyOf(accessors);
            this.componentNames = List.copyOf(componentNames);
            this.components = List.copyOf(components);
            this.positions = List.copyOf(positions);
        }

        Class<?> record() {
            return record;
        }

        @Override
        public Object read(ScalarSource source, int[] slots, int entry) {
            var values = new @Nullable Object[components.size()];
            for (var index = 0; index < values.length; index++) {
                values[index] = components.get(index).read(source, partSlots(slots, positions.get(index)), entry);
            }
            return constructor.construct(values);
        }

        @Override
        public void write(@Nullable Object value, ScalarSink sink, int[] slots, int entry, Shapes shapes, String what) {
            if (value == null) {
                throw nullValue(what, type());
            }
            if (value.getClass() != record) {
                throw wrongValue(what, type(), "a " + record.getName(), value);
            }
            var values = new @Nullable Object[components.size()];
            for (var index = 0; index < values.length; index++) {
                values[index] = accessors.get(index).read(value);
            }
            for (var index = 0; index < values.length; index++) {
                components
                        .get(index)
                        .write(
                                values[index],
                                sink,
                                partSlots(slots, positions.get(index)),
                                entry,
                                shapes,
                                "component '" + componentNames.get(index) + "' of " + what);
            }
        }
    }

    /// A struct whose host form is any of its records: the primary record when it is read, the record of the
    /// object when it is written.
    static final class AnyRecordForm extends HostForm {

        private final RecordForm primary;
        private final Map<Class<?>, RecordForm> byRecord;

        AnyRecordForm(Type type, RecordForm primary, Map<Class<?>, RecordForm> byRecord) {
            super(type);
            this.primary = primary;
            this.byRecord = Map.copyOf(byRecord);
        }

        @Override
        public Object read(ScalarSource source, int[] slots, int entry) {
            return primary.read(source, slots, entry);
        }

        @Override
        public void write(@Nullable Object value, ScalarSink sink, int[] slots, int entry, Shapes shapes, String what) {
            if (value == null) {
                throw nullValue(what, type());
            }
            var form = byRecord.get(value.getClass());
            if (form == null) {
                throw wrongValue(what, type(), "a record of the struct", value);
            }
            form.write(value, sink, slots, entry, shapes, what);
        }
    }

    /// An enum whose variants have no fields (a tag alone): a constant of the Java enum mapped to it, or the
    /// variant's name.
    static final class EnumForm extends HostForm {

        private final List<String> names;

        /// The constant of each variant, by tag; empty for names.
        private final List<Object> constants;

        EnumForm(Type type, List<String> names, List<Object> constants) {
            super(type);
            this.names = List.copyOf(names);
            this.constants = List.copyOf(constants);
        }

        @Override
        public Object read(ScalarSource source, int[] slots, int entry) {
            var tag = source.intAt(slots[0], entry);
            return constants.isEmpty() ? names.get(tag) : constants.get(tag);
        }

        @Override
        public void write(@Nullable Object value, ScalarSink sink, int[] slots, int entry, Shapes shapes, String what) {
            if (value == null) {
                throw nullValue(what, type());
            }
            var name = switch (value) {
                case String text -> text;
                case Enum<?> constant when constants.isEmpty() || constants.contains(constant) -> constant.name();
                default -> throw wrongValue(what, type(), expected(), value);
            };
            var tag = names.indexOf(name);
            if (tag < 0) {
                throw new IllegalArgumentException(
                        what + " is '" + name + "', which is no variant of '" + type().displayName() + "'");
            }
            sink.setInt(slots[0], entry, tag);
        }

        private String expected() {
            return constants.isEmpty()
                    ? "a variant's name"
                    : "a constant of " + constants.getFirst().getClass().getName() + " or a variant's name";
        }
    }

    /// An `Option`, as a nullable reference, an [Optional], an [OptionalInt] or an [OptionalLong].
    static final class OptionForm extends HostForm {

        /// The tag of `Some`, the first variant of `Option` (milestone 4 design 7.1).
        private static final int SOME = 0;

        private static final int NONE = 1;

        /// The Java form of an `Option`.
        enum Wrapping {
            NULLABLE,
            OPTIONAL,
            OPTIONAL_INT,
            OPTIONAL_LONG
        }

        private final Wrapping kind;
        private final HostForm payload;
        private final int[] payloadPositions;

        OptionForm(Type type, Wrapping kind, HostForm payload, int[] payloadPositions) {
            super(type);
            this.kind = kind;
            this.payload = payload;
            this.payloadPositions = payloadPositions.clone();
        }

        @Override
        public @Nullable Object read(ScalarSource source, int[] slots, int entry) {
            if (source.intAt(slots[0], entry) != SOME) {
                return switch (kind) {
                    case NULLABLE -> null;
                    case OPTIONAL -> Optional.empty();
                    case OPTIONAL_INT -> OptionalInt.empty();
                    case OPTIONAL_LONG -> OptionalLong.empty();
                };
            }
            var value = payload.read(source, partSlots(slots, payloadPositions), entry);
            return switch (kind) {
                case NULLABLE -> value;
                case OPTIONAL -> Optional.ofNullable(value);
                case OPTIONAL_INT -> OptionalInt.of((Integer) requireValue(value));
                case OPTIONAL_LONG -> OptionalLong.of((Long) requireValue(value));
            };
        }

        @Override
        public boolean readsNull() {
            return kind == Wrapping.NULLABLE;
        }

        @Override
        public boolean dropsNull() {
            return (kind == Wrapping.OPTIONAL && payload.readsNull()) || payload.dropsNull();
        }

        private static Object requireValue(@Nullable Object value) {
            if (value == null) {
                throw new IllegalStateException("a primitive option holds no value");
            }
            return value;
        }

        @Override
        public void write(@Nullable Object value, ScalarSink sink, int[] slots, int entry, Shapes shapes, String what) {
            var present = kind == Wrapping.NULLABLE ? value : unwrap(value, what);
            if (present == null) {
                sink.setInt(slots[0], entry, NONE);
                return;
            }
            sink.setInt(slots[0], entry, SOME);
            payload.write(present, sink, partSlots(slots, payloadPositions), entry, shapes, "the value of " + what);
        }

        /// Returns the payload `value`, an `Optional` of this form's kind, holds, or `null` if it is empty.
        private @Nullable Object unwrap(@Nullable Object value, String what) {
            if (value == null) {
                throw nullValue(what, type());
            }
            return switch (value) {
                case Optional<?> optional when kind == Wrapping.OPTIONAL -> optional.orElse(null);
                case OptionalInt optional
                when kind == Wrapping.OPTIONAL_INT -> optional.isPresent() ? optional.getAsInt() : null;
                case OptionalLong optional
                when kind == Wrapping.OPTIONAL_LONG -> optional.isPresent() ? optional.getAsLong() : null;
                default -> {
                    var expected = switch (kind) {
                        case OPTIONAL_INT -> "an OptionalInt";
                        case OPTIONAL_LONG -> "an OptionalLong";
                        default -> "an Optional";
                    };
                    throw wrongValue(what, type(), expected, value);
                }
            };
        }
    }

    /// An array or a list, as a new Java array or a new unmodifiable [List].
    static final class SequenceForm extends HostForm {

        private final HostForm element;
        private final ColumnLayout columns;
        private final int[] elementSlots;

        /// The component class of the Java array, or `null` for a [List].
        private final @Nullable Class<?> component;

        SequenceForm(Type type, HostForm element, ColumnLayout columns, @Nullable Class<?> component) {
            super(type);
            this.element = element;
            this.columns = columns;
            this.elementSlots = consecutive(0, columns.columns().size());
            this.component = component;
        }

        @Override
        public boolean readsNull() {
            return element.readsNull();
        }

        @Override
        public boolean dropsNull() {
            return element.dropsNull();
        }

        @Override
        public Object read(ScalarSource source, int[] slots, int entry) {
            var reference = source.referenceAt(slots[0], entry);
            var length = reference instanceof Storage storage ? storage.length() : 0;
            var values = new @Nullable Object[length];
            if (reference instanceof Storage storage) {
                var reader = new StorageScalars();
                reader.readFrom(storage, columns);
                for (var index = 0; index < length; index++) {
                    values[index] = element.read(reader, elementSlots, index);
                }
                reader.clear();
            } else if (reference == null) {
                throw missingStorage(type());
            }
            if (component == null) {
                return Collections.unmodifiableList(Arrays.asList(values));
            }
            var array = Array.newInstance(component, length);
            for (var index = 0; index < length; index++) {
                Array.set(array, index, values[index]);
            }
            return array;
        }

        @Override
        public void write(@Nullable Object value, ScalarSink sink, int[] slots, int entry, Shapes shapes, String what) {
            var values = elementsOf(value, what);
            var storage = ColumnStorage.create(shapes.shapeOf(columns.descriptor()), values.size());
            // The storage is the sink's from here on, so that a later element's error leaves nothing unreleased.
            sink.setReference(slots[0], entry, storage);
            var writer = new ColumnWriter(storage, columns);
            for (var index = 0; index < values.size(); index++) {
                element.write(
                        values.get(index), writer, elementSlots, index, shapes, "element " + index + " of " + what);
            }
        }

        private List<@Nullable Object> elementsOf(@Nullable Object value, String what) {
            return switch (value) {
                case null -> throw nullValue(what, type());
                case Collection<?> collection -> new ArrayList<>(collection);
                case Object array
                when array.getClass().isArray() -> {
                    var length = Array.getLength(array);
                    var values = new ArrayList<@Nullable Object>(length);
                    for (var index = 0; index < length; index++) {
                        values.add(Array.get(array, index));
                    }
                    yield values;
                }
                default -> throw wrongValue(what, type(), "a Java array or a Collection", value);
            };
        }
    }

    /// A map, as a new unmodifiable [java.util.SequencedMap] in the map's iteration order: its insertion order.
    /// The host receives maps only.
    static final class MapForm extends HostForm {

        private final HostForm key;
        private final HostForm value;
        private final ColumnLayout columns;
        private final int[] keySlots;
        private final int[] valueSlots;

        MapForm(Type type, HostForm key, HostForm value, ColumnLayout columns) {
            super(type);
            this.key = key;
            this.value = value;
            this.columns = columns;
            var keyCount = columns.keyColumns();
            this.keySlots = consecutive(0, keyCount);
            this.valueSlots = consecutive(keyCount, columns.columns().size() - keyCount);
        }

        @Override
        public boolean dropsNull() {
            return key.dropsNull() || value.dropsNull();
        }

        @Override
        public Object read(ScalarSource source, int[] slots, int entry) {
            var reference = source.referenceAt(slots[0], entry);
            var entries = new LinkedHashMap<@Nullable Object, @Nullable Object>();
            if (reference instanceof MapStorage map) {
                var reader = new StorageScalars();
                reader.readFrom(map, columns);
                for (var index = 0; index < map.entryCount(); index++) {
                    if (map.isLive(index)) {
                        entries.put(key.read(reader, keySlots, index), value.read(reader, valueSlots, index));
                    }
                }
                reader.clear();
            } else if (reference == null) {
                throw missingStorage(type());
            }
            return Collections.unmodifiableSequencedMap(entries);
        }

        @Override
        public void write(
                @Nullable Object written, ScalarSink sink, int[] slots, int entry, Shapes shapes, String what) {
            throw new IllegalStateException("a map is never written from the host");
        }
    }

    /// The shapes of the storages a write creates: the VM's, which reach its meter.
    @FunctionalInterface
    public interface Shapes {

        /// Returns the VM's shape of the storages of descriptor `descriptor`.
        ColumnShape shapeOf(String descriptor);
    }

    /// Builds a record from its components' values: a proxy of the handle of its canonical constructor.
    @FunctionalInterface
    public interface RecordConstructor {

        /// Returns a new record of `values`, in the order of its components.
        Object construct(@Nullable Object[] values);
    }

    /// Reads a component of a record: a proxy of the handle of its accessor.
    @FunctionalInterface
    public interface ComponentReader {

        /// Returns the component's value in `record`.
        @Nullable
        Object read(Object record);
    }
}
