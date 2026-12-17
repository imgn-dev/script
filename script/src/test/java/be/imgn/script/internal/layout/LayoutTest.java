package be.imgn.script.internal.layout;

import static be.imgn.script.internal.semantics.TypeFixtures.HERO_TYPE;
import static be.imgn.script.internal.semantics.TypeFixtures.VILLAIN_TYPE;
import static java.lang.constant.ConstantDescs.CD_String;
import static java.lang.constant.ConstantDescs.CD_boolean;
import static java.lang.constant.ConstantDescs.CD_float;
import static java.lang.constant.ConstantDescs.CD_int;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.LinkageRequest;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.semantics.ArrayType;
import be.imgn.script.internal.semantics.BuiltinStructs;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.CompilingModule;
import be.imgn.script.internal.semantics.FieldSymbol;
import be.imgn.script.internal.semantics.FunctionType;
import be.imgn.script.internal.semantics.JavaPrimitiveKind;
import be.imgn.script.internal.semantics.JavaPrimitiveType;
import be.imgn.script.internal.semantics.ListType;
import be.imgn.script.internal.semantics.MapType;
import be.imgn.script.internal.semantics.NullType;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.semantics.OptionType;
import be.imgn.script.internal.semantics.ResultType;
import be.imgn.script.internal.semantics.StructSymbol;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.SumType;
import be.imgn.script.internal.semantics.SumTypeSymbol;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.semantics.TypeFixtures;
import be.imgn.script.internal.semantics.TypeOrigin;
import be.imgn.script.internal.semantics.VariantSymbol;
import be.imgn.script.internal.syntax.SourceSpan;
import be.imgn.script.internal.syntax.VariantForm;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LayoutTest {

    private static final SourceSpan SPAN = new SourceSpan(0, 0);
    private static final TypeOrigin ORIGIN = new TypeOrigin.ModuleOrigin("test");
    private static final ClassDesc HERO_CLASS = describe(TypeFixtures.Hero.class);
    private static final ClassDesc VILLAIN_CLASS = describe(TypeFixtures.Villain.class);
    private static final ClassDesc COLUMN_STORAGE_CLASS = describe(ColumnStorage.class);
    private static final ClassDesc FUNCTION_VALUE_CLASS = describe(FunctionValue.class);
    private static final NullableType NULLABLE_HERO = new NullableType(HERO_TYPE);
    private static final NullableType NULLABLE_VILLAIN = new NullableType(VILLAIN_TYPE);
    private static final NullableType NULLABLE_STRING = new NullableType(BuiltinType.STRING);

    private final Layouts layouts = new Layouts();

    @Test
    void aScalarTypeHasOneScalarWithAnEmptyPath() {
        assertThat(layouts.layoutOf(BuiltinType.I32).scalars())
                .containsExactly(new Scalar("", ScalarKind.INT, CD_int, BuiltinType.I32));
        assertThat(layouts.layoutOf(BuiltinType.BOOL).scalars())
                .containsExactly(new Scalar("", ScalarKind.INT, CD_boolean, BuiltinType.BOOL));
        assertThat(layouts.layoutOf(BuiltinType.F32).scalars())
                .containsExactly(new Scalar("", ScalarKind.FLOAT, CD_float, BuiltinType.F32));
        assertThat(layouts.layoutOf(BuiltinType.STRING).scalars())
                .containsExactly(new Scalar("", ScalarKind.REFERENCE, CD_String, BuiltinType.STRING));
        assertThat(layouts.layoutOf(NULLABLE_STRING).scalars())
                .containsExactly(new Scalar("", ScalarKind.REFERENCE, CD_String, NULLABLE_STRING));
        assertThat(layouts.layoutOf(HERO_TYPE).scalars())
                .containsExactly(new Scalar("", ScalarKind.REFERENCE, HERO_CLASS, HERO_TYPE));
        assertThat(layouts.layoutOf(NULLABLE_HERO).scalars())
                .containsExactly(new Scalar("", ScalarKind.REFERENCE, HERO_CLASS, NULLABLE_HERO));
        assertThat(layouts.layoutOf(TypeFixtures.HANDLE_TYPE).scalars())
                .containsExactly(new Scalar(
                        "", ScalarKind.REFERENCE, describe(TypeFixtures.Handle.class), TypeFixtures.HANDLE_TYPE));
        assertThat(layouts.layoutOf(BuiltinType.I32).variants()).isEmpty();
    }

    @Test
    void theUnitTypeHasNoScalar() {
        var layout = layouts.layoutOf(BuiltinType.UNIT);

        assertThat(layout.scalars()).isEmpty();
        assertThat(layout.scalarCount()).isZero();
    }

    @Test
    void typesWithoutValuesOfTheirOwnHaveNoLayout() {
        for (var type :
                List.<Type>of(BuiltinType.ERROR, NullType.NULL, new JavaPrimitiveType(JavaPrimitiveKind.DOUBLE))) {
            assertThatThrownBy(() -> layouts.layoutOf(type))
                    .as(type.displayName())
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void aStructFlattensItsFieldsAndNestedStructsInDeclarationOrder() {
        var vec2 = struct("vec2", field("x", BuiltinType.F32), field("y", BuiltinType.F32));
        var body = struct(
                "Body",
                field("name", BuiltinType.STRING),
                field("position", vec2),
                field("alive", BuiltinType.BOOL),
                field("rider", NULLABLE_HERO));

        var layout = layouts.layoutOf(body);

        assertThat(layout.type()).isEqualTo(body);
        assertThat(layout.scalars())
                .containsExactly(
                        new Scalar("name", ScalarKind.REFERENCE, CD_String, BuiltinType.STRING),
                        new Scalar("position$x", ScalarKind.FLOAT, CD_float, BuiltinType.F32),
                        new Scalar("position$y", ScalarKind.FLOAT, CD_float, BuiltinType.F32),
                        new Scalar("alive", ScalarKind.INT, CD_boolean, BuiltinType.BOOL),
                        new Scalar("rider", ScalarKind.REFERENCE, HERO_CLASS, NULLABLE_HERO));
        assertThat(layout.variants()).isEmpty();
        assertThat(layout.scalarCount()).isEqualTo(5);
        assertThat(layout.kindCount(ScalarKind.FLOAT)).isEqualTo(2);
        assertThat(layout.kindCount(ScalarKind.REFERENCE)).isEqualTo(2);
        assertThat(layout.kindCount(ScalarKind.INT)).isEqualTo(1);
    }

    /// The example of design 7.1: `enum Outcome { Hit { damage: i32, critical: bool }, Heal(i32), Miss,
    /// Taunt(Monster) }`, with `Villain` as the monster.
    @Test
    void aSumTypeHasATagThenItsVariantsOverPools() {
        var layout = layouts.layoutOf(outcome());

        assertThat(layout.scalars())
                .containsExactly(
                        tag(),
                        new Scalar("int0", ScalarKind.INT, CD_int, BuiltinType.I32),
                        new Scalar("int1", ScalarKind.INT, CD_int, BuiltinType.I32),
                        new Scalar("ref0", ScalarKind.REFERENCE, VILLAIN_CLASS, NULLABLE_VILLAIN));
        assertThat(layout.variants())
                .containsExactly(
                        new VariantLayout("Hit", 0, List.of(1, 2)),
                        new VariantLayout("Heal", 1, List.of(1)),
                        new VariantLayout("Miss", 2, List.of()),
                        new VariantLayout("Taunt", 3, List.of(3)));
    }

    @Test
    void referenceSlotsAreSharedByClassOnly() {
        var target = sum(
                "Target",
                variant("Ally", HERO_TYPE),
                variant("Pair", HERO_TYPE, VILLAIN_TYPE),
                variant("Label", BuiltinType.STRING),
                variant("Rescue", NULLABLE_HERO, HERO_TYPE));

        var layout = layouts.layoutOf(target);

        assertThat(layout.scalars())
                .containsExactly(
                        tag(),
                        new Scalar("ref0", ScalarKind.REFERENCE, HERO_CLASS, NULLABLE_HERO),
                        new Scalar("ref1", ScalarKind.REFERENCE, HERO_CLASS, NULLABLE_HERO),
                        new Scalar("ref2", ScalarKind.REFERENCE, VILLAIN_CLASS, NULLABLE_VILLAIN),
                        new Scalar("ref3", ScalarKind.REFERENCE, CD_String, NULLABLE_STRING));
        assertThat(layout.variants())
                .extracting(VariantLayout::slots)
                .containsExactly(List.of(1), List.of(1, 3), List.of(4), List.of(1, 2));
    }

    @Test
    void poolsComeInKindOrderWhateverTheOrderOfTheFields() {
        var mixed = sum(
                "Mixed",
                variant("First", HERO_TYPE, BuiltinType.F32, BuiltinType.I32),
                variant("Second", BuiltinType.STRING, BuiltinType.F32, BuiltinType.F32));

        var layout = layouts.layoutOf(mixed);

        assertThat(layout.scalars())
                .extracting(Scalar::path)
                .containsExactly("tag", "int0", "float0", "float1", "ref0", "ref1");
        assertThat(layout.scalars().get(4).type()).isEqualTo(NULLABLE_HERO);
        assertThat(layout.scalars().get(5).type()).isEqualTo(NULLABLE_STRING);
        assertThat(layout.variants())
                .extracting(VariantLayout::slots)
                .containsExactly(List.of(4, 2, 1), List.of(5, 2, 3));
    }

    @Test
    void anOptionIsSomeThenNone() {
        var ofI32 = layouts.layoutOf(new OptionType(BuiltinType.I32));
        var ofHero = layouts.layoutOf(new OptionType(HERO_TYPE));
        var ofUnit = layouts.layoutOf(new OptionType(BuiltinType.UNIT));

        assertThat(ofI32.scalars()).containsExactly(tag(), new Scalar("int0", ScalarKind.INT, CD_int, BuiltinType.I32));
        assertThat(ofI32.variants())
                .containsExactly(new VariantLayout("Some", 0, List.of(1)), new VariantLayout("None", 1, List.of()));
        assertThat(ofHero.scalars())
                .containsExactly(tag(), new Scalar("ref0", ScalarKind.REFERENCE, HERO_CLASS, NULLABLE_HERO));
        assertThat(ofUnit.scalars()).containsExactly(tag());
        assertThat(ofUnit.variants())
                .containsExactly(new VariantLayout("Some", 0, List.of()), new VariantLayout("None", 1, List.of()));
    }

    @Test
    void aResultIsOkThenErr() {
        var ofStrings = layouts.layoutOf(new ResultType(BuiltinType.STRING, BuiltinType.STRING));
        var ofUnit = layouts.layoutOf(new ResultType(BuiltinType.UNIT, BuiltinType.STRING));
        var stringSlot = new Scalar("ref0", ScalarKind.REFERENCE, CD_String, NULLABLE_STRING);

        assertThat(ofStrings.scalars()).containsExactly(tag(), stringSlot);
        assertThat(ofStrings.variants())
                .containsExactly(new VariantLayout("Ok", 0, List.of(1)), new VariantLayout("Err", 1, List.of(1)));
        assertThat(ofUnit.scalars()).containsExactly(tag(), stringSlot);
        assertThat(ofUnit.variants())
                .containsExactly(new VariantLayout("Ok", 0, List.of()), new VariantLayout("Err", 1, List.of(1)));
    }

    @Test
    void aSumTypeInAVariantPutsItsTagInTheIntPool() {
        var layout = layouts.layoutOf(new OptionType(outcome()));

        assertThat(layout.scalars()).extracting(Scalar::path).containsExactly("tag", "int0", "int1", "int2", "ref0");
        assertThat(layout.variants().getFirst().slots()).containsExactly(1, 2, 3, 4);
    }

    @Test
    void aSumTypeInAStructKeepsItsSlotNamesUnderTheFieldsPath() {
        var fighter = struct("Fighter", field("name", BuiltinType.STRING), field("o", outcome()));
        var party = struct("Party", field("hero", fighter), field("size", BuiltinType.I32));

        var layout = layouts.layoutOf(party);

        assertThat(layout.scalars())
                .extracting(Scalar::path)
                .containsExactly("hero$name", "hero$o$tag", "hero$o$int0", "hero$o$int1", "hero$o$ref0", "size");
        assertThat(layout.scalars().get(1))
                .isEqualTo(new Scalar("hero$o$tag", ScalarKind.INT, CD_int, BuiltinType.I32));
        assertThat(layout.variants()).isEmpty();
    }

    @Test
    void layoutsAreComputedOncePerInstance() {
        var type = new OptionType(outcome());

        assertThat(layouts.layoutOf(type)).isSameAs(layouts.layoutOf(type));
    }

    @Test
    void twoInstancesComputeEqualLayouts() {
        var fighter = struct("Fighter", field("name", BuiltinType.STRING), field("o", outcome()));
        var type = new ResultType(fighter, new OptionType(fighter));

        var first = new Layouts().layoutOf(type);
        var second = new Layouts().layoutOf(type);

        assertThat(first).isEqualTo(second);
        assertThat(first.scalarCount()).isEqualTo(7);
    }

    @Test
    void aStructIsRecordedWithTheSlotsOfEachField() {
        var vec2 = struct("vec2", field("x", BuiltinType.F32), field("y", BuiltinType.F32));
        var body = struct(
                "Body", field("name", BuiltinType.STRING), field("position", vec2), field("alive", BuiltinType.BOOL));

        var description = LayoutDescription.of(body, layouts);

        assertThat(description)
                .isEqualTo(new LayoutDescription(
                        "Body",
                        List.of(
                                new FieldDescription("name", List.of(0)),
                                new FieldDescription("position", List.of(1, 2)),
                                new FieldDescription("alive", List.of(3))),
                        List.of()));
    }

    /// The example of design 7.1: each variant's fields take their pool slots.
    @Test
    void aSumTypeIsRecordedWithTheTagAndTheSlotsOfEachVariantsFields() {
        var description = LayoutDescription.of(outcome(), layouts);

        assertThat(description.typeName()).isEqualTo("Outcome");
        assertThat(description.fields()).isEmpty();
        assertThat(description.variants())
                .containsExactly(
                        new VariantDescription(
                                "Hit",
                                0,
                                List.of(
                                        new FieldDescription("damage", List.of(1)),
                                        new FieldDescription("critical", List.of(2)))),
                        new VariantDescription("Heal", 1, List.of(new FieldDescription("0", List.of(1)))),
                        new VariantDescription("Miss", 2, List.of()),
                        new VariantDescription("Taunt", 3, List.of(new FieldDescription("0", List.of(3)))));
    }

    /// The compilation result records the layout of each type the module declares, in declaration order, and names
    /// the cell of each scalar of a module variable after its path (design 7.1, 7.6).
    @Test
    void aCompilationRecordsTheLayoutsOfItsTypesAndTheCellsOfItsVariables() {
        var text = """
                struct Vec { x: f32, y: f32 }
                struct Player { position: Vec, hp: i32 }
                var player = Player { position: Vec { x: 0.0, y: 0.0 }, hp: 1 };
                """;

        var result = Compiler.compile(Source.of("game.script", text), "game", GlobalScope.EMPTY);

        assertThat(result.layouts()).extracting(LayoutDescription::typeName).containsExactly("Vec", "Player");
        assertThat(result.layouts().getLast().fields())
                .containsExactly(
                        new FieldDescription("position", List.of(0, 1)), new FieldDescription("hp", List.of(2)));
        assertThat(result.linkage())
                .containsSubsequence(
                        new LinkageRequest.ModuleVariable("player$position$x", BuiltinType.F32),
                        new LinkageRequest.ModuleVariable("player$position$y", BuiltinType.F32),
                        new LinkageRequest.ModuleVariable("player$hp", BuiltinType.I32));
    }

    /// The example of design 7.1, parsed, with a `string` as the monster: the tag, then the `int` pool, then the
    /// reference pool, each variant's fields at their pool slots.
    @Test
    void aCompilationRecordsTheLayoutsOfItsSumTypesAsDesign71Tabulates() {
        var text = """
                enum Outcome { Hit { damage: i32, critical: bool }, Heal(i32), Miss, Taunt(string) }
                struct Turn { outcome: Outcome, round: i32 }
                """;

        var result = Compiler.compile(Source.of("game.script", text), "game", GlobalScope.EMPTY);

        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.layouts()).extracting(LayoutDescription::typeName).containsExactly("Outcome", "Turn");
        assertThat(result.layouts().getFirst().variants())
                .containsExactly(
                        new VariantDescription(
                                "Hit",
                                0,
                                List.of(
                                        new FieldDescription("damage", List.of(1)),
                                        new FieldDescription("critical", List.of(2)))),
                        new VariantDescription("Heal", 1, List.of(new FieldDescription("0", List.of(1)))),
                        new VariantDescription("Miss", 2, List.of()),
                        new VariantDescription("Taunt", 3, List.of(new FieldDescription("0", List.of(3)))));
        assertThat(result.layouts().getLast().fields())
                .containsExactly(
                        new FieldDescription("outcome", List.of(0, 1, 2, 3)),
                        new FieldDescription("round", List.of(4)));
    }

    @Test
    void theSlotsOfAVariantsFieldFollowItsEarlierFieldsScalars() {
        var line = struct("Line", field("from", BuiltinType.F32), field("to", BuiltinType.F32));
        var symbol = new SumTypeSymbol("Shape", ORIGIN, SPAN);
        symbol.defineVariants(List.of(
                new VariantSymbol("Dot", 0, VariantForm.POSITIONAL, List.of(field("0", BuiltinType.F32)), SPAN),
                new VariantSymbol(
                        "Segment",
                        1,
                        VariantForm.POSITIONAL,
                        List.of(field("0", line), field("1", BuiltinType.STRING), field("2", BuiltinType.F32)),
                        SPAN)));
        var shape = new SumType(symbol);

        assertThat(layouts.fieldSlots(shape, 1, 0)).containsExactly(1, 2);
        assertThat(layouts.fieldSlots(shape, 1, 1)).containsExactly(4);
        assertThat(layouts.fieldSlots(shape, 1, 2)).containsExactly(3);
        assertThat(layouts.fieldSlots(shape, 0, 0)).containsExactly(1);
    }

    @Test
    void onlyDeclaredTypesAreRecorded() {
        assertThatThrownBy(() -> LayoutDescription.of(BuiltinType.I32, layouts))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /// A shape names a module's type with its module, whichever module builds it (milestone 6 design 6.6 note
    /// (a)): the declaring module and an importer build the same descriptor, though their diagnostics name the
    /// type differently.
    @Test
    void aShapeNamesAModulesTypeWithItsModuleInEveryModule() {
        var bag = struct("Bag", field("count", BuiltinType.I32));

        var inDeclaringModule = CompilingModule.compile(
                "test", () -> ColumnLayout.of(bag, layouts).descriptor());
        var inImporter = CompilingModule.compile(
                "game", () -> ColumnLayout.of(bag, layouts).descriptor());
        var diagnosticName = CompilingModule.compile("test", bag::displayName);

        assertThat(inDeclaringModule).isEqualTo("I/{count:0}/test.Bag").isEqualTo(inImporter);
        assertThat(diagnosticName).isEqualTo("Bag");
    }

    /// A collection of a struct has a column per scalar, a `bool` in a `bool` column, numbered within its kind
    /// (milestone 5 design 4.2); its descriptor names the fields' columns.
    @Test
    void aStructsColumnsAreItsScalarsNumberedByKind() {
        var vec2 = struct("vec2", field("x", BuiltinType.F32), field("y", BuiltinType.F32));
        var body = struct(
                "Body",
                field("name", BuiltinType.STRING),
                field("position", vec2),
                field("alive", BuiltinType.BOOL),
                field("hp", BuiltinType.I32),
                field("rider", NULLABLE_HERO));

        var columns = ColumnLayout.of(body, layouts);

        assertThat(columns.columns())
                .containsExactly(
                        new ColumnLayout.Column(ColumnKind.REFERENCE, 0, null),
                        new ColumnLayout.Column(ColumnKind.FLOAT, 0, null),
                        new ColumnLayout.Column(ColumnKind.FLOAT, 1, null),
                        new ColumnLayout.Column(ColumnKind.BOOL, 0, null),
                        new ColumnLayout.Column(ColumnKind.INT, 0, null),
                        new ColumnLayout.Column(ColumnKind.REFERENCE, 1, null));
        assertThat(columns.count(ColumnKind.REFERENCE)).isEqualTo(2);
        assertThat(columns.count(ColumnKind.TAG)).isZero();
        assertThat(columns.descriptor()).isEqualTo("RFFZIR/{name:0;position:1,2;alive:3;hp:4;rider:5}/test.Body");
    }

    /// A sum type's tag has a tag column, and its pool slots a column of their kind: a `bool` in an `int` pool slot
    /// stays an `int` column.
    @Test
    void aSumTypesColumnsAreItsTagThenItsPools() {
        var columns = ColumnLayout.of(outcome(), layouts);

        assertThat(columns.columns())
                .extracting(ColumnLayout.Column::kind)
                .containsExactly(ColumnKind.TAG, ColumnKind.INT, ColumnKind.INT, ColumnKind.REFERENCE);
        assertThat(columns.descriptor())
                .isEqualTo("TIIR/[Hit#0{damage:1;critical:2}|Heal#1{0:1}|Miss#2{}|Taunt#3{0:3}]/test.Outcome");
        assertThat(ColumnLayout.of(new OptionType(BuiltinType.F32), layouts).descriptor())
                .isEqualTo("TF/[Some#0{0:1}|None#1{}]/Option<f32>");
    }

    @Test
    void aScalarOrVectorElementHasItsColumnsAndAnEmptyOrFlatLayout() {
        assertThat(ColumnLayout.of(BuiltinType.I32, layouts).descriptor()).isEqualTo("I//i32");
        assertThat(ColumnLayout.of(BuiltinType.BOOL, layouts).descriptor()).isEqualTo("Z//bool");
        assertThat(ColumnLayout.of(BuiltinType.STRING, layouts).descriptor()).isEqualTo("R//string");
        assertThat(ColumnLayout.of(new StructType(BuiltinStructs.VEC3), layouts).descriptor())
                .isEqualTo("FFF/{x:0;y:1;z:2}/vec3");
    }

    /// A map's entries have the key's columns, then the value's, numbered within their kinds across both, and the
    /// descriptor separates the two with a `:`.
    @Test
    void aMapsEntriesHaveTheKeysColumnsThenTheValues() {
        var columns = ColumnLayout.ofMap(new MapType(BuiltinType.STRING, new ListType(BuiltinType.STRING)), layouts);

        assertThat(columns.descriptor()).isEqualTo("R:C/=/string, List<string>");
        assertThat(columns.keyLayout().columns())
                .containsExactly(new ColumnLayout.Column(ColumnKind.REFERENCE, 0, null));
        assertThat(columns.valueLayout().columns())
                .containsExactly(new ColumnLayout.Column(ColumnKind.REFERENCE, 1, CountedClass.COLUMN_STORAGE));
        assertThat(ColumnLayout.ofMap(
                                new MapType(BuiltinType.I32, new MapType(BuiltinType.I32, BuiltinType.F32)), layouts)
                        .descriptor())
                .isEqualTo("I:M/=/i32, Map<i32, f32>");
    }

    /// The descriptor reads back as the shape the runtime allocates; a column of collections is a reference column
    /// whose code is the class of its storages.
    @Test
    void aDescriptorRoundTripsThroughTheRuntimesShape() {
        var columns = new ColumnLayout(
                List.of(
                        new ColumnLayout.Column(ColumnKind.TAG, 0, null),
                        new ColumnLayout.Column(ColumnKind.REFERENCE, 0, CountedClass.COLUMN_STORAGE),
                        new ColumnLayout.Column(ColumnKind.BOOL, 0, null),
                        new ColumnLayout.Column(ColumnKind.REFERENCE, 1, null),
                        new ColumnLayout.Column(ColumnKind.FLOAT, 0, null),
                        new ColumnLayout.Column(ColumnKind.INT, 0, null)),
                ColumnLayout.NO_KEY,
                "{a:0}",
                "Mixed");

        var shape = new ColumnShape(columns.descriptor());

        assertThat(columns.descriptor()).isEqualTo("TCZRFI/{a:0}/Mixed");
        assertThat(shape.tagColumns()).isOne();
        assertThat(shape.boolColumns()).isOne();
        assertThat(shape.intColumns()).isOne();
        assertThat(shape.floatColumns()).isOne();
        assertThat(shape.referenceColumns()).isEqualTo(2);
        assertThat(shape.countedColumnCount()).isOne();
        assertThat(shape.countedColumn(0)).isZero();
        assertThat(shape.displayName()).isEqualTo("Mixed");
    }

    /// An array or a list is one reference scalar, a `ColumnStorage`, whatever it holds (milestone 5 design 2.2),
    /// so a struct may hold a list of itself.
    @Test
    void aCollectionIsOneStorageScalarWhateverItHolds() {
        var node = new StructSymbol("Node", ORIGIN, SPAN);
        var nodeType = new StructType(node);
        var children = new ListType(nodeType);
        node.defineFields(List.of(field("value", BuiltinType.I32), field("children", children)));
        var nested = new ArrayType(new ListType(new OptionType(BuiltinType.STRING)));

        assertThat(layouts.layoutOf(children).scalars())
                .containsExactly(new Scalar("", ScalarKind.REFERENCE, COLUMN_STORAGE_CLASS, children));
        assertThat(layouts.layoutOf(nested).scalars())
                .containsExactly(new Scalar("", ScalarKind.REFERENCE, COLUMN_STORAGE_CLASS, nested));
        assertThat(layouts.layoutOf(nodeType).scalars())
                .containsExactly(
                        new Scalar("value", ScalarKind.INT, CD_int, BuiltinType.I32),
                        new Scalar("children", ScalarKind.REFERENCE, COLUMN_STORAGE_CLASS, children));
    }

    /// Collections in variants share one reference pool, of the storage class, whose slots keep the first
    /// collection type met: a storage is never `null` but in the variants that do not use the slot.
    @Test
    void collectionsInVariantsShareThePoolOfTheStorageClass() {
        var squad = sum(
                "Squad",
                variant("Empty"),
                variant("Members", new ListType(BuiltinType.I32)),
                variant("Ranks", new ArrayType(BuiltinType.STRING), new ListType(HERO_TYPE)));

        var layout = layouts.layoutOf(squad);

        assertThat(layout.scalars())
                .containsExactly(
                        tag(),
                        new Scalar("ref0", ScalarKind.REFERENCE, COLUMN_STORAGE_CLASS, new ListType(BuiltinType.I32)),
                        new Scalar("ref1", ScalarKind.REFERENCE, COLUMN_STORAGE_CLASS, new ListType(BuiltinType.I32)));
        assertThat(layout.variants())
                .extracting(VariantLayout::slots)
                .containsExactly(List.of(), List.of(1), List.of(1, 2));
    }

    /// A column whose values are collections, a field's or a pool slot's, is flagged with the class of its storages.
    @Test
    void aColumnOfCollectionsIsFlaggedWithItsStorageClass() {
        var bag = struct("Bag", field("count", BuiltinType.I32), field("items", new ListType(BuiltinType.I32)));
        var holder = new OptionType(new ArrayType(BuiltinType.F32));

        assertThat(ColumnLayout.of(bag, layouts).columns())
                .containsExactly(
                        new ColumnLayout.Column(ColumnKind.INT, 0, null),
                        new ColumnLayout.Column(ColumnKind.REFERENCE, 0, CountedClass.COLUMN_STORAGE));
        assertThat(ColumnLayout.of(bag, layouts).descriptor()).isEqualTo("IC/{count:0;items:1}/test.Bag");
        assertThat(ColumnLayout.of(holder, layouts).descriptor())
                .isEqualTo("TC/[Some#0{0:1}|None#1{}]/Option<Array<f32>>");
        assertThat(ColumnLayout.of(new ListType(BuiltinType.I32), layouts).descriptor())
                .isEqualTo("C//List<i32>");
        assertThat(ColumnLayout.of(BuiltinType.STRING, layouts).columns())
                .containsExactly(new ColumnLayout.Column(ColumnKind.REFERENCE, 0, null));
    }

    /// A function type is one counted reference scalar of class `FunctionValue` (milestone 6 design 2.4), whose
    /// column is flagged with that class, in a field, a pool slot and as an element.
    @Test
    void aFunctionIsOneCountedReferenceScalarAndColumn() {
        var function = new FunctionType(List.of(BuiltinType.I32), BuiltinType.I32);
        var hook = struct("Hook", field("count", BuiltinType.I32), field("call", function));

        assertThat(layouts.layoutOf(function).scalars())
                .containsExactly(new Scalar("", ScalarKind.REFERENCE, FUNCTION_VALUE_CLASS, function));
        assertThat(layouts.holdsCounted(hook)).isTrue();
        assertThat(ColumnLayout.of(hook, layouts).columns())
                .containsExactly(
                        new ColumnLayout.Column(ColumnKind.INT, 0, null),
                        new ColumnLayout.Column(ColumnKind.REFERENCE, 0, CountedClass.FUNCTION_VALUE));
        assertThat(ColumnLayout.of(hook, layouts).descriptor()).isEqualTo("IV/{count:0;call:1}/test.Hook");
        assertThat(ColumnLayout.of(new OptionType(function), layouts).descriptor())
                .isEqualTo("TV/[Some#0{0:1}|None#1{}]/Option<fn(i32) -> i32>");
        assertThat(ColumnLayout.of(function, layouts).descriptor()).isEqualTo("V//fn(i32) -> i32");
    }

    private static SumType outcome() {
        var symbol = new SumTypeSymbol("Outcome", ORIGIN, SPAN);
        symbol.defineVariants(List.of(
                new VariantSymbol(
                        "Hit",
                        0,
                        VariantForm.NAMED,
                        List.of(field("damage", BuiltinType.I32), field("critical", BuiltinType.BOOL)),
                        SPAN),
                new VariantSymbol("Heal", 1, VariantForm.POSITIONAL, List.of(field("0", BuiltinType.I32)), SPAN),
                new VariantSymbol("Miss", 2, VariantForm.UNIT, List.of(), SPAN),
                new VariantSymbol("Taunt", 3, VariantForm.POSITIONAL, List.of(field("0", VILLAIN_TYPE)), SPAN)));
        return new SumType(symbol);
    }

    private static Scalar tag() {
        return new Scalar("tag", ScalarKind.INT, CD_int, BuiltinType.I32);
    }

    private static StructType struct(String name, FieldSymbol... fields) {
        var symbol = new StructSymbol(name, ORIGIN, SPAN);
        symbol.defineFields(List.of(fields));
        return new StructType(symbol);
    }

    private static FieldSymbol field(String name, Type type) {
        return new FieldSymbol(name, type, SPAN);
    }

    /// A positional variant with fields of `types`; its tag is set by [#sum(String, VariantShape...)].
    private static VariantShape variant(String name, Type... types) {
        return new VariantShape(name, List.of(types));
    }

    private static SumType sum(String name, VariantShape... variants) {
        var symbol = new SumTypeSymbol(name, ORIGIN, SPAN);
        var symbols = new ArrayList<VariantSymbol>();
        for (var variant : variants) {
            var fields = new ArrayList<FieldSymbol>();
            for (var type : variant.types()) {
                fields.add(field(String.valueOf(fields.size()), type));
            }
            symbols.add(new VariantSymbol(variant.name(), symbols.size(), VariantForm.POSITIONAL, fields, SPAN));
        }
        symbol.defineVariants(symbols);
        return new SumType(symbol);
    }

    private static ClassDesc describe(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }

    private record VariantShape(String name, List<Type> types) {}
}
