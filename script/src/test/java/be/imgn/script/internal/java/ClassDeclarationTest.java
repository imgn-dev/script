package be.imgn.script.internal.java;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ClassDeclaration;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Vm;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.java.CollisionFixtures.Collider;
import be.imgn.script.internal.java.CollisionFixtures.Handle;
import be.imgn.script.internal.java.CollisionFixtures.Holder;
import be.imgn.script.internal.java.DeclarationFixtures.Boss;
import be.imgn.script.internal.java.DeclarationFixtures.Direction;
import be.imgn.script.internal.java.DeclarationFixtures.Inner;
import be.imgn.script.internal.java.DeclarationFixtures.Monster;
import be.imgn.script.internal.java.DeclarationFixtures.Named;
import be.imgn.script.internal.java.DeclarationFixtures.Point;
import be.imgn.script.internal.java.DeclarationFixtures.Shape;
import be.imgn.script.internal.java.InitialisationFixtures.Failing;
import be.imgn.script.internal.java.InitialisationFixtures.First;
import be.imgn.script.internal.java.InitialisationFixtures.Second;
import be.imgn.script.internal.runtime.support.StringCell;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.runtime.support.WarmUpTarget;
import java.io.IOException;
import java.lang.constant.ClassDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.lang.runtime.ObjectMethods;
import java.net.URLClassLoader;
import java.security.SecureClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/// The checks of `Engine.Builder.declareClass` and of `ClassDeclaration` (milestone 3 design 1.1, 1.2, 6.2).
class ClassDeclarationTest {

    /// The end of the message that refuses a type when the engine builder has no lookup (design 5.15).
    private static final String NO_LOOKUP =
            ", and the engine builder has no lookup that could open it to scripts (Engine.Builder.lookup)";

    private static final String FIXTURES = DeclarationFixtures.class.getName();

    @Test
    void acceptsPublicClassesOfEveryKind() {
        var builder = Engine.builder();
        for (var type : List.of(Monster.class, Boss.class, Named.class, Direction.class, Point.class, Shape.class)) {
            assertThat(builder.declareClass(type)).isSameAs(builder);
        }
        assertThat(builder.declareClass(Inner.class, inner -> {})).isSameAs(builder);
        builder.build();
    }

    @Test
    void rejectsWhatIsAlreadyAScriptTypeOrCannotHaveMembers() {
        assertRejected(int.class, "cannot declare int: it is a primitive type");
        assertRejected(void.class, "cannot declare void: it is a primitive type");
        assertRejected(Monster[].class, "cannot declare [L" + FIXTURES + "$Monster;: it is an array type");
        assertRejected(String.class, "cannot declare java.lang.String: it is the script type 'string'");
        for (var boxed : List.of(Integer.class, Float.class, Boolean.class, Long.class, Character.class, Void.class)) {
            assertRejected(boxed, "cannot declare " + boxed.getName() + ": it is a boxed primitive class");
        }
        assertRejected(
                Object.class, "cannot declare java.lang.Object: its members would be members of every declared class");
    }

    @Test
    void rejectsForbiddenTypes() throws ReflectiveOperationException {
        for (var forbidden : List.of(
                Class.class,
                ClassLoader.class,
                URLClassLoader.class,
                SecureClassLoader.class,
                DeclarationFixtures.ModLoader.class,
                Module.class,
                ModuleLayer.class,
                ModuleLayer.Controller.class,
                Package.class,
                StackWalker.class,
                StackWalker.StackFrame.class,
                Method.class,
                Field.class,
                Proxy.class,
                MethodHandle.class,
                MethodHandles.Lookup.class,
                VarHandle.class,
                ClassDesc.class,
                ObjectMethods.class)) {
            assertRejected(
                    forbidden,
                    "cannot declare " + forbidden.getName()
                            + ": it leads to reflection, class loading or method handles");
        }
    }

    @Test
    void rejectsClassesScriptsCannotName() {
        Runnable lambda = () -> {};
        var anonymous = new Object() {}.getClass();
        final class Local {}

        assertRejected(
                DeclarationFixtures.Marker.class,
                "cannot declare " + FIXTURES + "$Marker: it is an annotation " + "interface");
        for (var unnamed : List.of(lambda.getClass(), anonymous, Local.class)) {
            assertThatThrownBy(() -> Engine.builder().declareClass(unnamed))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageEndingWith(": it has no name that code outside it can use");
        }
        assertRejected(
                DeclarationFixtures.PackagePrivate.class,
                "cannot declare " + FIXTURES + "$PackagePrivate: it is not public" + NO_LOOKUP);
        assertRejected(
                DeclarationFixtures.Enclosing.Nested.class,
                "cannot declare " + FIXTURES + "$Enclosing$Nested: its enclosing class " + FIXTURES
                        + "$Enclosing is not public" + NO_LOOKUP);
    }

    @Test
    void rejectsClassesOfPackagesNotExportedToScripts() throws ClassNotFoundException {
        assertRejected(
                ApiAccess.class,
                "cannot declare be.imgn.script.internal.ApiAccess: its module be.imgn.script does not export its "
                        + "package be.imgn.script.internal to the unnamed modules of script class loaders" + NO_LOOKUP);
        var jdkInternal = Class.forName("jdk.internal.misc.VM");
        assertRejected(
                jdkInternal,
                "cannot declare jdk.internal.misc.VM: its module java.base does not export its package "
                        + "jdk.internal.misc to the unnamed modules of script class loaders" + NO_LOOKUP);
    }

    @Test
    void onlyTheInternalEntryAcceptsTheRuntimeLibrary() {
        assertRejected(
                TextForms.class,
                "cannot declare " + TextForms.class.getName() + ": its module be.imgn.script does not export its "
                        + "package be.imgn.script.internal.runtime.support to the unnamed modules of script class "
                        + "loaders" + NO_LOOKUP);

        var builder = Engine.builder();
        ApiAccess.factory().declareRuntimeSupportClass(builder, TextForms.class, _ -> {});
        assertThatThrownBy(() ->
                        ApiAccess.factory().declareRuntimeSupportClass(Engine.builder(), ApiAccess.class, _ -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not export its package be.imgn.script.internal ");
        assertThatThrownBy(() -> builder.declareClass(TextForms.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not export");
    }

    /// The exported API package passes the export check, as every package does on the class path: the classes of
    /// the library itself are rejected by package, whatever the module situation (plan amendment 62).
    @Test
    void rejectsTheClassesOfTheScriptLibrary() {
        for (var type : List.of(Engine.class, Vm.class, ScriptTrap.class, ClassDeclaration.class)) {
            assertRejected(type, "cannot declare " + type.getName() + ": it is a class of the script library");
        }
        assertThatThrownBy(() -> ApiAccess.factory().declareRuntimeSupportClass(Engine.builder(), Vm.class, _ -> {}))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare " + Vm.class.getName() + ": it is a class of the script library");
        // The test classes in the library's packages come from another code source, and so do copies of library
        // classes that another class loader defines.
        assertThatCode(() -> Engine.builder().declareClass(Monster.class)).doesNotThrowAnyException();
    }

    @Test
    void theLibraryPackagesAreTheApiPackageAndTheInternalOnes() {
        for (var packageName : List.of(
                "be.imgn.script",
                "be.imgn.script.internal",
                "be.imgn.script.internal.java",
                "be.imgn.script.internal.runtime.support")) {
            assertThat(DeclarableClasses.isLibraryPackage(packageName))
                    .as(packageName)
                    .isTrue();
        }
        for (var packageName : List.of(
                "be.imgn.script.examples.guards",
                "be.imgn.script.testsuite.fixtures",
                "be.imgn.script.benchmarks",
                "be.imgn.script.internals",
                "be.imgn.scripting",
                "be.imgn")) {
            assertThat(DeclarableClasses.isLibraryPackage(packageName))
                    .as(packageName)
                    .isFalse();
        }
    }

    /// The class the runtime warm-up declares lives in the runtime library's package: only the warm-up's engine,
    /// through the internal entry, can declare it (milestone 3 design 10).
    @Test
    void onlyTheInternalEntryDeclaresTheWarmUpTarget() {
        for (var type : List.of(WarmUpTarget.class, WarmUpTarget.Refusal.class)) {
            assertRejected(
                    type,
                    "cannot declare " + type.getName() + ": its module be.imgn.script does not export its package "
                            + "be.imgn.script.internal.runtime.support to the unnamed modules of script class loaders"
                            + NO_LOOKUP);
        }

        var builder = Engine.builder();
        ApiAccess.factory().declareRuntimeSupportClass(builder, WarmUpTarget.Refusal.class, _ -> {});
        ApiAccess.factory()
                .declareRuntimeSupportClass(
                        builder,
                        WarmUpTarget.class,
                        target -> target.mapException("refuse", WarmUpTarget.Refusal.class));
        assertThatCode(builder::build).doesNotThrowAnyException();
    }

    @Test
    void theScriptNameIsTheSimpleNameUnlessTheDeclarationNamesOne() {
        var options = new DeclarationOptions.Builder(Monster.class).build();
        var renamed = new DeclarationOptions.Builder(Monster.class);
        renamed.name("Beast");

        assertThat(options.declaredClass()).isEqualTo(new DeclaredClass(Monster.class, "Monster"));
        assertThat(renamed.build().declaredClass()).isEqualTo(new DeclaredClass(Monster.class, "Beast"));
    }

    @Test
    void rejectsInvalidScriptNames() {
        for (var name : List.of("my.Monster", "1st", "_", "Mon ster", "")) {
            assertInvalidName(name, "'" + name + "' is not an identifier");
        }
        assertInvalidName("let", "'let' is a keyword");
        assertInvalidName("print", "'print' is a built-in name");
        assertThatThrownBy(() -> Engine.builder().declareClass(DeclarationFixtures.List.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("'List' is not a valid script name for " + FIXTURES + "$List: 'List' is a built-in name");
        assertThatCode(() -> Engine.builder().declareClass(DeclarationFixtures.List.class, list -> list.name("Items")))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAClassDeclaredTwiceAndTwoClassesOfOneName() {
        var builder = Engine.builder().declareClass(Monster.class);

        assertThatThrownBy(() -> builder.declareClass(Monster.class, monster -> monster.name("Beast")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare " + FIXTURES + "$Monster: it is declared already");
        assertThatThrownBy(() -> builder.declareClass(Boss.class, boss -> boss.name("Monster")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare " + FIXTURES + "$Boss as 'Monster': " + FIXTURES
                        + "$Monster is declared under that name");
    }

    @Test
    void aScriptNameConflictsWithTheBuildersConstantsAndFunctions() {
        var builder = Engine.builder().defineConstant("Monster", ScriptType.I32, 1);
        assertThatThrownBy(() -> builder.declareClass(Monster.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("'Monster' is already defined by this engine builder");

        var namespace = Engine.builder().defineConstant("Monster.count", ScriptType.I32, 1);
        assertThatThrownBy(() -> namespace.declareClass(Monster.class))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot define 'Monster': it is a namespace of other definitions");

        var declared = Engine.builder().declareClass(Monster.class);
        assertThatThrownBy(() -> declared.defineConstant("Monster", ScriptType.I32, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("'Monster' is already defined by this engine builder");
        assertThatThrownBy(() -> declared.defineConstant("Monster.count", ScriptType.I32, 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot define 'Monster.count': 'Monster' is a definition, so it cannot be a namespace");
    }

    @Test
    void aFailedDeclarationChangesNothing() {
        var builder = Engine.builder();

        assertThatThrownBy(() -> builder.declareClass(Monster.class, monster -> monster.hide("health", "helth")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> builder.declareClass(Monster.class, monster -> monster.name("let")))
                .isInstanceOf(IllegalArgumentException.class);
        builder.defineConstant("Beast", ScriptType.I32, 1);
        assertThatThrownBy(() -> builder.declareClass(Monster.class, monster -> monster.name("Beast")))
                .isInstanceOf(IllegalStateException.class);

        assertThatCode(() -> builder.declareClass(Monster.class)).doesNotThrowAnyException();
    }

    @Test
    void aDeclarationCannotBeUsedAfterItsConfigurationCall() {
        var declarations = new ArrayList<ClassDeclaration>();
        Engine.builder().declareClass(Monster.class, declarations::add);
        Consumer<ClassDeclaration> failing = declaration -> {
            declarations.add(declaration);
            throw new IllegalStateException("the host's configuration failed");
        };
        assertThatThrownBy(() -> Engine.builder().declareClass(Boss.class, failing))
                .hasMessage("the host's configuration failed");

        for (var declaration : declarations) {
            assertThatThrownBy(() -> declaration.name("Late"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("a class declaration can only be used during its configuration call");
            assertThatThrownBy(declaration::nullMarked).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(declaration::allowErasedParameters).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> declaration.hide("health")).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    @SuppressWarnings("NullAway")
    void theArgumentsMustNotBeNull() {
        assertThatThrownBy(() -> Engine.builder().declareClass(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("type");
        assertThatThrownBy(() -> Engine.builder().declareClass(Monster.class, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("configuration");
        assertConfigurationFails(monster -> monster.name(null), NullPointerException.class, "scriptName");
        assertConfigurationFails(monster -> monster.expose((String[]) null), NullPointerException.class, "memberNames");
        assertConfigurationFails(monster -> monster.hide("health", null), NullPointerException.class, "memberNames[1]");
        assertConfigurationFails(
                monster -> monster.mapException((String) null, NumberFormatException.class),
                NullPointerException.class,
                "methodName");
        assertConfigurationFails(
                monster -> monster.mapException("parse", null), NullPointerException.class, "exceptionType");
    }

    @Test
    void namesMustNameAPublicMember() {
        assertThatCode(() -> Engine.builder()
                        .declareClass(
                                Boss.class,
                                boss -> boss.expose("health", "hit", "new", "roar", "MAXIMUM_HEALTH")
                                        .hide("toString", "parse")))
                .doesNotThrowAnyException();

        assertConfigurationFails(
                monster -> monster.expose("helth"),
                "%s$Monster has no public member named 'helth'".formatted(FIXTURES));
        assertConfigurationFails(
                monster -> monster.hide("packagePrivateMethod"),
                "%s$Monster has no public member named 'packagePrivateMethod'".formatted(FIXTURES));
        assertThatThrownBy(() -> Engine.builder().declareClass(Named.class, named -> named.expose("new")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(FIXTURES + "$Named has no public member named 'new'");
        assertConfigurationFails(
                monster -> monster.expose(new String[0]), "'expose' of %s$Monster names no member".formatted(FIXTURES));
    }

    @Test
    void membersMustBePublicMembersOfTheClass() throws NoSuchMethodException, NoSuchFieldException {
        var inherited = Monster.class.getMethod("health");
        var field = Monster.class.getField("MAXIMUM_HEALTH");
        var constructor = Boss.class.getConstructor();
        var objectMethod = Object.class.getMethod("toString");
        assertThatCode(() -> Engine.builder()
                        .declareClass(
                                Boss.class, boss -> boss.hide(inherited, field).expose(constructor, objectMethod)))
                .doesNotThrowAnyException();

        var subclassMethod = Boss.class.getMethod("roar");
        assertConfigurationFails(
                monster -> monster.hide(subclassMethod),
                subclassMethod + " is not a member of " + FIXTURES + "$Monster");
        var superclassConstructor = Monster.class.getConstructor();
        assertThatThrownBy(() -> Engine.builder().declareClass(Boss.class, boss -> boss.expose(superclassConstructor)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(superclassConstructor + " is not a member of " + FIXTURES + "$Boss");
        var packagePrivate = Monster.class.getDeclaredMethod("packagePrivateMethod");
        assertConfigurationFails(monster -> monster.expose(packagePrivate), packagePrivate + " is not public");
        assertConfigurationFails(
                monster -> monster.hide(new Member[0]), "'hide' of %s$Monster names no member".formatted(FIXTURES));
    }

    @Test
    void nullnessOverridesNameMethodsOrFields() {
        assertThatCode(() -> Engine.builder()
                        .declareClass(
                                Monster.class,
                                monster -> monster.nullable("parse")
                                        .nonNull("health", "id")
                                        .nullMarked()))
                .doesNotThrowAnyException();

        assertConfigurationFails(
                monster -> monster.nullable("new"),
                "%s$Monster has no public method or field named 'new'".formatted(FIXTURES));
        assertConfigurationFails(
                monster -> monster.nullable("parse").nonNull("parse"),
                "'parse' of %s$Monster cannot be both nullable and non-null".formatted(FIXTURES));
        assertConfigurationFails(
                monster -> monster.nonNull("health").nullable("health"),
                "'health' of %s$Monster cannot be both nullable and non-null".formatted(FIXTURES));
    }

    @Test
    void exceptionsMapToResultsOfMethodsAndConstructors() throws NoSuchMethodException {
        var parse = Monster.class.getMethod("parse", String.class);
        var constructor = Monster.class.getConstructor(int.class);
        assertThatCode(() -> Engine.builder()
                        .declareClass(
                                Monster.class,
                                monster -> monster.mapException("parse", NumberFormatException.class)
                                        .mapException("new", IllegalArgumentException.class)
                                        .mapException("hit", IOException.class)
                                        .mapException(parse, IllegalStateException.class)
                                        .mapException(constructor, ArithmeticException.class)))
                .doesNotThrowAnyException();
    }

    @Test
    void scriptTrapsAndTheirSupertypesCannotBeMapped() {
        for (var exceptionType : List.of(ScriptTrap.class, RuntimeException.class, Exception.class)) {
            assertConfigurationFails(
                    monster -> monster.mapException("parse", exceptionType),
                    "cannot map " + exceptionType.getName() + ": a script trap must pass through Java calls "
                            + "unchanged, so neither ScriptTrap nor one of its supertypes can be mapped");
        }
    }

    @Test
    void onlyExceptionsCanBeMapped() {
        // The public API takes a Class<? extends Exception>; only a raw or unchecked use can pass anything else.
        var builder = new DeclarationOptions.Builder(Monster.class);

        assertThatThrownBy(() -> builder.mapException("parse", Error.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot map java.lang.Error: it is not a java.lang.Exception");
    }

    @Test
    void mappingsNeedAMethodOrConstructorWithAScriptResult() throws ReflectiveOperationException {
        assertConfigurationFails(
                monster -> monster.mapException("prase", NumberFormatException.class),
                "%s$Monster has no public method or constructor named 'prase'".formatted(FIXTURES));
        assertConfigurationFails(
                monster -> monster.mapException("MAXIMUM_HEALTH", ArithmeticException.class),
                "%s$Monster has no public method or constructor named 'MAXIMUM_HEALTH'".formatted(FIXTURES));
        assertThatThrownBy(() -> Engine.builder()
                        .declareClass(Named.class, named -> named.mapException("new", IllegalStateException.class)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(FIXTURES + "$Named has no public method or constructor named 'new'");

        var weight = Monster.class.getMethod("weight");
        var expected = "cannot map exceptions of " + weight + ": it returns a Java double, which is not a script type "
                + "and can only be converted from the call itself; map a method returning int, long or float instead";
        assertConfigurationFails(monster -> monster.mapException("weight", ArithmeticException.class), expected);
        assertConfigurationFails(monster -> monster.mapException(weight, ArithmeticException.class), expected);
        assertThatCode(() -> Engine.builder()
                        .declareClass(Monster.class, monster -> monster.mapException("id", ArithmeticException.class)))
                .doesNotThrowAnyException();

        var field = Monster.class.getField("MAXIMUM_HEALTH");
        assertConfigurationFails(
                monster -> monster.mapException(field, ArithmeticException.class),
                "cannot map exceptions of " + field + ": only methods and constructors throw exceptions");
    }

    @Test
    void theOptionsAreCollectedInOrder() throws NoSuchMethodException {
        var parse = Monster.class.getMethod("parse", String.class);
        var builder = new DeclarationOptions.Builder(Monster.class);
        builder.expose("parse", "health");
        builder.expose("hit", "parse");
        builder.hide(parse);
        builder.nullable("parse");
        builder.mapException("parse", NumberFormatException.class);
        builder.mapException("parse", IllegalStateException.class);
        builder.mapException(parse, ArithmeticException.class);

        var options = builder.build();

        assertThat(options.narrowed()).isTrue();
        assertThat(options.exposedNames()).containsExactly("parse", "health", "hit");
        assertThat(options.hiddenMembers()).containsExactly(parse);
        assertThat(options.nullableNames()).containsExactly("parse");
        assertThat(options.nullMarked()).isFalse();
        assertThat(options.allowErasedParameters()).isFalse();
        assertThat(options.mappingsByName().get("parse"))
                .containsExactly(NumberFormatException.class, IllegalStateException.class);
        assertThat(options.mappingsByMember().get(parse)).containsExactly(ArithmeticException.class);
        assertThatThrownBy(() -> options.exposedNames().add("roar")).isInstanceOf(UnsupportedOperationException.class);

        var defaults = new DeclarationOptions.Builder(Monster.class).build();
        assertThat(defaults.narrowed()).isFalse();
        assertThat(defaults.hiddenNames()).isEmpty();
    }

    @Test
    void buildingInitialisesTheDeclaredClassesInDeclarationOrder() {
        var builder = Engine.builder().declareClass(Second.class).declareClass(First.class);
        assertThat(InitialisationFixtures.INITIALISED).isEmpty();

        builder.build();

        assertThat(InitialisationFixtures.INITIALISED).containsExactly("Second", "First");
    }

    @Test
    void aFailingStaticInitialiserMakesBuildingFail() {
        var builder = Engine.builder().declareClass(Failing.class);

        assertThatThrownBy(builder::build)
                .isInstanceOf(ExceptionInInitializerError.class)
                .cause()
                .hasMessage("the static initialiser failed");
    }

    @Test
    void buildingRejectsAMappingOfAMemberScriptsCannotSee() {
        var builder = Engine.builder()
                .declareClass(
                        Monster.class,
                        monster -> monster.hide("parse").mapException("parse", NumberFormatException.class));

        assertThatThrownBy(builder::build)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("cannot build the engine: the declaration of " + FIXTURES
                        + "$Monster maps exceptions of 'parse', but scripts cannot see it through that class");
    }

    @Test
    void buildingRejectsTwoReachableClassesOfOneName() throws ClassNotFoundException {
        var secondLoader =
                new ChildFirstClassLoader("second-loader", List.of(CollisionFixtures.class.getName()), List.of());
        var otherCollider = secondLoader.loadClass(Collider.class.getName());
        var otherHolder = secondLoader.loadClass(Holder.class.getName());
        var runtimeLoader = new ChildFirstClassLoader("runtime-copy", List.of(StringCell.class.getName()), List.of());
        var otherStringCell = runtimeLoader.loadClass(StringCell.class.getName());

        var twoDeclared = Engine.builder()
                .declareClass(Collider.class)
                .declareClass(otherCollider, collider -> collider.name("OtherCollider"));
        var declaredAndBoundary = Engine.builder().declareClass(Handle.class).declareClass(otherHolder);
        var declaredAndRuntime = Engine.builder().declareClass(otherStringCell);

        assertCollision(twoDeclared, Collider.class, "second-loader");
        assertCollision(declaredAndBoundary, Handle.class, "second-loader");
        assertCollision(declaredAndRuntime, StringCell.class, "runtime-copy");
        assertThatCode(() -> Engine.builder()
                        .declareClass(Holder.class)
                        .declareClass(Handle.class)
                        .build())
                .doesNotThrowAnyException();
    }

    private static void assertCollision(Engine.Builder builder, Class<?> type, String otherLoaderName) {
        assertThatThrownBy(builder::build)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cannot build the engine: scripts would reach two classes named " + type.getName()
                        + ", from the class loader 'app' and the class loader '" + otherLoaderName
                        + "', but a script class loader resolves classes by name, so it can see only one");
    }

    private static void assertRejected(Class<?> type, String message) {
        assertThatThrownBy(() -> Engine.builder().declareClass(type))
                .as(type.getName())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> Engine.builder().declareClass(type, declaration -> {}))
                .as(type.getName())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    private static void assertInvalidName(String name, String reason) {
        assertConfigurationFails(
                monster -> monster.name(name),
                "'" + name + "' is not a valid script name for " + FIXTURES + "$Monster: " + reason);
    }

    private static void assertConfigurationFails(Consumer<ClassDeclaration> configuration, String message) {
        assertConfigurationFails(configuration, IllegalArgumentException.class, message);
    }

    private static void assertConfigurationFails(
            Consumer<ClassDeclaration> configuration, Class<? extends Exception> exceptionType, String message) {
        assertThatThrownBy(() -> Engine.builder().declareClass(Monster.class, configuration))
                .isInstanceOf(exceptionType)
                .hasMessage(message);
    }
}
