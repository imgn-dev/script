package be.imgn.script.internal.semantics;

import be.imgn.script.internal.java.DeclarationOptions;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.vm.EngineDefinitions;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.GlobalState;
import be.imgn.script.testsuite.ScriptField;
import java.lang.reflect.Method;
import java.util.List;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

/// Java classes with members, for the tests of the code that uses them (milestone 3 design 7.1 to 7.5): a declared
/// interface with a static method, a declared class implementing it with constructors, methods and fields of each
/// kind, a declared subclass inheriting them, and an inaccessible subclass that scripts see as its declared
/// superclass. The tests compile against them without loading the generated classes.
@NullMarked
public final class MemberFixtures {

    public static final DeclaredClass SHAPE = new DeclaredClass(Shape.class, "Shape");
    public static final DeclaredClass BOX = new DeclaredClass(Box.class, "Box");
    public static final DeclaredClass CRATE = new DeclaredClass(Crate.class, "Crate");
    public static final DeclaredClass LOOKUP = new DeclaredClass(Lookup.class, "Lookup");
    public static final DeclaredClass BOX_EXCEPTION = new DeclaredClass(BoxException.class, "BoxException");

    private MemberFixtures() {}

    /// Returns the definitions of an engine that declares the interface `Shape` and the classes `Box` and `Crate`.
    public static GlobalScope scope() {
        return TypeFixtures.scopeDeclaring(SHAPE, BOX, CRATE);
    }

    /// Returns the definitions of an engine that declares `Box`, `BoxException` and `Lookup`, whose members map
    /// exceptions to results (milestone 3 design 6.2): the constructors map [IllegalArgumentException], `parse`
    /// [NumberFormatException], `find` and `check` [BoxException], and `pick(String)` alone
    /// [IllegalStateException].
    public static GlobalScope mappingScope() {
        var lookup = new DeclarationOptions.Builder(Lookup.class);
        lookup.mapException("new", IllegalArgumentException.class);
        lookup.mapException("parse", NumberFormatException.class);
        lookup.mapException("find", BoxException.class);
        lookup.mapException("check", BoxException.class);
        lookup.mapException(pickOfString(), IllegalStateException.class);
        var declarations = List.of(
                new DeclarationOptions.Builder(Box.class).build(),
                new DeclarationOptions.Builder(BoxException.class).build(),
                lookup.build());
        var definitions = new EngineDefinitions.Builder();
        List.of(BOX, BOX_EXCEPTION, LOOKUP).forEach(definitions::declareClass);
        return new GlobalState(definitions.build(JavaClasses.of(declarations))).scope();
    }

    private static Method pickOfString() {
        try {
            return Lookup.class.getMethod("pick", String.class);
        } catch (NoSuchMethodException exception) {
            throw new IllegalStateException(exception);
        }
    }

    /// A declared interface, with an abstract and a static method.
    public interface Shape {

        /// Returns the shape's area.
        int area();

        /// Returns a box of side `side`.
        static Shape square(int side) {
            return new Box(side * side);
        }
    }

    /// A declared class with members of every kind.
    public static class Box implements Shape {

        /// A static constant.
        public static final int MAX = 9;

        /// A static field that scripts may assign.
        @ScriptField
        public static int count;

        /// An instance field.
        @ScriptField
        public int size;

        /// Creates a box of `size`.
        public Box(int size) {
            this.size = size;
        }

        /// Returns a box of `size`.
        public static Box of(int size) {
            return new Box(size);
        }

        @Override
        public int area() {
            return size;
        }

        /// Returns a box larger by `by`.
        public Box grow(int by) {
            return new Box(size + by);
        }

        /// Does nothing.
        public void touch() {}

        /// Returns a label, never `null`.
        public String label() {
            return "box";
        }

        /// Returns a label, or `null`.
        public @Nullable String maybeLabel() {
            return null;
        }

        /// Returns a box of a class scripts cannot access, by its own type: they see it as a `Box`.
        public Hidden secret() {
            return new Hidden();
        }

        /// Returns the size as a `long`.
        public long big() {
            return size;
        }
    }

    /// A declared subclass of [Box], which inherits its members.
    public static final class Crate extends Box {

        /// A field of a declared class type, whose own fields a chain reaches.
        @ScriptField
        public Box contents = new Box(0);

        /// Creates a crate of `size`.
        public Crate(int size) {
            super(size);
        }
    }

    /// A subclass of [Box] that scripts cannot access.
    static final class Hidden extends Box {

        Hidden() {
            super(0);
        }
    }

    /// A declared exception class, the error of the mapped calls of [Lookup] that map it.
    public static final class BoxException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /// Creates an exception with `message`.
        public BoxException(String message) {
            super(message);
        }

        /// Returns a code.
        public int code() {
            return 1;
        }
    }

    /// A declared class whose methods and constructor throw, for the mappings of [#mappingScope()].
    public static final class Lookup {

        /// Creates a lookup.
        ///
        /// @throws IllegalArgumentException if `size` is negative
        public Lookup(int size) {
            if (size < 0) {
                throw new IllegalArgumentException("negative");
            }
        }

        /// Returns the number `text` holds.
        public int parse(String text) {
            return Integer.parseInt(text);
        }

        /// Returns a box of `size`.
        ///
        /// @throws BoxException if `size` is negative
        public Box find(int size) {
            if (size < 0) {
                throw new BoxException("negative");
            }
            return new Box(size);
        }

        /// Does nothing.
        ///
        /// @throws BoxException if `size` is negative
        public void check(int size) {
            if (size < 0) {
                throw new BoxException("negative");
            }
        }

        /// Returns `index` as a label.
        public String pick(int index) {
            return String.valueOf(index);
        }

        /// Returns `name`.
        ///
        /// @throws IllegalStateException if `name` is empty
        public String pick(String name) {
            if (name.isEmpty()) {
                throw new IllegalStateException("empty");
            }
            return name;
        }
    }
}
