package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.java.StructRecord;
import be.imgn.script.internal.java.StructRecords;
import be.imgn.script.internal.semantics.BuiltinStructs;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.RecordAttribute;
import java.lang.classfile.attribute.RecordComponentInfo;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Records declared and mapped as structs on an engine (milestone 4 design 8.1): the checks `build()` makes, each
/// failing with the record and the reason, the primary records, and the engine structs that scripts use. Public, so
/// that the records nested in it can be declared.
public class RecordMappingTest {

    /// The end of the message that refuses a type when the engine builder has no lookup (design 5.15).
    private static final String NO_LOOKUP =
            ", and the engine builder has no lookup that could open it to scripts (Engine.Builder.lookup)";

    /// Exported functions of [#bridgeEngine()]'s structs, each called through its host bridge.
    private static final String BRIDGED = """
            export fn moved(p: Placement, by: vec3) -> Placement {
                return Placement { label: "${p.label}+", at: p.at + by, owner: p.owner, target: Some(by) };
            }
            export fn sum(v: vec3) -> f32 { return v.x + v.y + v.z; }
            export fn origin() -> vec3 { return vec3(0.0, 0.0, 0.0); }
            export fn show(p: Placement) { print(p.label); }
            """;

    private final List<String> printed = new ArrayList<>();

    /// Creates the test; public, as the class is.
    public RecordMappingTest() {}

    @Test
    void aDeclaredStructIsATypeOfEveryModule() {
        var engine = Engine.builder()
                .declareClass(Owner.class)
                .declareStruct(Stats.class)
                .declareStruct(Placement.class, "Spot")
                .mapRecord(Position.class, "vec3")
                .build();
        var vm = engine.newVm(printed::add);

        vm.load(Source.of("first.script", "print(Stats { hp: 1, mana: 2 }.mana);"));
        vm.load(Source.of("second.script", """
                let spot = Spot { label: "gate", at: vec3(1.0, 2.0, 3.0), owner: null, target: None };
                print(spot.at.y);
                """));

        assertThat(printed).containsExactly("2", "2.0");
    }

    /// Records that Java methods return and Java fields hold are struct values in scripts (milestone 4 design 8.2):
    /// nested records, and nullable ones as `Option`s.
    @Test
    void recordsFromJavaAreStructValues() {
        var engine = Engine.builder()
                .declareClass(Owner.class)
                .declareClass(Surveyor.class)
                .declareStruct(Placement.class)
                .mapRecord(Position.class, "vec3")
                .build();
        var vm = engine.newVm(printed::add);

        vm.load(Source.of("records.script", """
                let surveyor = new Surveyor();
                print(surveyor.here());
                let placement = surveyor.placement();
                print("${placement.label} ${placement.at.z} ${placement.owner == null}");
                fn describe(found: Option<vec3>) -> string {
                    return match found { Some(p) => "${p}", None => "none" };
                }
                print(describe(placement.target));
                print(describe(surveyor.maybe(true)));
                print(describe(surveyor.maybe(false)));
                print(describe(Surveyor.NOWHERE));
                """));

        assertThat(printed)
                .containsExactly(
                        "vec3(1.0, 2.0, 3.0)",
                        "gate 3.0 true",
                        "vec3(0.0, 1.0, 0.0)",
                        "vec3(4.0, 5.0, 6.0)",
                        "none",
                        "none");
    }

    /// Struct values that scripts pass to Java methods and constructors arrive as records (milestone 4 design 8.2):
    /// nested records, and for nullable records, `None` as `null` and `Some` or a plain struct as a record.
    @Test
    void structValuesGoToJavaAsRecords() {
        var engine = Engine.builder()
                .declareClass(Owner.class)
                .declareClass(Surveyor.class)
                .declareStruct(Placement.class)
                .mapRecord(Position.class, "vec3")
                .build();
        var vm = engine.newVm(printed::add);

        vm.load(Source.of("records.script", """
                let surveyor = new Surveyor(vec3(1.0, 2.0, 3.0));
                print(surveyor.describe());
                let gate = vec3(4.0, 5.0, 6.0);
                surveyor.place(Placement { label: "gate", at: gate, owner: new Owner(), target: None });
                print(surveyor.describe());
                let heading = Some(vec3(7.0, 8.0, 9.0));
                surveyor.place(Placement { label: "tower", at: vec3(0.0, 0.0, 0.0), owner: null, target: heading });
                print(surveyor.describe());
                surveyor.aim(vec3(1.0, 1.0, 1.0));
                print(surveyor.describe());
                surveyor.aim(None);
                print(surveyor.describe());
                """));

        assertThat(printed)
                .containsExactly(
                        "(1.0, 2.0, 3.0) -> null",
                        "(4.0, 5.0, 6.0) -> null, owned",
                        "(0.0, 0.0, 0.0) -> (7.0, 8.0, 9.0)",
                        "(0.0, 0.0, 0.0) -> (1.0, 1.0, 1.0)",
                        "(0.0, 0.0, 0.0) -> null");
    }

    /// The host calls exported functions taking and returning structs through their host bridges, with the
    /// primary records of the structs (milestone 4 design 8.3): nested and nullable records included, through
    /// typed entry points and boxed calls.
    @Test
    void theHostPassesAndReceivesPrimaryRecords() {
        var vm = bridgeEngine().newVm(printed::add);
        vm.load(Source.of("game.script", BRIDGED));
        var owner = new Owner();
        var gate = new Placement("gate", new Position(1, 2, 3), owner, null);

        var moved = vm.function("game", "moved", Move.class).move(gate, new Position(1, 1, 1));
        var boxedMoved = vm.call("game", "moved", gate, new Position(2, 2, 2));
        var sum = vm.function("game", "sum", Sum.class).sum(new Position(1, 2, 3));
        var origin = vm.call("game", "origin");
        var shown = vm.call("game", "show", gate);

        assertThat(moved).isEqualTo(new Placement("gate+", new Position(2, 3, 4), owner, new Position(1, 1, 1)));
        assertThat(boxedMoved).isEqualTo(new Placement("gate+", new Position(3, 4, 5), owner, new Position(2, 2, 2)));
        assertThat(sum).isEqualTo(6f);
        assertThat(origin).isEqualTo(new Position(0, 0, 0));
        assertThat(shown).isNull();
        assertThat(printed).containsExactly("gate");
    }

    /// Only the primary record passes for a struct (milestone 4 design 8.3): another record mapped to the same
    /// struct is rejected by `vm.function`, naming the parameter or the result and the primary record, and by
    /// `vm.call`, naming the argument and the primary record; `null` is rejected naming the argument.
    @Test
    void anotherRecordOfTheStructIsRejected() {
        var vm = bridgeEngine().newVm(printed::add);
        vm.load(Source.of("game.script", BRIDGED));
        var signature = "fn(vec3 (" + Position.class.getName() + ")) -> f32";

        assertThatThrownBy(() -> vm.function("game", "sum", OtherSum.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot call function 'sum' of module 'game' through "
                        + OtherSum.class.getName() + ": parameter 1 ('v') of type 'vec3' must be its primary record "
                        + Position.class.getName() + ", not " + OtherPosition.class.getName());
        assertThatThrownBy(() -> vm.function("game", "origin", OtherOrigin.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageEndingWith(": the result of type 'vec3' must be its primary record "
                        + Position.class.getName() + ", not " + OtherPosition.class.getName());
        assertThatThrownBy(() -> vm.call("game", "sum", new OtherPosition(1, 2, 3)))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("argument 1 of function 'sum' must be an instance of " + Position.class.getName()
                        + " for type 'vec3', not an " + OtherPosition.class.getName());
        assertThatThrownBy(() -> vm.call("game", "sum", (Object) null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("argument 1");
        assertThatThrownBy(() -> vm.call("game", "sum"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("function 'sum' of module 'game', " + signature + ", takes 1 argument, not 0");
    }

    /// An exported function whose signature has a sum type, an `Option`, a `Result`, a struct of the module or a
    /// struct no record is mapped to has no bridge. The host calls it through conversions when its types can cross,
    /// an enum without fields or an `Option` of a struct with a record (design 5.19); otherwise it cannot call it,
    /// and both ways name the first such type (milestone 4 design 8.3).
    @Test
    void aFunctionWithACompoundTypeWithoutARecordIsConvertedOrRefused() {
        var vm = bridgeEngine().newVm(printed::add);
        vm.load(Source.of("game.script", """
                export enum Outcome { Hit, Miss }
                export struct Local { a: i32 }
                export fn outcome(at: vec3, o: Outcome) -> i32 { if o == Outcome.Hit { return 1; } return 0; }
                export fn option(at: Option<vec3>) -> i32 { if at == None { return 0; } return 1; }
                export fn result(at: vec3) -> Result<i32, string> { return Ok(1); }
                export fn local(l: Local) -> vec3 { return vec3(0.0, 0.0, 0.0); }
                export fn plane(at: vec2) -> f32 { return at.x; }
                """));
        var types = List.of(
                List.of("result", "Result<i32, string>", "cannot cross to the host"),
                List.of("local", "Local", "has no record"),
                List.of("plane", "vec2", "has no record"));

        assertThat(vm.call("game", "outcome", new Position(1, 2, 3), "Hit")).isEqualTo(1);
        assertThat(vm.call("game", "option", Optional.of(new Position(1, 2, 3))))
                .isEqualTo(1);
        assertThat(vm.call("game", "option", Optional.empty())).isEqualTo(0);

        for (var functionTypeAndReason : types) {
            var function = functionTypeAndReason.getFirst();
            var message = "function '" + function + "' cannot be called from the host: its type '"
                    + functionTypeAndReason.get(1) + "' " + functionTypeAndReason.getLast()
                    + "; call it with Vm.console(), or see the VM's state with Vm.inspect()";
            assertThatThrownBy(() -> vm.function("game", function, Runnable.class))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
            assertThatThrownBy(() -> vm.call("game", function))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessage(message);
        }
    }

    /// The components of a record argument are read inside the call: an accessor that throws makes `vm.call` and
    /// `vm.function` trap at the line where the function is declared, before any of its statements runs.
    @Test
    void aRecordArgumentWhoseAccessorThrowsTrapsAtTheFunctionsDeclaration() {
        var vm = Engine.builder().mapRecord(Brittle.class, "vec3").build().newVm(printed::add);
        vm.load(Source.of("game.script", """
                let unused = 0;
                export fn sum(v: vec3) -> f32 {
                    print("ran");
                    return v.x + v.y + v.z;
                }
                """));
        var brittle = new Brittle(1.0f, 2.0f, Brittle.BREAKING_Z);
        var sum = vm.function("game", "sum", BrittleSum.class);

        for (var call : List.<Runnable>of(() -> vm.call("game", "sum", brittle), () -> sum.sum(brittle))) {
            assertThatThrownBy(call::run)
                    .isInstanceOfSatisfying(ScriptTrap.class, trap -> {
                        assertThat(trap.kind()).isEqualTo(TrapKind.JAVA_EXCEPTION);
                        assertThat(trap.scriptStackTrace().getFirst())
                                .isEqualTo(new ScriptStackFrame("game", "game.script", "sum", 2));
                    })
                    .hasCauseExactlyInstanceOf(UnsupportedOperationException.class);
        }
        assertThat(printed).isEmpty();
    }

    /// A typed snippet returns a new instance of the record it states (milestone 4 design 8.3): two records mapped
    /// to one struct are two results of the same text, each of its own class, from a handle or from a snippet the
    /// engine compiled; nested and nullable records are built as for a bridge.
    @Test
    void typedSnippetsReturnTheRecordTheyState() {
        var engine = bridgeEngine();
        var vm = engine.newVm(printed::add);
        var text = "vec3(1.0, 2.0, 3.0) + vec3(1.0, 2.0, 3.0)";

        var position = vm.snippet(text, PositionSnippet.class).get();
        var other = vm.snippet(text, OtherPositionSnippet.class).get();
        var compiled = engine.compileSnippet(text, ScriptType.of(Position.class), vm.definitions());
        var otherCompiled = engine.compileSnippet(text, ScriptType.of(OtherPosition.class), vm.definitions());
        var placement = vm.snippet(
                        "Placement { label: \"gate\", at: vec3(1.0, 2.0, 3.0), owner: null, target: Some(vec3(0.0, 1.0,"
                                + " 0.0)) }",
                        PlacementSnippet.class)
                .get();

        assertThat(position).isEqualTo(new Position(2, 4, 6));
        assertThat(other).isEqualTo(new OtherPosition(2, 4, 6));
        assertThat(compiled.resultType()).contains(ScriptType.of(Position.class));
        assertThat(otherCompiled.resultType()).contains(ScriptType.of(OtherPosition.class));
        assertThat(vm.snippet(compiled, PositionSnippet.class).get()).isEqualTo(new Position(2, 4, 6));
        assertThat(vm.snippet(otherCompiled, OtherPositionSnippet.class).get()).isEqualTo(new OtherPosition(2, 4, 6));
        assertThatThrownBy(() -> vm.snippet(compiled, OtherPositionSnippet.class))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the snippet was compiled for the result type '" + Position.class.getName()
                        + "', but the method of " + OtherPositionSnippet.class.getName() + " returns '"
                        + OtherPosition.class.getName() + "'");
        assertThat(placement).isEqualTo(new Placement("gate", new Position(1, 2, 3), null, new Position(0, 1, 0)));
    }

    /// An untyped snippet returns a struct with a primary record as that record (milestone 4 design 8.3); any
    /// other compound value is a compile error.
    @Test
    void evaluateReturnsThePrimaryRecordOfAStruct() {
        var vm = bridgeEngine().newVm(printed::add);

        assertThat(vm.evaluate("vec3(1.0, 2.0, 3.0)")).isEqualTo(new Position(1, 2, 3));
        assertThat(vm.evaluate("Placement { label: \"gate\", at: vec3(1.0, 2.0, 3.0), owner: null, target: None }"))
                .isEqualTo(new Placement("gate", new Position(1, 2, 3), null, null));
        assertThatThrownBy(() -> vm.evaluate("vec2(1.0, 2.0)"))
                .isInstanceOfSatisfying(
                        CompilationException.class,
                        exception -> assertThat(exception.diagnostics())
                                .extracting(Diagnostic::message)
                                .containsExactly("a value of type 'vec2' cannot be returned to the host"));
    }

    /// The nullable type of a struct record would be an `Option`, which the host cannot receive: the engine rejects
    /// it where it resolves the token. A record the engine does not know is rejected as an undeclared class is.
    /// Constants cannot hold a struct.
    @Test
    void theNullableTypeOfARecordIsRejectedByTheEngine() {
        var engine = bridgeEngine();
        var vm = engine.newVm(printed::add);
        var nullable = ScriptType.of(Position.class).nullable();
        var message = "the type '" + nullable.name() + "' cannot be used: the record " + Position.class.getName()
                + " stands for the struct 'vec3', and its nullable form would be an Option, which the host cannot "
                + "receive";

        assertThatThrownBy(() -> engine.compileSnippet("vec3(1.0, 2.0, 3.0)", nullable, vm.definitions()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> vm.defineVariable("spawn", nullable, null))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> engine.compileSnippet("1", ScriptType.of(Stats.class), vm.definitions()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("the type '" + Stats.class.getName() + "' cannot be used: its class is not declared on "
                        + "this engine");
        assertThatThrownBy(() -> vm.defineConstant("origin", ScriptType.of(Position.class), new Position(0, 0, 0)))
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theRecordMustPassTheChecksOfADeclaredClass() {
        assertRejected(
                Engine.builder().declareStruct(Hidden.class),
                "cannot declare " + Hidden.class.getName() + ": it is not public" + NO_LOOKUP);
    }

    @Test
    void theClassMustBeARecordClass() {
        assertRejected(
                Engine.builder().declareStruct(Record.class),
                "cannot declare java.lang.Record as a struct: it is not a record class");
    }

    @Test
    void theRecordMustHaveNoTypeParameters() {
        assertRejected(
                Engine.builder().declareStruct(Box.class),
                "cannot declare " + Box.class.getName() + " as a struct: it has type parameters");
    }

    @Test
    void aComponentMustBeOfATypeAStructFieldCanHave() {
        assertRejected(
                Engine.builder().declareStruct(Wide.class),
                "cannot declare " + Wide.class.getName() + " as a struct: its component 'value' is of type double, "
                        + "which is not int, long, float, boolean, String, a declared class, nor a record declared "
                        + "or mapped as a struct");
        assertRejected(
                Engine.builder().declareStruct(Placement.class).mapRecord(Position.class, "vec3"),
                "cannot declare " + Placement.class.getName() + " as a struct: its component 'owner' is of type "
                        + Owner.class.getName() + ", which is not int, long, float, boolean, String, a declared "
                        + "class, nor a record declared or mapped as a struct");
    }

    @Test
    void aComponentOfADeclaredClassOrARecordFollowsItsNullness() {
        var engine = Engine.builder()
                .declareClass(Owner.class)
                .declareStruct(Placement.class)
                .mapRecord(Position.class, "vec3")
                .build();

        var placement = structRecords(engine).of(Placement.class).orElseThrow().struct();

        assertThat(placement.fields())
                .extracting(field -> field.name() + ": " + field.type().displayName())
                .containsExactly("label: string", "at: vec3", "owner: Owner?", "target: Option<vec3>");
    }

    @Test
    void aStructMustNotContainItself() {
        assertRejected(
                Engine.builder().declareStruct(Node.class),
                "cannot declare " + Node.class.getName() + " as a struct: it contains itself through 'next' "
                        + "(Option<Node>)");
        assertRejected(
                Engine.builder().declareStruct(Ping.class).declareStruct(Pong.class),
                "cannot declare " + Ping.class.getName() + " as a struct: it contains itself through 'pong' (Pong), "
                        + "then 'ping' (Option<Ping>)");
    }

    /// A component's name is its field's (milestone 4 design 8.1), so it must be a name a script can write: an
    /// identifier of the language that is not a keyword. A `$` would also make the linkage names of two scalars
    /// collide: `b$c` and the field `c` of `b`.
    @Test
    void aComponentNameMustBeAFieldNameScriptsCanWrite() {
        assertRejected(
                Engine.builder().declareStruct(Keyword.class),
                "cannot declare " + Keyword.class.getName() + " as a struct: its component 'match' is a keyword, "
                        + "so no script could name its field");
        assertRejected(
                Engine.builder().mapRecord(Keyword.class, "vec2"),
                "cannot map " + Keyword.class.getName() + " to 'vec2': its component 'match' is a keyword, so no "
                        + "script could name its field");
    }

    /// A component `b$c` beside a component `b` whose struct has a field `c` would share the cell of `b.c` in a
    /// global variable, so that a script writing `b.c` would write `b$c` too: the record is rejected. Java allows
    /// the name, but the project's naming rules do not, so the record is generated.
    @Test
    void aComponentNameWithADollarIsRejected() throws IllegalAccessException {
        var collision = collisionRecord();

        assertRejected(
                Engine.builder().declareStruct(Inner.class).declareStruct(collision),
                "cannot declare " + collision.getName() + " as a struct: its component 'b$c' is not an "
                        + "identifier of the language, so no script could name its field");
    }

    @Test
    void aStructHasAtMost127Values() {
        assertRejected(
                Engine.builder().declareStruct(Sixteen.class).declareStruct(Big.class),
                "cannot declare " + Big.class.getName() + " as a struct: it has too many values: 128, the limit is "
                        + "127");
    }

    @Test
    void aStructNestsTypesAtMost32LevelsDeep() {
        var builder = Engine.builder();
        for (var level : Levels.class.getClasses()) {
            builder.declareStruct(level.asSubclass(Record.class));
        }

        assertRejected(
                builder,
                "cannot declare " + Levels.L17.class.getName() + " as a struct: it nests types too deeply: 33 "
                        + "levels, the limit is 32");
    }

    @Test
    void aRecordIsDeclaredOnce() {
        var twice = "cannot declare " + Stats.class.getName() + " as a struct: it is declared or mapped more than "
                + "once; a record stands for one struct";
        assertRejected(Engine.builder().declareStruct(Stats.class).declareStruct(Stats.class, "Other"), twice);
        assertRejected(Engine.builder().declareStruct(Stats.class).mapRecord(Stats.class, "Stats"), twice);
        assertRejected(
                Engine.builder().declareClass(Stats.class).declareStruct(Stats.class, "Other"),
                "cannot declare " + Stats.class.getName() + " as a struct: it is declared as a class");
    }

    @Test
    void aMappingNeedsAnExistingStruct() {
        assertRejected(
                Engine.builder().mapRecord(Position.class, "vec5"),
                "cannot map " + Position.class.getName() + " to 'vec5': no built-in struct nor struct declared on "
                        + "the engine is named 'vec5'");
    }

    @Test
    void aMappingNeedsComponentsThatMatchTheFieldsInNameOrderAndType() {
        assertRejected(
                Engine.builder().mapRecord(Position.class, "vec2"),
                "cannot map " + Position.class.getName() + " to 'vec2': its components (x: f32, y: f32, z: f32) do "
                        + "not match the fields of 'vec2' (x: f32, y: f32) in name, order and type");
        assertRejected(
                Engine.builder().mapRecord(Swapped.class, "vec2"),
                "cannot map " + Swapped.class.getName() + " to 'vec2': its components (y: f32, x: f32) do not "
                        + "match the fields of 'vec2' (x: f32, y: f32) in name, order and type");
        assertRejected(
                Engine.builder().declareStruct(Stats.class).mapRecord(FloatStats.class, "Stats"),
                "cannot map " + FloatStats.class.getName() + " to 'Stats': its components (hp: f32, mana: i32) do "
                        + "not match the fields of 'Stats' (hp: i32, mana: i32) in name, order and type");
    }

    @Test
    void theFirstRecordMappedToABuiltInTypeIsItsPrimaryRecord() {
        var engine = Engine.builder()
                .mapRecord(Position.class, "vec3")
                .mapRecord(OtherPosition.class, "vec3")
                .build();

        var records = structRecords(engine).recordsOf(BuiltinStructs.VEC3);

        assertThat(records).extracting(StructRecord::record).containsExactly(Position.class, OtherPosition.class);
        assertThat(structRecords(engine).primaryRecord(BuiltinStructs.VEC3))
                .map(StructRecord::record)
                .contains(Position.class);
    }

    /// The record of `declareStruct` is the primary record of its struct, even after a record mapped to it.
    @Test
    void theRecordOfADeclaredStructIsItsPrimaryRecord() {
        var engine = Engine.builder()
                .mapRecord(OtherStats.class, "Stats")
                .declareStruct(Stats.class)
                .build();
        var records = structRecords(engine);

        var stats = records.of(OtherStats.class).orElseThrow().struct();

        assertThat(records.engineStructs()).containsExactly(stats);
        assertThat(records.recordsOf(stats))
                .extracting(StructRecord::record)
                .containsExactly(Stats.class, OtherStats.class);
    }

    // Passing null on purpose, to check that the public API rejects it.
    @SuppressWarnings("NullAway")
    @Test
    void theArgumentsAreChecked() {
        var builder = Engine.builder().declareClass(Owner.class).defineConstant("Taken", ScriptType.I32, 1);

        assertThatThrownBy(() -> builder.declareStruct(null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("record");
        assertThatThrownBy(() -> builder.declareStruct(Stats.class, null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("scriptName");
        assertThatThrownBy(() -> builder.mapRecord(null, "vec3"))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("record");
        assertThatThrownBy(() -> builder.mapRecord(Position.class, null))
                .isExactlyInstanceOf(NullPointerException.class)
                .hasMessage("structName");
        assertThatThrownBy(() -> builder.declareStruct(Stats.class, "not a name"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not a name");
        assertThatThrownBy(() -> builder.declareStruct(Stats.class, "vec3"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("vec3");
        assertThatThrownBy(() -> builder.declareStruct(Stats.class, "Owner"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare " + Stats.class.getName() + " as 'Owner': a class is declared under that "
                        + "name");
        assertThatThrownBy(() -> builder.declareStruct(Stats.class, "Taken"))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("'Taken' is already defined by this engine builder");
    }

    @Test
    void aStructNameIsNotAvailableToAClassOrAnotherStructOrADefinition() {
        var builder = Engine.builder().declareStruct(Stats.class);

        assertThatThrownBy(() -> builder.declareStruct(OtherStats.class, "Stats"))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare " + OtherStats.class.getName() + " as 'Stats': " + Stats.class.getName()
                        + " is declared as a struct under that name");
        assertThatThrownBy(() -> builder.declareClass(Owner.class, declaration -> declaration.name("Stats")))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage("cannot declare " + Owner.class.getName() + " as 'Stats': " + Stats.class.getName()
                        + " is declared as a struct under that name");
        assertThatThrownBy(() -> builder.defineConstant("Stats.max", ScriptType.I32, 1))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage("cannot define 'Stats.max': 'Stats' is a struct, so it cannot be a namespace");
    }

    /// A builder can build several engines: each has structs of its own.
    @Test
    void aBuilderBuildsEnginesWithStructsOfTheirOwn() {
        var builder = Engine.builder().declareStruct(Stats.class);

        var first = structRecords(builder.build()).engineStructs();
        var second = structRecords(builder.build()).engineStructs();

        assertThat(first).hasSize(1);
        assertThat(second).hasSize(1);
        assertThat(first.getFirst()).isNotSameAs(second.getFirst());
    }

    /// Returns an engine that declares [Placement] and [Owner], and maps [Position], then [OtherPosition], to
    /// `vec3`.
    private static Engine bridgeEngine() {
        return Engine.builder()
                .declareClass(Owner.class)
                .declareStruct(Placement.class)
                .mapRecord(Position.class, "vec3")
                .mapRecord(OtherPosition.class, "vec3")
                .build();
    }

    private static StructRecords structRecords(Engine engine) {
        return ApiAccess.factory()
                .runtimeOf(engine.newVm(_ -> {}))
                .globals()
                .scope()
                .javaClasses()
                .structRecords();
    }

    /// Defines in this package the record `DollarCollision(Inner b, int b$c)`, its methods as simple as the checks
    /// of `build()` need.
    private static Class<? extends Record> collisionRecord() throws IllegalAccessException {
        var record = ClassDesc.of(RecordMappingTest.class.getPackageName() + ".DollarCollision");
        var inner = Inner.class.describeConstable().orElseThrow();
        var recordClass = ClassDesc.of(Record.class.getName());
        var bytes = ClassFile.of()
                .build(
                        record,
                        type -> type.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL)
                                .withSuperclass(recordClass)
                                .with(RecordAttribute.of(
                                        RecordComponentInfo.of("b", inner),
                                        RecordComponentInfo.of("b$c", ConstantDescs.CD_int)))
                                .withField("b", inner, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL)
                                .withField("b$c", ConstantDescs.CD_int, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL)
                                .withMethodBody(
                                        ConstantDescs.INIT_NAME,
                                        MethodTypeDesc.of(ConstantDescs.CD_void, inner, ConstantDescs.CD_int),
                                        ClassFile.ACC_PUBLIC,
                                        code -> code.aload(0)
                                                .invokespecial(
                                                        recordClass, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                                                .aload(0)
                                                .aload(1)
                                                .putfield(record, "b", inner)
                                                .aload(0)
                                                .iload(2)
                                                .putfield(record, "b$c", ConstantDescs.CD_int)
                                                .return_())
                                .withMethodBody(
                                        "b",
                                        MethodTypeDesc.of(inner),
                                        ClassFile.ACC_PUBLIC,
                                        code -> code.aload(0)
                                                .getfield(record, "b", inner)
                                                .areturn())
                                .withMethodBody(
                                        "b$c",
                                        MethodTypeDesc.of(ConstantDescs.CD_int),
                                        ClassFile.ACC_PUBLIC,
                                        code -> code.aload(0)
                                                .getfield(record, "b$c", ConstantDescs.CD_int)
                                                .ireturn())
                                .withMethodBody(
                                        "equals",
                                        MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object),
                                        ClassFile.ACC_PUBLIC,
                                        code -> code.iconst_0().ireturn())
                                .withMethodBody(
                                        "hashCode",
                                        MethodTypeDesc.of(ConstantDescs.CD_int),
                                        ClassFile.ACC_PUBLIC,
                                        code -> code.iconst_0().ireturn())
                                .withMethodBody(
                                        "toString",
                                        MethodTypeDesc.of(ConstantDescs.CD_String),
                                        ClassFile.ACC_PUBLIC,
                                        code -> code.ldc("DollarCollision").areturn()));
        return MethodHandles.lookup().defineClass(bytes).asSubclass(Record.class);
    }

    private static void assertRejected(Engine.Builder builder, String message) {
        assertThatThrownBy(builder::build)
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
    }

    /// A host interface taking and returning the primary records of `Placement` and `vec3`.
    public interface Move {
        Placement move(Placement placement, Position by);
    }

    /// A host interface taking the primary record of `vec3`.
    public interface Sum {
        float sum(Position v);
    }

    /// A host interface taking another record of `vec3` than its primary record.
    public interface OtherSum {
        float sum(OtherPosition v);
    }

    /// A host interface returning another record of `vec3` than its primary record.
    public interface OtherOrigin {
        OtherPosition origin();
    }

    /// A host interface taking [Brittle], the primary record of `vec3` in the engine that maps it.
    public interface BrittleSum {
        float sum(Brittle v);
    }

    /// A snippet handle's interface returning the primary record of `vec3`.
    public interface PositionSnippet {
        Position get();
    }

    /// A snippet handle's interface returning another record of `vec3`.
    public interface OtherPositionSnippet {
        OtherPosition get();
    }

    /// A snippet handle's interface returning the record of `Placement`.
    public interface PlacementSnippet {
        Placement get();
    }

    /// A declared class that a struct's component may name.
    public static final class Owner {

        /// Creates an owner.
        public Owner() {}
    }

    /// A declared class whose members give and take records.
    @NullMarked
    public static final class Surveyor {

        /// A nullable static field of a record type, `null`.
        public static final @Nullable Position NOWHERE = null;

        /// Where the surveyor is.
        private Position home = new Position(0, 0, 0);

        /// Where the surveyor heads, if anywhere.
        private @Nullable Position target;

        /// Whether the last placement had an owner.
        private boolean owned;

        /// Creates a surveyor.
        public Surveyor() {}

        /// Creates a surveyor at `home`.
        public Surveyor(Position home) {
            this.home = home;
        }

        /// Moves to the placement's position and heads to its target; remembers whether it had an owner.
        public void place(Placement placement) {
            home = placement.at();
            target = placement.target();
            owned = placement.owner() != null;
        }

        /// Heads to `target`, or nowhere for `null`.
        public void aim(@Nullable Position target) {
            this.target = target;
        }

        /// Returns `(x, y, z) -> (x, y, z)`, home then target (`null` if none), then `, owned` if the last
        /// placement had an owner.
        public String describe() {
            var shownTarget = target == null ? "null" : text(target);
            return text(home) + " -> " + shownTarget + (owned ? ", owned" : "");
        }

        private static String text(Position position) {
            return "(" + position.x() + ", " + position.y() + ", " + position.z() + ")";
        }

        /// Returns the position `(1, 2, 3)`.
        public Position here() {
            return new Position(1, 2, 3);
        }

        /// Returns the position `(4, 5, 6)` if `present`, else `null`.
        public @Nullable Position maybe(boolean present) {
            return present ? new Position(4, 5, 6) : null;
        }

        /// Returns a placement labelled `gate`, at `(1, 2, 3)`, owned by no one, heading to `(0, 1, 0)`.
        public Placement placement() {
            return new Placement("gate", here(), null, new Position(0, 1, 0));
        }
    }

    /// A record of the struct `Stats`.
    @NullMarked
    public record Stats(int hp, int mana) {}

    /// Another record of the same shape.
    @NullMarked
    public record OtherStats(int hp, int mana) {}

    /// A record whose first component's type differs from `Stats`'s.
    @NullMarked
    public record FloatStats(float hp, int mana) {}

    /// A record mapped to `vec3`.
    @NullMarked
    public record Position(float x, float y, float z) {}

    /// Another record mapped to `vec3`.
    @NullMarked
    public record OtherPosition(float x, float y, float z) {}

    /// A record whose components are `vec2`'s in the other order.
    @NullMarked
    public record Swapped(float y, float x) {}

    /// A record that nests a vector, a nullable declared class and a nullable record.
    @NullMarked
    public record Placement(
            String label,
            Position at,
            @Nullable Owner owner,
            @Nullable Position target) {}

    /// A record that is not public.
    record Hidden(int value) {}

    /// A generic record.
    @NullMarked
    public record Box<T>(@Nullable T value) {}

    /// A record of a component type no struct field can have.
    @NullMarked
    public record Wide(double value) {}

    /// A record that contains itself.
    @NullMarked
    public record Node(int value, @Nullable Node next) {}

    /// A record that contains itself through [Pong].
    @NullMarked
    public record Ping(Pong pong) {}

    /// A record that contains [Ping].
    @NullMarked
    public record Pong(@Nullable Ping ping) {}

    /// A record whose component is named after a keyword.
    @NullMarked
    public record Keyword(int match) {}

    /// A record whose field `c` a component `b$c` beside it would collide with.
    @NullMarked
    public record Inner(int c) {}

    /// A record of `vec3` whose accessor `y` throws when `z` is [#BREAKING_Z].
    @NullMarked
    public record Brittle(float x, float y, float z) {

        /// The value of `z` that breaks the accessor `y`.
        public static final float BREAKING_Z = 500.0f;

        /// Returns `y`, or throws when `z` is [#BREAKING_Z].
        @Override
        public float y() {
            if (z == BREAKING_Z) {
                throw new UnsupportedOperationException("y of a brittle record");
            }
            return y;
        }
    }

    /// A record of 16 values.
    @NullMarked
    public record Sixteen(
            int a,
            int b,
            int c,
            int d,
            int e,
            int f,
            int g,
            int h,
            int i,
            int j,
            int k,
            int l,
            int m,
            int n,
            int o,
            int p) {}

    /// A record of 128 values.
    @NullMarked
    public record Big(Sixteen a, Sixteen b, Sixteen c, Sixteen d, Sixteen e, Sixteen f, Sixteen g, Sixteen h) {}

    /// Records nested 33 levels deep: each holds an `Option` of the one before.
    @NullMarked
    public static final class Levels {

        private Levels() {}

        public record L1(int value) {}

        public record L2(@Nullable L1 inner) {}

        public record L3(@Nullable L2 inner) {}

        public record L4(@Nullable L3 inner) {}

        public record L5(@Nullable L4 inner) {}

        public record L6(@Nullable L5 inner) {}

        public record L7(@Nullable L6 inner) {}

        public record L8(@Nullable L7 inner) {}

        public record L9(@Nullable L8 inner) {}

        public record L10(@Nullable L9 inner) {}

        public record L11(@Nullable L10 inner) {}

        public record L12(@Nullable L11 inner) {}

        public record L13(@Nullable L12 inner) {}

        public record L14(@Nullable L13 inner) {}

        public record L15(@Nullable L14 inner) {}

        public record L16(@Nullable L15 inner) {}

        public record L17(@Nullable L16 inner) {}
    }
}
