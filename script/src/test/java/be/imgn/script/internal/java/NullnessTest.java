package be.imgn.script.internal.java;

import static be.imgn.script.internal.java.JavaClassModelTest.classes;
import static be.imgn.script.internal.java.JavaClassModelTest.declare;
import static be.imgn.script.internal.java.JavaClassModelTest.model;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.java.NullnessFixtures.Child;
import be.imgn.script.internal.java.NullnessFixtures.Holder;
import be.imgn.script.internal.java.NullnessFixtures.Mood;
import be.imgn.script.internal.java.NullnessFixtures.PackageMarked;
import be.imgn.script.internal.java.NullnessFixtures.Parent;
import be.imgn.script.internal.java.NullnessFixtures.Unmarked;
import be.imgn.script.internal.java.NullnessFixtures.UnmarkedOuter.MarkedClass;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The nullness of the types in visible members' signatures (milestone 3 design 5.1): declaration overrides,
/// JSpecify type-use annotations, null-marked scopes at each level, type variables and enum constants, and
/// JSpecify loaded by another class loader or not at all.
class NullnessTest {

    /// Without JSpecify at run time, every type would silently count as unannotated, and the other tests would
    /// test something else (plan amendment 30).
    @Test
    void jSpecifyAnnotationsAreVisibleThroughReflectionInTheTestRun() throws NoSuchMethodException {
        var annotations =
                PackageMarked.class.getMethod("note").getAnnotatedReturnType().getAnnotations();

        assertThat(annotations).extracting(Annotation::annotationType).containsExactly(Nullable.class);
    }

    @Test
    void typeUseAnnotationsStateNullness() {
        var model = model(PackageMarked.class, _ -> {});

        assertThat(resultIsNullable(model, "text")).isFalse();
        assertThat(resultIsNullable(model, "note")).isTrue();
        assertThat(fieldIsNullable(model, "text")).isFalse();
        assertThat(fieldIsNullable(model, "note")).isTrue();
        assertThat(firstParameterIsNullable(model, "take")).isFalse();
        assertThat(firstParameterIsNullable(model, "takeNote")).isTrue();
    }

    @Test
    void outsideNullMarkedCodeUnannotatedTypesAreNullable() {
        var model = model(Unmarked.class, _ -> {});

        assertThat(resultIsNullable(model, "text")).isTrue();
        assertThat(resultIsNullable(model, "nonNullText")).isFalse();
        assertThat(firstParameterIsNullable(model, "take")).isTrue();
    }

    @Test
    void theNearestScopeThatSaysWins() {
        var unmarked = model(Unmarked.class, _ -> {});
        var markedClass = model(MarkedClass.class, _ -> {});
        var inner = model(MarkedClass.Inner.class, _ -> {});
        var packageMarked = model(PackageMarked.class, _ -> {});

        // The method itself.
        assertThat(resultIsNullable(unmarked, "markedText")).isFalse();
        assertThat(firstParameterIsNullable(unmarked, "takeMarked")).isFalse();
        // The class, against its enclosing class.
        assertThat(resultIsNullable(markedClass, "text")).isFalse();
        // The method, against its class.
        assertThat(resultIsNullable(markedClass, "unmarkedText")).isTrue();
        // An enclosing class.
        assertThat(resultIsNullable(inner, "text")).isFalse();
        // The package.
        assertThat(resultIsNullable(packageMarked, "text")).isFalse();
    }

    @Test
    void theModuleIsTheOutermostScope(@TempDir Path directory) throws IOException, ClassNotFoundException {
        var api = GeneratedHostModule.define(directory);

        var model = classes(declare(api)).model(api).orElseThrow();

        assertThat(api.getPackage().getDeclaredAnnotations()).isEmpty();
        assertThat(resultIsNullable(model, "name")).isFalse();
    }

    @Test
    void theDeclarationOverridesResultsAndFields() {
        var nullable = model(PackageMarked.class, marked -> marked.nullable("text"));
        var nonNull = model(Unmarked.class, unmarked -> unmarked.nonNull("text"));
        var nullMarked = model(Unmarked.class, DeclarationOptions.Builder::nullMarked);

        assertThat(resultIsNullable(nullable, "text")).isTrue();
        assertThat(fieldIsNullable(nullable, "text")).isTrue();
        assertThat(resultIsNullable(nonNull, "text")).isFalse();
        assertThat(resultIsNullable(nullMarked, "text")).isFalse();
        assertThat(firstParameterIsNullable(nullMarked, "take")).isFalse();
    }

    @Test
    void anOverrideAppliesThroughTheClassThatStatesItThenThroughTheDeclaringClass() {
        var parentOnly = classes(declare(Parent.class, parent -> parent.nullable("name")), declare(Child.class));
        var both = classes(
                declare(Parent.class, parent -> parent.nullable("name")),
                declare(Child.class, child -> child.nonNull("name")));

        assertThat(resultIsNullable(parentOnly.model(Child.class).orElseThrow(), "name"))
                .isTrue();
        assertThat(resultIsNullable(both.model(Child.class).orElseThrow(), "name"))
                .isFalse();
        assertThat(resultIsNullable(both.model(Parent.class).orElseThrow(), "name"))
                .isTrue();
    }

    @Test
    void typeVariablesAreNullableResultsAndNonNullParametersInNullMarkedCode() {
        var model = model(Holder.class, DeclarationOptions.Builder::allowErasedParameters);

        assertThat(resultIsNullable(model, "get")).isTrue();
        assertThat(resultIsNullable(model, "getNonNull")).isFalse();
        assertThat(fieldIsNullable(model, "plain")).isTrue();
        assertThat(fieldIsNullable(model, "value")).isTrue();
        assertThat(firstParameterIsNullable(model, "set")).isFalse();
        assertThat(firstParameterIsNullable(model, "log")).isFalse();
        assertThat(model.constructors().getFirst().parameters().getFirst().nullable())
                .isFalse();
    }

    @Test
    void enumConstantsAreNonNull() {
        var model = model(Mood.class, mood -> mood.nullable("HAPPY"));

        assertThat(fieldIsNullable(model, "HAPPY")).isFalse();
        assertThat(fieldIsNullable(model, "GRUMPY")).isFalse();
        assertThat(fieldIsNullable(model, "current")).isTrue();
    }

    @Test
    void jSpecifyLoadedByAnotherClassLoaderIsRecognised() throws ReflectiveOperationException {
        var loader = new ChildFirstClassLoader(
                "foreign-jspecify",
                List.of(ForeignNullnessFixture.class.getName(), "org.jspecify.annotations."),
                List.of());
        var fixture = loader.loadClass(ForeignNullnessFixture.class.getName());
        var annotationTypes = Arrays.stream(
                        fixture.getMethod("maybe").getAnnotatedReturnType().getAnnotations())
                .<Class<?>>map(Annotation::annotationType)
                .toList();

        var model = classes(declare(fixture)).model(fixture).orElseThrow();

        assertThat(annotationTypes).singleElement().satisfies(annotationType -> {
            assertThat(annotationType.getName()).isEqualTo(Nullable.class.getName());
            assertThat(annotationType).isNotSameAs(Nullable.class);
            assertThat(annotationType.getClassLoader()).isSameAs(loader);
        });
        assertThat(resultIsNullable(model, "surely")).isFalse();
        assertThat(resultIsNullable(model, "maybe")).isTrue();
    }

    @Test
    void withoutJSpecifyEveryTypeIsUnannotated() throws ReflectiveOperationException {
        var loader = new ChildFirstClassLoader(
                "without-jspecify", List.of(ForeignNullnessFixture.class.getName()), List.of("org.jspecify."));
        var fixture = loader.loadClass(ForeignNullnessFixture.class.getName());

        var model = classes(declare(fixture)).model(fixture).orElseThrow();
        var nullMarked = classes(declare(fixture, DeclarationOptions.Builder::nullMarked))
                .model(fixture)
                .orElseThrow();

        assertThat(fixture.getDeclaredAnnotations()).isEmpty();
        assertThat(resultIsNullable(model, "surely")).isTrue();
        assertThat(resultIsNullable(model, "maybe")).isTrue();
        assertThat(resultIsNullable(nullMarked, "maybe")).isFalse();
    }

    private static boolean resultIsNullable(ClassModel model, String methodName) {
        return model.methods(methodName).getFirst().result().nullable();
    }

    private static boolean fieldIsNullable(ClassModel model, String fieldName) {
        return model.field(fieldName).orElseThrow().type().nullable();
    }

    private static boolean firstParameterIsNullable(ClassModel model, String methodName) {
        return model.methods(methodName).getFirst().parameters().getFirst().nullable();
    }
}
