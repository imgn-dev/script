package be.imgn.script.internal.java;

import static java.util.stream.Collectors.joining;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.ClassDeclaration;
import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.internal.java.DeclarationFixtures.Direction;
import be.imgn.script.internal.java.DeclarationFixtures.Point;
import be.imgn.script.internal.java.ModelFixtures.Atlas;
import be.imgn.script.internal.java.ModelFixtures.Badge;
import be.imgn.script.internal.java.ModelFixtures.Bounds;
import be.imgn.script.internal.java.ModelFixtures.Box;
import be.imgn.script.internal.java.ModelFixtures.Creature;
import be.imgn.script.internal.java.ModelFixtures.Den;
import be.imgn.script.internal.java.ModelFixtures.Duck;
import be.imgn.script.internal.java.ModelFixtures.Entity;
import be.imgn.script.internal.java.ModelFixtures.Forgery;
import be.imgn.script.internal.java.ModelFixtures.Frog;
import be.imgn.script.internal.java.ModelFixtures.GameException;
import be.imgn.script.internal.java.ModelFixtures.Guarded;
import be.imgn.script.internal.java.ModelFixtures.Handler;
import be.imgn.script.internal.java.ModelFixtures.Hero;
import be.imgn.script.internal.java.ModelFixtures.HeroHandler;
import be.imgn.script.internal.java.ModelFixtures.HeroHandling;
import be.imgn.script.internal.java.ModelFixtures.HeroRelay;
import be.imgn.script.internal.java.ModelFixtures.InheritingHandler;
import be.imgn.script.internal.java.ModelFixtures.Inventory;
import be.imgn.script.internal.java.ModelFixtures.Medal;
import be.imgn.script.internal.java.ModelFixtures.Mishap;
import be.imgn.script.internal.java.ModelFixtures.Named;
import be.imgn.script.internal.java.ModelFixtures.OpenBase;
import be.imgn.script.internal.java.ModelFixtures.ParseError;
import be.imgn.script.internal.java.ModelFixtures.Pebble;
import be.imgn.script.internal.java.ModelFixtures.Pond;
import be.imgn.script.internal.java.ModelFixtures.Reflective;
import be.imgn.script.internal.java.ModelFixtures.Ribbon;
import be.imgn.script.internal.java.ModelFixtures.RuleError;
import be.imgn.script.internal.java.ModelFixtures.Rules;
import be.imgn.script.internal.java.ModelFixtures.Shape;
import be.imgn.script.internal.java.ModelFixtures.Signpost;
import be.imgn.script.internal.java.ModelFixtures.Spot;
import be.imgn.script.internal.java.ModelFixtures.StringBox;
import be.imgn.script.internal.java.ModelFixtures.Swimmer;
import be.imgn.script.internal.java.ModelFixtures.Toad;
import be.imgn.script.internal.java.ModelFixtures.Vault;
import be.imgn.script.internal.java.ModelFixtures.Walker;
import java.io.IOException;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The member model computed when an engine is built (milestone 3 design 2): visible members, overrides, statics,
/// constructors, forbidden types, hiding and exposing, unsafe generic parameters, undeclared types seen as their
/// nearest declared supertype or as opaque, accessibility, boundary types and exception mappings.
class JavaClassModelTest {

    @Test
    void membersOfUndeclaredSupertypesAreNotVisible() {
        var classes = classes(declare(Entity.class), declare(Hero.class), declare(Named.class));

        var hero = classes.model(Hero.class).orElseThrow();

        assertThat(signatures(hero))
                .containsExactly(
                        "Entity.attack(Entity)void",
                        "Hero.compareTo(Hero)int",
                        "Hero.copy()Hero",
                        "Entity.describe()String",
                        "Hero.name()String",
                        "Hero.power()Integer",
                        "Hero.recruit()Hero",
                        "Hero.tag()String");
        assertThat(hero.fields().keySet()).containsExactly("level");
        assertThat(hero.declaredSupertypes())
                .extracting(DeclaredClass::javaClass)
                .containsExactly(Entity.class, Named.class);
        // Declared by Object, BaseObject and Tagged only: never visible.
        for (var name : List.of("baseMethod", "getClass", "hashCode", "toString", "wait")) {
            assertThat(hero.methods(name)).as(name).isEmpty();
        }
        assertThat(hero.field("baseField")).isEmpty();
    }

    @Test
    void membersOfAPackagePrivateSuperclassAreNotVisibleThroughItsBridges() {
        var den = classes(declare(Den.class)).model(Den.class).orElseThrow();

        // Den has a public bridge of reveal(), synthetic, which javac adds so that Java code can call it.
        assertThat(Arrays.stream(Den.class.getDeclaredMethods())
                        .filter(method -> method.getName().equals("reveal")))
                .singleElement()
                .matches(method -> method.isSynthetic() && method.isBridge());
        assertThat(signatures(den)).containsExactly("Den.name()String");
        assertThat(den.fields()).isEmpty();
    }

    @Test
    void theMembersThrowableDeclaresAreNotVisibleOnADeclaredException() {
        var mishap = classes(declare(Mishap.class)).model(Mishap.class).orElseThrow();

        assertThat(signatures(mishap)).containsExactly("Mishap.code()int");
        assertThat(mishap.fields()).isEmpty();
    }

    @Test
    void theImplicitMembersOfRecordsAndEnumsAreTheirOwn() {
        // The members javac writes for a record or an enum are declared by that class, like hand-written ones; the
        // members of Record, Enum and Object are not.
        var classes = classes(declare(Point.class), declare(Direction.class));

        assertThat(signatures(classes.model(Point.class).orElseThrow()))
                .containsExactly(
                        "Point.equals(Object)boolean",
                        "Point.hashCode()int",
                        "Point.toString()String",
                        "Point.x()int",
                        "Point.y()int");
        var direction = classes.model(Direction.class).orElseThrow();
        assertThat(signatures(direction))
                .containsExactly("Direction.valueOf(String)Direction", "Direction.values()Direction[]");
        assertThat(direction.fields().keySet()).containsExactly("NORTH", "SOUTH");
        assertThat(resultOf(direction, "values"))
                .isEqualTo(new JavaValueType.Opaque(Direction[].class, Direction[].class, false));
    }

    @Test
    void anInterfaceMemberIsVisibleThroughItsDeclaredImplementations() {
        var classes = classes(declare(Hero.class), declare(Named.class));

        var name = classes.model(Hero.class).orElseThrow().instanceMethods("name");
        var inherited = classes.model(Named.class).orElseThrow().instanceMethods("name");

        assertThat(name).singleElement().satisfies(method -> {
            assertThat(method.declaringClass().javaClass()).isEqualTo(Hero.class);
            assertThat(method.ownerIsInterface()).isFalse();
        });
        assertThat(inherited).singleElement().satisfies(method -> {
            assertThat(method.declaringClass().javaClass()).isEqualTo(Named.class);
            assertThat(method.ownerIsInterface()).isTrue();
        });
    }

    @Test
    void overridesAreOneMemberWithTheMostSpecificResult() {
        var classes = classes(declare(Entity.class), declare(Hero.class));
        var entity = classes.model(Entity.class).orElseThrow();
        var hero = classes.model(Hero.class).orElseThrow();

        // Hero.copy() and the bridge javac adds for Entity.copy() are one member; so are compareTo and its bridge.
        assertThat(hero.methods("copy")).singleElement().satisfies(copy -> {
            assertThat(copy.declaringClass().javaClass()).isEqualTo(Hero.class);
            assertThat(copy.result()).isEqualTo(new JavaValueType.Declared(declaredClass(Hero.class), false));
            assertThat(copy.descriptor()).isEqualTo(MethodTypeDesc.of(describe(Hero.class)));
        });
        assertThat(hero.methods("compareTo")).hasSize(1);
        assertThat(entity.methods("copy")).singleElement().satisfies(copy -> {
            assertThat(copy.declaringClass().javaClass()).isEqualTo(Entity.class);
            assertThat(copy.result().javaClass()).isEqualTo(Entity.class);
        });
    }

    @Test
    void anInheritedMethodNotRedeclaredKeepsItsDeclaringClass() {
        var classes = classes(declare(Entity.class), declare(Hero.class));

        var attack = classes.model(Hero.class).orElseThrow().methods("attack");

        assertThat(attack).singleElement().satisfies(method -> {
            assertThat(method.declaringClass().javaClass()).isEqualTo(Entity.class);
            assertThat(method.kind()).isEqualTo(JavaMethod.Kind.INSTANCE_METHOD);
            assertThat(method.parameters())
                    .containsExactly(new JavaValueType.Declared(declaredClass(Entity.class), false));
        });
    }

    @Test
    void theNearestFieldOfANameHidesTheOthers() {
        var classes = classes(declare(Entity.class), declare(Hero.class));

        var heroLevel = classes.model(Hero.class).orElseThrow().field("level").orElseThrow();
        var entityLevel =
                classes.model(Entity.class).orElseThrow().field("level").orElseThrow();

        assertThat(heroLevel.declaringClass().javaClass()).isEqualTo(Hero.class);
        assertThat(heroLevel.isStatic()).isTrue();
        assertThat(entityLevel.isStatic()).isFalse();
        assertThat(entityLevel.declaringClass().javaClass()).isEqualTo(Entity.class);
        assertThat(heroLevel.descriptor()).isEqualTo(ConstantDescs.CD_int);
        assertThat(heroLevel.writable()).isTrue();
    }

    @Test
    void staticMembersAreVisibleOnlyOnTheirDeclaringClass() {
        var classes = classes(declare(Entity.class), declare(Hero.class), declare(Named.class));
        var entity = classes.model(Entity.class).orElseThrow();
        var hero = classes.model(Hero.class).orElseThrow();
        var named = classes.model(Named.class).orElseThrow();

        assertThat(entity.staticMethods("create")).singleElement().satisfies(create -> {
            assertThat(create.kind()).isEqualTo(JavaMethod.Kind.STATIC_METHOD);
            assertThat(create.isStatic()).isTrue();
        });
        assertThat(entity.field("count").orElseThrow().isStatic()).isTrue();
        assertThat(entity.field("count").orElseThrow().writable()).isTrue();
        assertThat(entity.field("MAXIMUM_LEVEL").orElseThrow().writability()).isEqualTo(JavaField.Writability.FINAL);
        assertThat(hero.methods("create")).isEmpty();
        assertThat(hero.field("count")).isEmpty();
        assertThat(hero.field("MAXIMUM_LEVEL")).isEmpty();
        assertThat(hero.methods("anonymous")).isEmpty();
        assertThat(named.staticMethods("anonymous"))
                .singleElement()
                .satisfies(anonymous -> assertThat(anonymous.ownerIsInterface()).isTrue());
        assertThat(entity.instanceMethods("create")).isEmpty();
    }

    @Test
    void onlyConcreteClassesHaveConstructors() {
        var classes = classes(declare(Entity.class), declare(Shape.class), declare(Named.class));

        var constructors = classes.model(Entity.class).orElseThrow().constructors();

        assertThat(constructors).singleElement().satisfies(constructor -> {
            assertThat(constructor.kind()).isEqualTo(JavaMethod.Kind.CONSTRUCTOR);
            assertThat(constructor.name()).isEqualTo("<init>");
            assertThat(constructor.isStatic()).isFalse();
            assertThat(constructor.result()).isEqualTo(new JavaValueType.Declared(declaredClass(Entity.class), false));
            assertThat(constructor.descriptor()).isEqualTo(ConstantDescs.MTD_void);
        });
        assertThat(classes.model(Shape.class).orElseThrow().constructors()).isEmpty();
        assertThat(classes.model(Shape.class).orElseThrow().methods("area")).hasSize(1);
        assertThat(classes.model(Named.class).orElseThrow().constructors()).isEmpty();
    }

    @Test
    void membersMentioningForbiddenTypesAreNotVisible() {
        var model = classes(declare(Reflective.class)).model(Reflective.class).orElseThrow();

        assertThat(model.methods().keySet()).containsExactly("anything", "plain");
        assertThat(model.fields()).isEmpty();
        assertThat(model.methods("anything").getFirst().result())
                .isEqualTo(new JavaValueType.Opaque(Object.class, Object.class, false));
    }

    @Test
    void theDeclarationHidesMembersByNameAndByMember() throws NoSuchMethodException {
        var addCount = Inventory.class.getMethod("add", int.class);

        var hidden = model(Inventory.class, inventory -> inventory.hide("clear", "size"));
        var hiddenOverload = model(Inventory.class, inventory -> inventory.hide(addCount));
        var hiddenConstructors = model(Inventory.class, inventory -> inventory.hide("new"));

        assertThat(hidden.methods().keySet()).containsExactly("add", "count");
        assertThat(hidden.fields()).isEmpty();
        assertThat(signatures(hiddenOverload.methods("add"))).containsExactly("Inventory.add(String)void");
        assertThat(hiddenConstructors.constructors()).isEmpty();
    }

    @Test
    void theDeclarationNarrowsToTheMembersItExposesAndHidingWins() throws ReflectiveOperationException {
        var addItem = Inventory.class.getMethod("add", String.class);
        var sizedConstructor = Inventory.class.getConstructor(int.class);

        var exposed = model(Inventory.class, inventory -> inventory.expose("count", "size"));
        var exposedMembers = model(Inventory.class, inventory -> {
            inventory.expose(addItem, sizedConstructor);
            inventory.expose("clear");
        });
        var hidingWins = model(Inventory.class, inventory -> {
            inventory.expose("count", "clear");
            inventory.hide("clear");
        });

        assertThat(exposed.methods().keySet()).containsExactly("count");
        assertThat(exposed.fields().keySet()).containsExactly("size");
        assertThat(exposed.constructors()).isEmpty();
        assertThat(signatures(exposedMembers)).containsExactly("Inventory.add(String)void", "Inventory.clear()void");
        assertThat(exposedMembers.constructors())
                .singleElement()
                .satisfies(constructor -> assertThat(constructor.descriptor())
                        .isEqualTo(MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int)));
        assertThat(hidingWins.methods().keySet()).containsExactly("count");
    }

    @Test
    void hidingAndExposingApplyThroughTheirOwnClassOnly() throws NoSuchMethodException {
        var entityCopy = Entity.class.getMethod("copy");

        // Hiding a member on a supertype that declares it hides it on its subtypes, unless they redeclare it.
        var entityHides =
                classes(declare(Entity.class, entity -> entity.hide("attack", "copy", "level")), declare(Hero.class));
        // Hiding a member on a subtype keeps it on the supertype that declares it.
        var heroHides = classes(declare(Hero.class, hero -> hero.hide("name")), declare(Named.class));
        // A Member names the method and every override of it.
        var heroHidesOverride = classes(declare(Entity.class), declare(Hero.class, hero -> hero.hide(entityCopy)));

        var hero = entityHides.model(Hero.class).orElseThrow();
        assertThat(hero.methods("attack")).isEmpty();
        assertThat(hero.methods("copy")).hasSize(1);
        assertThat(hero.field("level").orElseThrow().declaringClass().javaClass())
                .isEqualTo(Hero.class);
        assertThat(heroHides.model(Hero.class).orElseThrow().methods("name")).isEmpty();
        assertThat(heroHides.model(Named.class).orElseThrow().methods("name")).hasSize(1);
        assertThat(heroHidesOverride.model(Hero.class).orElseThrow().methods("copy"))
                .isEmpty();
        assertThat(heroHidesOverride.model(Entity.class).orElseThrow().methods("copy"))
                .hasSize(1);
    }

    /// `Handler.handle(Object)` names `HeroHandler.handle(Hero)`, which overrides it through the bridge javac adds.
    @Test
    void aMemberOfAGenericSupertypeNamesItsOverridesForTheTypeArguments() throws NoSuchMethodException {
        var handle = Handler.class.getMethod("handle", Object.class);

        var hidden = model(HeroHandler.class, handler -> handler.hide(handle));
        var exposed = model(HeroHandler.class, handler -> handler.expose(handle));
        var mapped = model(HeroHandler.class, handler -> handler.mapException(handle, IllegalStateException.class));
        var relayed = model(HeroRelay.class, relay -> relay.hide(handle));

        assertThat(hidden.methods().keySet()).containsExactly("rest");
        assertThat(signatures(exposed)).containsExactly("HeroHandler.handle(Hero)void");
        assertThat(mapped.methods("handle").getFirst().exceptionMapping())
                .isEqualTo(new ExceptionMappingInfo(
                        List.of(IllegalStateException.class), new JavaValueType.JavaString(false)));
        assertThat(relayed.methods()).isEmpty();
    }

    /// `getMethod` on the class itself returns javac's bridge `handle(Object)`, which names the method it calls.
    @Test
    void aBridgeNamesTheMethodItCalls() throws NoSuchMethodException {
        var bridge = HeroHandler.class.getMethod("handle", Object.class);

        var hidden = model(HeroHandler.class, handler -> handler.hide(bridge));
        var exposed = model(HeroHandler.class, handler -> handler.expose(bridge));
        var mapped = model(HeroHandler.class, handler -> handler.mapException(bridge, IllegalStateException.class));

        assertThat(bridge.isBridge()).isTrue();
        assertThat(hidden.methods().keySet()).containsExactly("rest");
        assertThat(signatures(exposed)).containsExactly("HeroHandler.handle(Hero)void");
        assertThat(mapped.methods("handle").getFirst().exceptionMapping())
                .isEqualTo(new ExceptionMappingInfo(
                        List.of(IllegalStateException.class), new JavaValueType.JavaString(false)));
    }

    /// `handle(Hero)` implements `Handler.handle(T)` in [InheritingHandler] only, which gives `T` its argument.
    @Test
    void aMethodOfAGenericSupertypeNamesItsImplementationInheritedFromAnotherClass() throws NoSuchMethodException {
        var handle = Handler.class.getMethod("handle", Object.class);
        var bridge = InheritingHandler.class.getMethod("handle", Object.class);

        for (var named : List.of(handle, bridge)) {
            var hidden = classes(declare(HeroHandling.class), declare(InheritingHandler.class, h -> h.hide(named)));
            var exposed = classes(declare(HeroHandling.class), declare(InheritingHandler.class, h -> h.expose(named)));
            var mapped = classes(
                    declare(HeroHandling.class),
                    declare(InheritingHandler.class, h -> h.mapException(named, IllegalStateException.class)));

            assertThat(hidden.model(InheritingHandler.class).orElseThrow().methods())
                    .isEmpty();
            assertThat(signatures(exposed.model(InheritingHandler.class).orElseThrow()))
                    .containsExactly("HeroHandling.handle(Hero)void");
            assertThat(mapped.model(InheritingHandler.class)
                            .orElseThrow()
                            .methods("handle")
                            .getFirst()
                            .exceptionMapping())
                    .isNotNull();
        }
    }

    /// Hiding a member scripts cannot see anyway does no harm: a host may hide defensively.
    @Test
    void hidingAMemberScriptsCannotSeeAnywayIsAccepted() throws NoSuchMethodException {
        var unsafe = Box.class.getMethod("put", Object.class);
        var inheritedStatic = Entity.class.getMethod("create");
        var attack = Entity.class.getMethod("attack", Entity.class);
        var ofUndeclaredClass = Object.class.getMethod("toString");

        var box = model(Box.class, declaration -> declaration.hide(unsafe));
        var classes = classes(
                declare(Entity.class, entity -> entity.hide(attack)),
                declare(Hero.class, hero -> hero.hide(inheritedStatic, attack, ofUndeclaredClass)));

        assertThat(box.methods()).doesNotContainKey("put");
        assertThat(classes.model(Hero.class).orElseThrow().methods()).doesNotContainKeys("create", "attack");
    }

    /// Exposing a member scripts cannot see would let the host believe that it is exposed.
    @Test
    void exposingAMemberScriptsCannotSeeIsRejected() throws NoSuchMethodException {
        var toString = Object.class.getMethod("toString");
        var unsafe = Box.class.getMethod("put", Object.class);
        var handle = Handler.class.getMethod("handle", Object.class);
        var prefix = "cannot build the engine: the declaration of ";

        assertThatThrownBy(() -> model(HeroRelay.class, relay -> relay.expose(handle, toString)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(prefix + HeroRelay.class.getName() + " exposes " + toString
                        + ", which is not a member scripts could see through that class");
        assertThatThrownBy(() -> model(Box.class, declaration -> declaration.expose(unsafe)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(prefix + Box.class.getName() + " exposes " + unsafe
                        + ", which is not a member scripts could see through that class");
    }

    /// In Java, `forgery.label` is the field `Forgery` declares, whether scripts can see it or not.
    @Test
    void aFieldTheClassDeclaresShadowsInheritedOnesEvenWhenNotVisible() throws NoSuchFieldException {
        var forgerySign = Forgery.class.getField("sign");

        var classes = classes(declare(Signpost.class), declare(Forgery.class, forgery -> forgery.hide(forgerySign)));

        assertThat(classes.model(Forgery.class).orElseThrow().fields().keySet()).containsExactly("direction");
        assertThat(classes.model(Signpost.class).orElseThrow().fields().keySet())
                .containsExactly("direction", "label", "sign");
    }

    @Test
    void membersThatAreNotPublicAreNotVisible() {
        var model = model(Guarded.class, _ -> {});

        assertThat(model.methods().keySet()).containsExactly("visible");
        assertThat(model.fields()).isEmpty();
        assertThat(model.constructors())
                .singleElement()
                .satisfies(constructor -> assertThat(constructor.descriptor()).isEqualTo(ConstantDescs.MTD_void));
    }

    @Test
    void unsafeGenericParametersAreTheThreeCasesOfTheDesign() {
        var box = model(Box.class, _ -> {});

        // A type variable of the class: put(E), putAll(List<E>), putArray(E[]), Box(E).
        // A parameterized type other than with ?: register(List<String>), registerAll(List<String>[]),
        // configure(Map<String, ?>). A type variable of the method used twice: set(Key<T>, T), store(T, T),
        // identity(T) -> T.
        for (var name : List.of(
                "put", "putAll", "putArray", "register", "registerAll", "configure", "set", "store", "identity")) {
            assertThat(box.methods(name)).as(name).isEmpty();
        }
        assertThat(box.constructors()).isEmpty();
        // Safe: an unbounded wildcard, a type variable of the method used once, and every result.
        assertThat(signatures(box)).containsExactly("Box.get()Object", "Box.inspect(List)void", "Box.log(Object)void");
    }

    @Test
    void parametersWithUnsafeBoundsHideTheirMembers() {
        var bounds = model(Bounds.class, _ -> {});

        // Unsafe: a direct bound <T extends List<Creature>>, one through another variable <T extends U> with
        // <U extends List<String>>, a recursive bound <T extends Comparable<T>>, and a class type variable
        // <T extends E>.
        for (var name : List.of("direct", "transitive", "recursive", "classBound")) {
            assertThat(bounds.methods(name)).as(name).isEmpty();
        }
        // Safe: <T extends Comparable<?>> and <T extends Number>.
        assertThat(signatures(bounds))
                .containsExactly("Bounds.comparable(Comparable)void", "Bounds.number(Number)void");
    }

    @Test
    void theDeclarationCanAllowParametersWithUnsafeBounds() {
        var bounds = model(Bounds.class, DeclarationOptions.Builder::allowErasedParameters);

        assertThat(bounds.methods().keySet())
                .containsExactly("classBound", "comparable", "direct", "number", "recursive", "transitive");
    }

    @Test
    void fieldsOfUnsafeGenericTypesAreReadOnly() {
        var box = model(Box.class, _ -> {});

        assertThat(box.field("content").orElseThrow().writability()).isEqualTo(JavaField.Writability.READ_ONLY);
        assertThat(box.field("names").orElseThrow().writable()).isFalse();
        assertThat(box.field("anything").orElseThrow().writable()).isTrue();
    }

    @Test
    void aTypeVariableOfAnEnclosingClassIsUnsafe() {
        var slot = model(Box.Slot.class, _ -> {});

        assertThat(slot.methods().keySet()).containsExactly("capacity");
        // The constructor's implicit outer instance is a raw Box: safe.
        assertThat(slot.constructors())
                .singleElement()
                .satisfies(constructor -> assertThat(constructor.parameters())
                        .extracting(JavaValueType::javaClass)
                        .containsExactly(Box.class));
    }

    @Test
    void theDeclarationCanAllowErasedParameters() {
        var box = model(Box.class, DeclarationOptions.Builder::allowErasedParameters);

        assertThat(box.methods().keySet())
                .containsExactly(
                        "configure",
                        "get",
                        "identity",
                        "inspect",
                        "log",
                        "put",
                        "putAll",
                        "putArray",
                        "register",
                        "registerAll",
                        "set",
                        "store");
        assertThat(box.constructors()).hasSize(1);
        assertThat(box.field("content").orElseThrow().writable()).isTrue();
        assertThat(box.field("names").orElseThrow().writable()).isTrue();
    }

    /// The subclass's own type shows a member with an erased parameter, or a writable field of such a type, only if
    /// both declarations allow them. Through a value seen as the supertype they stay open: see
    /// [#allowingErasedParametersOpensThemOnEveryValueSeenAsTheClass()].
    @Test
    void erasedParametersOfASupertypeAreVisibleThroughTheSubclassTypeOnlyIfBothAllowThem() {
        var subclassDoesNot = classes(
                declare(Box.class, DeclarationOptions.Builder::allowErasedParameters), declare(StringBox.class));
        var both = classes(
                declare(Box.class, DeclarationOptions.Builder::allowErasedParameters),
                declare(StringBox.class, DeclarationOptions.Builder::allowErasedParameters));

        assertThat(subclassDoesNot.model(StringBox.class).orElseThrow().methods("put"))
                .isEmpty();
        assertThat(subclassDoesNot
                        .model(StringBox.class)
                        .orElseThrow()
                        .field("content")
                        .orElseThrow()
                        .writable())
                .isFalse();
        assertThat(both.model(StringBox.class).orElseThrow().methods("put")).hasSize(1);
    }

    /// By design: opting in on `Box` opens its erased members on every value a script sees as a `Box`, a
    /// `StringBox` widened to `Box` included, so the host accepts heap pollution for the whole hierarchy.
    @Test
    void allowingErasedParametersOpensThemOnEveryValueSeenAsTheClass() {
        var engine = Engine.builder()
                .declareClass(Box.class, ClassDeclaration::allowErasedParameters)
                .declareClass(StringBox.class)
                .declareClass(Creature.class)
                .build();
        var vm = engine.newVm(_ -> {});
        vm.load(Source.of("pollution.script", """
                export fn pollute(box: StringBox) {
                    let wide: Box = box;
                    wide.content = new Creature();
                }
                """));
        var box = new StringBox();

        vm.call("pollution", "pollute", box);

        Box<?> wide = box;
        assertThat(wide.content).isInstanceOf(Creature.class);
    }

    @Test
    void undeclaredResultsAreSeenAsTheirNearestDeclaredSupertype() {
        var classes =
                classes(declare(Pond.class), declare(Creature.class), declare(Walker.class), declare(Swimmer.class));
        var pond = classes.model(Pond.class).orElseThrow();

        // The superclass chain comes first, then the interfaces breadth first, those the class and its
        // superclasses name first.
        assertThat(resultOf(pond, "duck"))
                .isEqualTo(new JavaValueType.SeenAsDeclared(Duck.class, declaredClass(Creature.class), false));
        assertThat(resultOf(pond, "frog"))
                .isEqualTo(new JavaValueType.SeenAsDeclared(Frog.class, declaredClass(Walker.class), false));
        assertThat(resultOf(pond, "toad"))
                .isEqualTo(new JavaValueType.SeenAsDeclared(Toad.class, declaredClass(Swimmer.class), false));
    }

    /// A record declared or mapped as a struct is a struct record, never seen as a declared sealed type that permits
    /// it (milestone 4 design 8.2); the members that return or take one and the fields of one are visible.
    @Test
    void structRecordsAreClassifiedAsSuchAndMembersUsingThemVisible() {
        var declarations = List.of(declare(Atlas.class), declare(Badge.class), declare(Medal.class));
        var structs = List.of(
                new StructDeclaration(Ribbon.class, StructDeclaration.Kind.STRUCT, "Ribbon"),
                new StructDeclaration(Spot.class, StructDeclaration.Kind.MAPPING, "vec3"));
        var classes = JavaClasses.of(declarations, structs);
        var declaredClasses = Map.<Class<?>, DeclaredClass>of(
                Atlas.class, declaredClass(Atlas.class),
                Badge.class, declaredClass(Badge.class),
                Medal.class, declaredClass(Medal.class));
        var withRecords =
                new ValueTypes(declaredClasses, classes.structRecords().byClass());
        var withoutRecords = new ValueTypes(declaredClasses, Map.of());

        var atlas = classes.model(Atlas.class).orElseThrow();

        var ribbon = classes.structRecords().of(Ribbon.class).orElseThrow();
        var spot = classes.structRecords().of(Spot.class).orElseThrow();
        assertThat(withRecords.of(Ribbon.class, false)).isEqualTo(new JavaValueType.StructRecord(ribbon, false));
        assertThat(withRecords.of(Spot.class, true)).isEqualTo(new JavaValueType.StructRecord(spot, true));
        assertThat(withoutRecords.of(Ribbon.class, false))
                .isEqualTo(new JavaValueType.SeenAsDeclared(Ribbon.class, declaredClass(Badge.class), false));
        assertThat(signatures(atlas)).containsExactly("Atlas.pin(Ribbon)void", "Atlas.size()int", "Atlas.spot()Spot");
        assertThat(resultOf(atlas, "spot")).isEqualTo(new JavaValueType.StructRecord(spot, false));
        assertThat(atlas.methods("pin").getFirst().parameters())
                .containsExactly(new JavaValueType.StructRecord(ribbon, false));
        assertThat(atlas.constructors()).hasSize(2);
        assertThat(atlas.fields()).containsOnlyKeys("home");
        assertThat(atlas.field("home").orElseThrow().type()).isEqualTo(new JavaValueType.StructRecord(spot, false));
        assertThat(classes.declaredClassOf(Ribbon.class)).isEmpty();
        assertThat(classes.reachableClasses()).containsValues(Ribbon.class, Spot.class);
        assertThat(classes.boundaryTypes()).doesNotContain(Ribbon.class, Spot.class);
    }

    @Test
    void undeclaredTypesWithoutADeclaredSupertypeAndArraysAreOpaque() {
        var classes = classes(declare(Pond.class), declare(Creature.class));
        var pond = classes.model(Pond.class).orElseThrow();

        assertThat(resultOf(pond, "pebble")).isEqualTo(new JavaValueType.Opaque(Pebble.class, Pebble.class, false));
        assertThat(resultOf(pond, "creatures"))
                .isEqualTo(new JavaValueType.Opaque(Creature[].class, Creature[].class, false));
        assertThat(resultOf(pond, "depths")).isEqualTo(new JavaValueType.Opaque(int[].class, int[].class, false));
        assertThat(resultOf(pond, "anything")).isEqualTo(new JavaValueType.Opaque(Object.class, Object.class, false));
        assertThat(resultOf(pond, "name")).isEqualTo(new JavaValueType.JavaString(false));
        assertThat(pond.methods("throwIn").getFirst().parameters())
                .containsExactly(new JavaValueType.Opaque(Pebble.class, Pebble.class, false));
    }

    @Test
    void inaccessibleTypesAreSeenAsAnAccessibleSupertypeAndHideParameters() throws ClassNotFoundException {
        var classes = classes(declare(Vault.class), declare(Creature.class));
        var vault = classes.model(Vault.class).orElseThrow();
        var secret = Class.forName(ModelFixtures.class.getName() + "$Secret");
        var secretCreature = Class.forName(ModelFixtures.class.getName() + "$SecretCreature");

        assertThat(resultOf(vault, "secret")).isEqualTo(new JavaValueType.Opaque(secret, OpenBase.class, false));
        assertThat(resultOf(vault, "creature"))
                .isEqualTo(new JavaValueType.SeenAsDeclared(secretCreature, declaredClass(Creature.class), false));
        assertThat(resultOf(vault, "secrets"))
                .isEqualTo(new JavaValueType.Opaque(secret.arrayType(), Object.class, false));
        assertThat(vault.methods("store")).isEmpty();
        assertThat(vault.field("kept").orElseThrow().type())
                .isEqualTo(new JavaValueType.Opaque(secret, OpenBase.class, false));
        assertThat(vault.field("kept").orElseThrow().writability()).isEqualTo(JavaField.Writability.READ_ONLY);
        assertThat(vault.field("open").orElseThrow().writable()).isTrue();
        assertThat(classes.boundaryTypes()).containsExactly(OpenBase.class, Object.class);
    }

    @Test
    void typesOfPackagesNotExportedToScriptsAreInaccessible(@TempDir Path directory)
            throws IOException, ClassNotFoundException {
        var api = GeneratedHostModule.define(directory);
        var hidden = api.getClassLoader().loadClass(GeneratedHostModule.HIDDEN);
        var base = api.getClassLoader().loadClass(GeneratedHostModule.BASE);

        var classes = classes(declare(api));
        var model = classes.model(api).orElseThrow();

        assertThat(model.methods().keySet()).containsExactly("hidden", "name");
        assertThat(resultOf(model, "hidden")).isEqualTo(new JavaValueType.Opaque(hidden, base, false));
        assertThat(classes.boundaryTypes()).containsExactly(base);
    }

    @Test
    void theBoundaryTypesAreTheAccessibleUndeclaredTypesTheMembersMention() {
        var classes =
                classes(declare(Pond.class), declare(Creature.class), declare(Walker.class), declare(Swimmer.class));

        assertThat(classes.boundaryTypes())
                .containsExactly(Duck.class, Frog.class, Pebble.class, Toad.class, Object.class);
        assertThat(classes.reachableClasses())
                .containsEntry(Pond.class.getName(), Pond.class)
                .containsEntry(Duck.class.getName(), Duck.class)
                .containsEntry(String.class.getName(), String.class)
                .doesNotContainKey(Creature[].class.getName());
        assertThat(classes.declaredClasses())
                .extracting(DeclaredClass::javaClass)
                .containsExactly(Pond.class, Creature.class, Walker.class, Swimmer.class);
        assertThat(JavaClasses.EMPTY.declaredClasses()).isEmpty();
        assertThat(JavaClasses.EMPTY.boundaryTypes()).isEmpty();
        assertThat(JavaClasses.EMPTY.reachableClasses()).containsEntry(String.class.getName(), String.class);
    }

    @Test
    void theModelOfAnotherDeclarationIsRejected() {
        var classes = classes(declare(Pond.class));

        assertThatThrownBy(() -> classes.model(new DeclaredClass(Pond.class, "Lake")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Pond.class.getName() + " is not declared as 'Lake' on this engine");
        assertThat(classes.model(Creature.class)).isEmpty();
    }

    @Test
    void theErrorTypeOfAMappingIsTheNearestDeclaredCommonSuperclassElseString() {
        var noDeclaredException = mapping(rules -> rules.mapException("parse", NumberFormatException.class));
        var commonSuperclass = mapping(
                rules -> {
                    rules.mapException("parse", ParseError.class);
                    rules.mapException("parse", RuleError.class);
                },
                declare(GameException.class));
        var mappedTypeItself = mapping(
                rules -> rules.mapException("parse", ParseError.class),
                declare(GameException.class),
                declare(ParseError.class));
        var noCommonDeclaredSuperclass = mapping(
                rules -> {
                    rules.mapException("parse", ParseError.class);
                    rules.mapException("parse", IOException.class);
                },
                declare(GameException.class));

        assertThat(noDeclaredException.exceptionTypes()).containsExactly(NumberFormatException.class);
        assertThat(noDeclaredException.errorType()).isEqualTo(new JavaValueType.JavaString(false));
        assertThat(commonSuperclass.exceptionTypes()).containsExactly(ParseError.class, RuleError.class);
        assertThat(commonSuperclass.errorType())
                .isEqualTo(new JavaValueType.Declared(declaredClass(GameException.class), false));
        assertThat(mappedTypeItself.errorType())
                .isEqualTo(new JavaValueType.Declared(declaredClass(ParseError.class), false));
        assertThat(noCommonDeclaredSuperclass.errorType()).isEqualTo(new JavaValueType.JavaString(false));
    }

    @Test
    void mappingsApplyToTheMethodsAndConstructorsTheyName() throws ReflectiveOperationException {
        var check = Rules.class.getMethod("check");
        var model = model(Rules.class, rules -> {
            rules.mapException("new", IllegalStateException.class);
            rules.mapException(check, ArithmeticException.class);
        });

        assertThat(model.constructors().getFirst().exceptionMapping()).isNotNull();
        assertThat(model.methods("check").getFirst().exceptionMapping())
                .isEqualTo(new ExceptionMappingInfo(
                        List.of(ArithmeticException.class), new JavaValueType.JavaString(false)));
        assertThat(model.methods("parse").getFirst().exceptionMapping()).isNull();
    }

    @Test
    void aMemberSeenThroughASubclassHasTheMappingsOfBothDeclarations() {
        var classes = classes(
                declare(Entity.class, entity -> entity.mapException("attack", IOException.class)),
                declare(Hero.class, hero -> hero.mapException("attack", IllegalStateException.class)));

        var throughHero =
                classes.model(Hero.class).orElseThrow().methods("attack").getFirst();
        var throughEntity =
                classes.model(Entity.class).orElseThrow().methods("attack").getFirst();

        assertThat(throughHero.exceptionMapping())
                .isNotNull()
                .extracting(ExceptionMappingInfo::exceptionTypes)
                .isEqualTo(List.of(IllegalStateException.class, IOException.class));
        assertThat(throughEntity.exceptionMapping())
                .isNotNull()
                .extracting(ExceptionMappingInfo::exceptionTypes)
                .isEqualTo(List.of(IOException.class));
    }

    @Test
    void mappingsOfMembersThatAreNotVisibleAreRejected() throws NoSuchMethodException {
        var addCount = Inventory.class.getMethod("add", int.class);
        var prefix = "cannot build the engine: the declaration of ";
        var suffix = ", but scripts cannot see it through that class: it is hidden, has a parameter of an unsafe"
                + " generic type, mentions a forbidden or inaccessible type, or is declared by a class that is not"
                + " declared";

        assertMappingRejected(
                declare(Inventory.class, inventory -> {
                    inventory.hide("clear");
                    inventory.mapException("clear", IllegalStateException.class);
                }),
                prefix + Inventory.class.getName() + " maps exceptions of 'clear'" + suffix);
        assertMappingRejected(
                declare(Inventory.class, inventory -> {
                    inventory.hide(addCount);
                    inventory.mapException(addCount, IllegalStateException.class);
                }),
                prefix + Inventory.class.getName() + " maps exceptions of " + addCount + suffix);
        assertMappingRejected(
                declare(Box.class, box -> box.mapException("put", IllegalStateException.class)),
                prefix + Box.class.getName() + " maps exceptions of 'put'" + suffix);
        assertMappingRejected(
                declare(Hero.class, hero -> hero.mapException("baseMethod", IllegalStateException.class)),
                prefix + Hero.class.getName() + " maps exceptions of 'baseMethod'" + suffix);
        assertMappingRejected(
                declare(Shape.class, shape -> shape.mapException("new", IllegalStateException.class)),
                prefix + Shape.class.getName() + " maps exceptions of 'new'" + suffix);
        assertThat(classes(declare(Box.class, box -> {
                            box.allowErasedParameters();
                            box.mapException("put", IllegalStateException.class);
                        }))
                        .model(Box.class)
                        .orElseThrow()
                        .methods("put"))
                .hasSize(1);
    }

    @Test
    void membersAreSortedByNameAndDescriptor() {
        var model = model(Inventory.class, _ -> {});

        assertThat(model.methods().keySet()).containsExactly("add", "clear", "count");
        assertThat(signatures(model.methods("add")))
                .containsExactly("Inventory.add(int)void", "Inventory.add(String)void");
        assertThat(model.constructors())
                .extracting(JavaMethod::descriptor)
                .containsExactly(
                        ConstantDescs.MTD_void, MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_int));
    }

    private static void assertMappingRejected(DeclarationOptions declaration, String message) {
        assertThatThrownBy(() -> classes(declaration))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(message);
    }

    private static ExceptionMappingInfo mapping(
            Consumer<DeclarationOptions.Builder> configuration, DeclarationOptions... others) {
        var declarations = new ArrayList<DeclarationOptions>();
        declarations.add(declare(Rules.class, configuration));
        declarations.addAll(List.of(others));
        var parse = JavaClasses.of(declarations)
                .model(Rules.class)
                .orElseThrow()
                .methods("parse")
                .getFirst();
        return Objects.requireNonNull(parse.exceptionMapping(), "parse has no exception mapping");
    }

    static JavaClasses classes(DeclarationOptions... declarations) {
        return JavaClasses.of(List.of(declarations));
    }

    static DeclarationOptions declare(Class<?> type) {
        return new DeclarationOptions.Builder(type).build();
    }

    static DeclarationOptions declare(Class<?> type, Consumer<DeclarationOptions.Builder> configuration) {
        var builder = new DeclarationOptions.Builder(type);
        configuration.accept(builder);
        return builder.build();
    }

    static ClassModel model(Class<?> type, Consumer<DeclarationOptions.Builder> configuration) {
        return classes(declare(type, configuration)).model(type).orElseThrow();
    }

    static JavaValueType resultOf(ClassModel model, String methodName) {
        return model.methods(methodName).getFirst().result();
    }

    private static DeclaredClass declaredClass(Class<?> type) {
        return new DeclaredClass(type, type.getSimpleName());
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }

    private static List<String> signatures(ClassModel model) {
        return signatures(
                model.methods().values().stream().flatMap(List::stream).toList());
    }

    /// Describes each method as `Owner.name(Parameters)Result`, by script and simple names.
    private static List<String> signatures(List<JavaMethod> methods) {
        return methods.stream()
                .map(method -> method.declaringClass().scriptName() + "." + method.name()
                        + method.parameters().stream()
                                .map(parameter -> parameter.javaClass().getSimpleName())
                                .collect(joining(", ", "(", ")"))
                        + method.result().javaClass().getSimpleName())
                .toList();
    }
}
