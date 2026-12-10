package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.vm.GlobalEntry;
import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Global variables of struct types (milestone 4 design 8.3): defined with the token of a record declared or mapped
/// as a struct, stored in one cell per scalar, read and written by the host through the bridge unit of their
/// definition. Public, so that the records nested in it can be declared.
public class GlobalStructVariableTest {

    private static final Duration MAXIMUM_WAIT = Duration.ofSeconds(5);

    /// The refusal of a definition of `spawn` that the code of its record changed while it wrote the initial value.
    private static final String REDEFINED_WHILE_WRITTEN = "cannot define 'spawn': the code of its record changed "
            + "its definition while the initial value was being written";

    /// How long the collection loop sleeps between two collections, in milliseconds.
    private static final long COLLECTION_PAUSE = 10;

    private final List<String> printed = new ArrayList<>();

    /// Creates the test; public, as the class is.
    public GlobalStructVariableTest() {}

    @Test
    void theHostReadsAndWritesAStructGlobalAsItsRecord() {
        var vm = newVm();
        var initial = new Position(1, 2, 3);

        var spawn = vm.defineVariable("world.spawn", ScriptType.of(Position.class), initial);

        assertThat(spawn.get()).isEqualTo(initial).isNotSameAs(initial);
        assertThat(spawn.get()).isNotSameAs(spawn.get());
        assertThat(spawn.type()).isEqualTo(ScriptType.of(Position.class));
        assertThat(spawn.isReadOnly()).isFalse();
        assertThat(spawn).hasToString("GlobalVariable[world.spawn: vec3 (record " + Position.class.getName() + ")]");
        spawn.set(new Position(4, 5, 6));
        assertThat(spawn.get()).isEqualTo(new Position(4, 5, 6));
        assertThat(vm.variable("world.spawn").get()).isEqualTo(new Position(4, 5, 6));
    }

    @Test
    void theHostSetsAReadOnlyStructGlobal() {
        var vm = newVm();

        var spawn = vm.defineReadOnlyVariable("world.spawn", ScriptType.of(Position.class), new Position(1, 2, 3));
        spawn.set(new Position(7, 8, 9));

        assertThat(spawn.isReadOnly()).isTrue();
        assertThat(spawn.get()).isEqualTo(new Position(7, 8, 9));
        assertThat(spawn)
                .hasToString("GlobalVariable[world.spawn: read-only vec3 (record " + Position.class.getName() + ")]");
    }

    /// Every kind of scalar: `bool`, `string`, `string?`, a nested record, a nullable declared class and a nullable
    /// nested record, each written and read back.
    @Test
    void everyKindOfComponentRoundTrips() {
        var vm = newVm();
        var owner = new Owner();
        var flags = vm.defineVariable("flags", ScriptType.of(Flags.class), new Flags(true, "a", null));
        var placement = vm.defineVariable(
                "placement", ScriptType.of(Placement.class), new Placement("gate", new Position(1, 2, 3), null, null));

        assertThat(flags.get()).isEqualTo(new Flags(true, "a", null));
        assertThat(placement.get()).isEqualTo(new Placement("gate", new Position(1, 2, 3), null, null));
        flags.set(new Flags(false, "b", "note"));
        placement.set(new Placement("door", new Position(4, 5, 6), owner, new Position(7, 8, 9)));
        assertThat(flags.get()).isEqualTo(new Flags(false, "b", "note"));
        assertThat(placement.get())
                .isEqualTo(new Placement("door", new Position(4, 5, 6), owner, new Position(7, 8, 9)));
        placement.set(new Placement("gate", new Position(1, 2, 3), null, null));
        assertThat(placement.get()).isEqualTo(new Placement("gate", new Position(1, 2, 3), null, null));
    }

    @Test
    void theTypedAccessorsRefuseAStructGlobal() {
        var vm = newVm();
        var spawn = vm.defineVariable("spawn", ScriptType.of(Position.class), new Position(1, 2, 3));
        var message = "'spawn' is of type '" + Position.class.getName() + "', not '";

        assertThatThrownBy(spawn::getInt)
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(message + "i32'");
        assertThatThrownBy(() -> spawn.setInt(1)).isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(spawn::getFloat)
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(message + "f32'");
        assertThatThrownBy(() -> spawn.setFloat(1)).isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(spawn::getBoolean).isExactlyInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> spawn.setBoolean(true)).isExactlyInstanceOf(IllegalStateException.class);
    }

    /// Only the variable's own record class passes, not another record of the same struct, and not `null`.
    @Test
    void aValueMustBeAnInstanceOfTheVariablesRecord() {
        var vm = newVm();
        var spawn = vm.defineVariable("spawn", ScriptType.of(Position.class), new Position(1, 2, 3));
        var other = vm.defineVariable("other", ScriptType.of(OtherPosition.class), new OtherPosition(1, 2, 3));

        assertThatThrownBy(() -> spawn.set(null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("value");
        assertThatThrownBy(() -> spawn.set(new OtherPosition(4, 5, 6)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the value of 'spawn' must be an instance of " + Position.class.getName()
                        + " for type 'vec3', not an " + OtherPosition.class.getName());
        assertThatThrownBy(() -> spawn.set(1)).isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> other.set(new Position(4, 5, 6)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the value of 'other' must be an instance of " + OtherPosition.class.getName()
                        + " for type 'vec3', not a " + Position.class.getName());
        other.set(new OtherPosition(4, 5, 6));
        assertThat(spawn.get()).isEqualTo(new Position(1, 2, 3));
        assertThat(other.get()).isEqualTo(new OtherPosition(4, 5, 6));
        assertThat(other.type()).isEqualTo(ScriptType.of(OtherPosition.class));
    }

    @Test
    void anInitialValueMustBeAnInstanceOfTheRecord() {
        var vm = newVm();

        assertThatThrownBy(() -> vm.defineVariable("spawn", ScriptType.of(Position.class), null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("initialValue");
        assertThatThrownBy(() -> vm.defineVariable("spawn", ScriptType.of(Position.class), new OtherPosition(1, 2, 3)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the initial value of 'spawn' must be an instance of " + Position.class.getName()
                        + " for type 'vec3', not an " + OtherPosition.class.getName());
        assertThatThrownBy(() -> vm.variable("spawn")).isExactlyInstanceOf(IllegalArgumentException.class);
    }

    /// An accessor that throws stops `set` before any cell is written; the exception reaches the host unchanged.
    @Test
    void aThrowingAccessorLeavesEveryCellAsItWas() {
        var vm = newVm();
        var fragile = vm.defineVariable("fragile", ScriptType.of(Fragile.class), new Fragile(5, 6));

        assertThatThrownBy(() -> fragile.set(new Fragile(0, 7)))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(Fragile.MESSAGE);
        assertThat(fragile.get()).isEqualTo(new Fragile(5, 6));
    }

    /// A `null` component that the struct declares non-null traps with `java returned null`, before any cell is
    /// written: a `string` and a nested record.
    @Test
    void aNullNonNullComponentTrapsBeforeAnyCellIsWritten() {
        var vm = newVm();
        var placement = vm.defineVariable(
                "placement", ScriptType.of(Placement.class), new Placement("gate", new Position(1, 2, 3), null, null));
        @SuppressWarnings("NullAway")
        var withoutLabel = new Placement(null, new Position(4, 5, 6), null, null);
        @SuppressWarnings("NullAway")
        var withoutPosition = new Placement("door", null, null, null);

        assertThatThrownBy(() -> placement.set(withoutLabel))
                .isInstanceOfSatisfying(ScriptTrap.class, GlobalStructVariableTest::assertTrapsOutsideScripts);
        assertThatThrownBy(() -> placement.set(withoutPosition))
                .isInstanceOfSatisfying(ScriptTrap.class, GlobalStructVariableTest::assertTrapsOutsideScripts);
        assertThatThrownBy(() -> vm.defineVariable("other", ScriptType.of(Placement.class), withoutLabel))
                .isInstanceOfSatisfying(ScriptTrap.class, GlobalStructVariableTest::assertTrapsOutsideScripts);
        assertThat(placement.get()).isEqualTo(new Placement("gate", new Position(1, 2, 3), null, null));
    }

    /// Asserts that `trap` is a `java returned null` that no script code raised: it has no script frame, and no
    /// module is at fault.
    private static void assertTrapsOutsideScripts(ScriptTrap trap) {
        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_RETURNED_NULL);
        assertThat(trap.scriptStackTrace()).isEmpty();
        assertThat(trap.moduleName()).isEmpty();
    }

    /// The record's constructor runs in `get`: its exception reaches the host unchanged.
    @Test
    void aThrowingConstructorPropagatesUnchanged() {
        var vm = newVm();
        // The accessor returns the value less one, so the variable holds -1, which the constructor rejects.
        var shifted = vm.defineVariable("shifted", ScriptType.of(Shifted.class), new Shifted(0));

        assertThatThrownBy(shifted::get)
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(Shifted.MESSAGE);
    }

    /// An initial value whose accessor throws leaves no definition behind.
    @Test
    void aFailedDefinitionDefinesNothing() {
        var vm = newVm();

        assertThatThrownBy(() -> vm.defineVariable("fragile", ScriptType.of(Fragile.class), new Fragile(0, 1)))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(Fragile.MESSAGE);
        assertThatThrownBy(() -> vm.variable("fragile"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("'fragile' is not a global variable: it is not defined");
    }

    /// A redefinition with the same signature keeps the definition: its entry, cells, bridge unit and handles.
    @Test
    void aRedefinitionWithTheSameSignatureKeepsTheDefinition() {
        var vm = newVm();
        var first = vm.defineVariable("spawn", ScriptType.of(Traced.class), new Traced(1, 2, 3));
        var entry = entryOf(vm, "spawn");
        var cells = List.copyOf(entry.scalarCells());
        var unit = Traced.lastCallerLoader();

        var second = vm.defineVariable("spawn", ScriptType.of(Traced.class), new Traced(4, 5, 6));

        assertThat(entryOf(vm, "spawn")).isSameAs(entry);
        assertThat(entry.scalarCells()).containsExactlyElementsOf(cells);
        assertThat(Traced.lastCallerLoader()).isSameAs(unit);
        assertThat(first.get()).isEqualTo(new Traced(4, 5, 6));
        first.set(new Traced(7, 8, 9));
        assertThat(second.get()).isEqualTo(new Traced(7, 8, 9));
        assertThat(Traced.lastCallerLoader()).isSameAs(unit);
    }

    /// Another record of the same struct, or another read-only flag, is another signature: the old definition is
    /// retired when no module depends on it.
    @Test
    void aRedefinitionWithAnotherSignatureRetiresTheDefinition() {
        var vm = newVm();
        var first = vm.defineVariable("spawn", ScriptType.of(Position.class), new Position(1, 2, 3));

        var second = vm.defineVariable("spawn", ScriptType.of(OtherPosition.class), new OtherPosition(4, 5, 6));

        assertThatThrownBy(first::get)
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("the definition of global variable 'spawn' was retired by an incompatible redefinition");
        assertThatThrownBy(() -> first.set(new Position(1, 1, 1))).isExactlyInstanceOf(IllegalStateException.class);
        assertThat(first).hasToString("GlobalVariable[spawn: vec3 (record " + Position.class.getName() + "), retired]");
        assertThat(second.get()).isEqualTo(new OtherPosition(4, 5, 6));
        var third = vm.defineReadOnlyVariable("spawn", ScriptType.of(OtherPosition.class), new OtherPosition(7, 8, 9));
        assertThatThrownBy(second::get).isExactlyInstanceOf(IllegalStateException.class);
        assertThat(third.get()).isEqualTo(new OtherPosition(7, 8, 9));
        var fourth = vm.defineVariable("spawn", ScriptType.I32, 1);
        assertThatThrownBy(third::get).isExactlyInstanceOf(IllegalStateException.class);
        assertThat(fourth.getInt()).isEqualTo(1);
    }

    /// A redefinition whose initial value cannot be written, because an accessor throws, installs nothing: the old
    /// definition stays, with its value and its handles.
    @Test
    void aFailedRedefinitionKeepsTheOldDefinition() {
        var vm = newVm();
        var spawn = vm.defineVariable("spawn", ScriptType.of(Position.class), new Position(1, 2, 3));
        var entry = entryOf(vm, "spawn");

        assertThatThrownBy(() -> vm.defineVariable(
                        "spawn", ScriptType.of(ThrowingPosition.class), new ThrowingPosition(4, 5, 6)))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(ThrowingPosition.MESSAGE);

        assertThat(entryOf(vm, "spawn")).isSameAs(entry);
        assertThat(spawn.get()).isEqualTo(new Position(1, 2, 3));
        assertThat(vm.variable("spawn").type()).isEqualTo(ScriptType.of(Position.class));
    }

    /// A same-signature redefinition whose value cannot be written keeps the old value.
    @Test
    void aFailedCompatibleRedefinitionKeepsTheValue() {
        var vm = newVm();
        var fragile = vm.defineVariable("fragile", ScriptType.of(Fragile.class), new Fragile(5, 6));

        assertThatThrownBy(() -> vm.defineVariable("fragile", ScriptType.of(Fragile.class), new Fragile(0, 7)))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(Fragile.MESSAGE);
        assertThat(fragile.get()).isEqualTo(new Fragile(5, 6));
    }

    /// A retired definition's bridge unit is referenced by nothing any more, not even by the retired handle, so its
    /// class loader is collected while the VM lives.
    @Test
    void aRetiredDefinitionsBridgeUnitUnloads() throws InterruptedException {
        var vm = newVm();
        var spawn = vm.defineVariable("spawn", ScriptType.of(Traced.class), new Traced(1, 2, 3));
        var unit = new WeakReference<>(Traced.lastCallerLoader());
        assertThat(unit.get()).isNotNull();
        assertThat(spawn.get()).isEqualTo(new Traced(1, 2, 3));

        vm.defineVariable("spawn", ScriptType.of(Position.class), new Position(4, 5, 6));

        assertThat(collectUntil(() -> unit.get() == null))
                .as("the retired definition's bridge unit should be collected: nothing references it")
                .isTrue();
        assertThatThrownBy(spawn::get).isExactlyInstanceOf(IllegalStateException.class);
        assertThat(vm.variable("spawn").get()).isEqualTo(new Position(4, 5, 6));
    }

    /// A module that reads a struct global depends on it: a redefinition with another record is refused while the
    /// module is installed, and the old definition keeps its value (design 4.1); scripts read and write its cells.
    @Test
    void aRedefinitionIsRefusedWhileAModuleReadsTheGlobal() {
        var vm = newVm();
        var spawn = vm.defineVariable("world.spawn", ScriptType.of(Position.class), new Position(1, 2, 3));
        vm.load(Source.of("reader.script", "print(world.spawn.y);\nworld.spawn.x = 5.0;"));

        assertThatThrownBy(() -> vm.defineVariable(
                        "world.spawn", ScriptType.of(OtherPosition.class), new OtherPosition(4, 5, 6)))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot redefine 'world.spawn' from 'vec3 (record " + Position.class.getName()
                        + ")' to 'vec3 (record " + OtherPosition.class.getName() + ")': module 'reader' depends on it");
        assertThat(printed).containsExactly("2.0");
        assertThat(spawn.get()).isEqualTo(new Position(5, 2, 3));
        vm.defineVariable("world.spawn", ScriptType.of(Position.class), new Position(7, 8, 9));
        assertThat(spawn.get()).isEqualTo(new Position(7, 8, 9));
    }

    /// A first definition whose record's code defines the same path while the initial value is written is refused
    /// once the value is written: the definition the record's code made stays, whole (plan amendment 33).
    @Test
    void aDefinitionThatItsRecordsCodeMakesFirstIsRefused() {
        var vm = newVm();
        Reentrant.setHook(() -> vm.defineVariable("spawn", ScriptType.of(Position.class), new Position(7, 8, 9)));
        try {
            assertThatThrownBy(() -> vm.defineVariable("spawn", ScriptType.of(Reentrant.class), new Reentrant(1)))
                    .isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage(REDEFINED_WHILE_WRITTEN);
        } finally {
            Reentrant.setHook(null);
        }
        assertThat(vm.variable("spawn").type()).isEqualTo(ScriptType.of(Position.class));
        assertThat(vm.variable("spawn").get()).isEqualTo(new Position(7, 8, 9));
    }

    /// A redefinition with another signature whose record's code redefines the path is refused, and the
    /// definition the record's code made stays current, not retired.
    @Test
    void aRedefinitionThatItsRecordsCodeReplacesIsRefused() {
        var vm = newVm();
        vm.defineVariable("spawn", ScriptType.of(Position.class), new Position(1, 2, 3));
        var inner = new GlobalVariable[1];
        Reentrant.setHook(() ->
                inner[0] = vm.defineVariable("spawn", ScriptType.of(OtherPosition.class), new OtherPosition(7, 8, 9)));
        try {
            assertThatThrownBy(() -> vm.defineVariable("spawn", ScriptType.of(Reentrant.class), new Reentrant(1)))
                    .isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage(REDEFINED_WHILE_WRITTEN);
        } finally {
            Reentrant.setHook(null);
        }
        assertThat(inner[0].get()).isEqualTo(new OtherPosition(7, 8, 9));
        assertThat(vm.variable("spawn").type()).isEqualTo(ScriptType.of(OtherPosition.class));
        assertThat(entryOf(vm, "spawn").retired()).isFalse();
    }

    /// A redefinition with the same signature whose record's code replaces the definition is refused: the value
    /// went to a definition that is no longer current.
    @Test
    void aCompatibleRedefinitionThatItsRecordsCodeReplacesIsRefused() {
        var vm = newVm();
        var first = vm.defineVariable("spawn", ScriptType.of(Reentrant.class), new Reentrant(1));
        Reentrant.setHook(() -> vm.defineVariable("spawn", ScriptType.of(Position.class), new Position(7, 8, 9)));
        try {
            assertThatThrownBy(() -> vm.defineVariable("spawn", ScriptType.of(Reentrant.class), new Reentrant(2)))
                    .isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage(REDEFINED_WHILE_WRITTEN);
        } finally {
            Reentrant.setHook(null);
        }
        assertThatThrownBy(first::get).isExactlyInstanceOf(IllegalStateException.class);
        assertThat(vm.variable("spawn").get()).isEqualTo(new Position(7, 8, 9));
    }

    /// A `set` whose record's code retires the definition while the record is read throws, as any write through a
    /// retired definition does: the value went to cells that no code reads any more, and the new definition keeps
    /// its own value.
    @Test
    void aSetWhoseRecordsCodeRetiresTheDefinitionThrows() {
        var vm = newVm();
        var spawn = vm.defineVariable("spawn", ScriptType.of(Reentrant.class), new Reentrant(1));
        Reentrant.setHook(() -> vm.defineVariable("spawn", ScriptType.I32, 42));
        try {
            assertThatThrownBy(() -> spawn.set(new Reentrant(2)))
                    .isExactlyInstanceOf(IllegalStateException.class)
                    .hasMessage(
                            "the definition of global variable 'spawn' was retired by an incompatible redefinition");
        } finally {
            Reentrant.setHook(null);
        }
        assertThat(vm.variable("spawn").getInt()).isEqualTo(42);
    }

    /// Only a record's own token names a struct: its nullable form would be an `Option`, and a record the engine
    /// neither declares nor maps names nothing. No token names a sum type.
    @Test
    void onlyTheNonNullTokenOfAStructRecordDefinesAStructGlobal() {
        var vm = newVm();

        assertThatThrownBy(() ->
                        vm.defineVariable("spawn", ScriptType.of(Position.class).nullable(), null))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("its nullable form would be an Option");
        assertThatThrownBy(() -> vm.defineVariable("spawn", ScriptType.of(Unmapped.class), new Unmapped(1)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the type '" + Unmapped.class.getName() + "' cannot be used: its class is not declared on "
                        + "this engine");
    }

    private Vm newVm() {
        var engine = Engine.builder()
                .declareClass(Owner.class)
                .mapRecord(Position.class, "vec3")
                .mapRecord(OtherPosition.class, "vec3")
                .mapRecord(Traced.class, "vec3")
                .mapRecord(ThrowingPosition.class, "vec3")
                .declareStruct(Placement.class)
                .declareStruct(Flags.class)
                .declareStruct(Fragile.class)
                .declareStruct(Shifted.class)
                .declareStruct(Reentrant.class)
                .build();
        return engine.newVm(printed::add);
    }

    private static GlobalEntry entryOf(Vm vm, String path) {
        return vm.runtime().globals().variable(path);
    }

    /// Runs the collector until `condition` holds, for at most [#MAXIMUM_WAIT]; returns whether it holds.
    private static boolean collectUntil(BooleanSupplier condition) throws InterruptedException {
        var deadline = System.nanoTime() + MAXIMUM_WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                return false;
            }
            System.gc();
            Thread.sleep(COLLECTION_PAUSE);
        }
        return true;
    }

    /// A record mapped to `vec3`, the primary one.
    @NullMarked
    public record Position(float x, float y, float z) {}

    /// Another record mapped to `vec3`.
    @NullMarked
    public record OtherPosition(float x, float y, float z) {}

    /// A record mapped to `vec3` whose accessor `x` notes the class loader of the class that calls it: a bridge
    /// unit's `set$host`.
    @NullMarked
    public record Traced(float x, float y, float z) {

        private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

        private static @Nullable WeakReference<ClassLoader> lastCaller;

        /// Returns `x`, noting the loader of the caller.
        @Override
        public float x() {
            lastCaller = new WeakReference<>(WALKER.getCallerClass().getClassLoader());
            return x;
        }

        /// Returns the class loader of the last class that called `x`.
        static ClassLoader lastCallerLoader() {
            var reference = lastCaller;
            var loader = reference == null ? null : reference.get();
            if (loader == null) {
                throw new IllegalStateException("no live caller of Traced.x");
            }
            return loader;
        }
    }

    /// A record mapped to `vec3` whose accessor `y` throws.
    @NullMarked
    public record ThrowingPosition(float x, float y, float z) {

        static final String MESSAGE = "no y";

        /// Throws.
        @Override
        public float y() {
            throw new IllegalStateException(MESSAGE);
        }
    }

    /// A record of a struct whose accessor `other` throws when `value` is zero: `value` is read before it.
    @NullMarked
    public record Fragile(int value, int other) {

        static final String MESSAGE = "fragile";

        /// Returns `other`, or throws when `value` is zero.
        @Override
        public int other() {
            if (value == 0) {
                throw new IllegalStateException(MESSAGE);
            }
            return other;
        }
    }

    /// A record of a struct whose constructor rejects a negative value, and whose accessor returns the value less
    /// one, so that a variable can hold a value its constructor rejects.
    @NullMarked
    public record Shifted(int value) {

        static final String MESSAGE = "negative";

        /// Rejects a negative value.
        public Shifted {
            if (value < 0) {
                throw new IllegalArgumentException(MESSAGE);
            }
        }

        /// Returns the value less one.
        @Override
        public int value() {
            return value - 1;
        }
    }

    /// A record of a struct with a `bool`, a `string` and a `string?`.
    @NullMarked
    public record Flags(
            boolean enabled, String name, @Nullable String note) {}

    /// A record that nests a vector, a nullable declared class and a nullable vector.
    @NullMarked
    public record Placement(
            String label,
            Position at,
            @Nullable Owner owner,
            @Nullable Position target) {}

    /// A record of a struct whose accessor runs [#hook], if set, before it returns: host code that a definition
    /// runs while it writes the initial value.
    @NullMarked
    public record Reentrant(int value) {

        private static @Nullable Runnable hook;

        /// Sets the hook the next call of the accessor runs once, or clears it.
        static void setHook(@Nullable Runnable next) {
            hook = next;
        }

        /// Runs the hook, then returns the value.
        @Override
        public int value() {
            var current = hook;
            if (current != null) {
                hook = null;
                current.run();
            }
            return value;
        }
    }

    /// A record the engine neither declares nor maps.
    @NullMarked
    public record Unmapped(int value) {}

    /// A declared class that a struct's component may name.
    public static final class Owner {

        /// Creates an owner.
        public Owner() {}
    }
}
