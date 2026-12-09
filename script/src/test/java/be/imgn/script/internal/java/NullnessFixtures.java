package be.imgn.script.internal.java;

import be.imgn.script.testsuite.ScriptField;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;

/// The classes the nullness tests declare (milestone 3 design 5.1). Their package is `@NullMarked` (its
/// `package-info` in the main sources), so each scope below is set against that.
public final class NullnessFixtures {

    private NullnessFixtures() {}

    /// Null-marked by its package; annotated members.
    public static final class PackageMarked {

        @ScriptField
        public String text = "text";

        @ScriptField
        public @Nullable String note;

        public String text() {
            return text;
        }

        public @Nullable String note() {
            return note;
        }

        public void take(String value) {}

        public void takeNote(@Nullable String value) {}
    }

    /// Not null-marked: every unannotated type is nullable.
    @NullUnmarked
    public static final class Unmarked {

        public String text() {
            return "text";
        }

        public @NonNull String nonNullText() {
            return "text";
        }

        /// Null-marked by the method itself.
        @NullMarked
        public String markedText() {
            return "text";
        }

        public void take(String value) {}

        @NullMarked
        public void takeMarked(String value) {}
    }

    /// Not null-marked, enclosing null-marked classes.
    @NullUnmarked
    public static final class UnmarkedOuter {

        private UnmarkedOuter() {}

        /// Null-marked by the class itself.
        @NullMarked
        public static final class MarkedClass {

            public String text() {
                return "text";
            }

            /// Not null-marked by the method, the nearest scope.
            @NullUnmarked
            public String unmarkedText() {
                return "text";
            }

            /// Null-marked by its enclosing class.
            public static final class Inner {

                public String text() {
                    return "text";
                }
            }
        }
    }

    /// Type variables in null-marked code: nullable results and fields, non-null parameters.
    public static final class Holder<T> {

        @ScriptField
        public @Nullable T value;

        @ScriptField
        public T plain;

        public Holder(T plain) {
            this.plain = plain;
        }

        public T get() {
            return plain;
        }

        public @NonNull T getNonNull() {
            return plain;
        }

        public void set(T newValue) {
            this.plain = newValue;
        }

        public <U> void log(U message) {}
    }

    /// Enum constants are non-null even where nothing is null-marked.
    @NullUnmarked
    public enum Mood {
        HAPPY,
        GRUMPY;

        @ScriptField
        public static Mood current = HAPPY;
    }

    /// A base class, with a subclass, for nullness overrides through either.
    public static class Parent {

        public String name() {
            return "parent";
        }
    }

    /// A subclass of [Parent].
    public static final class Child extends Parent {}
}
