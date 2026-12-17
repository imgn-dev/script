package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.SaveFixtures;
import be.imgn.script.SavedVm;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.VmInvariants;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/// The exact bytes of saves (milestone 7 design 4): each test compares the content of the nine sections, in
/// hex, with the bytes the design gives, after [SaveFiles#sections(byte[])] checked the magic, the version, the
/// section frames and the CRC32C. Every module is named `m`, so the string `m` is often a back-reference.
class SaveWriterTest {

    /// The state of a new VM's generator, seeded with 0, little-endian.
    private static final String GENERATOR = "32 6d ba 84 11 ee 08 1a";

    /// An empty section of counts: no entry.
    private static final String NONE = "00";

    /// The content of `ROOTS` after the roots when no registry list is written.
    private static final String NO_REGISTRY_LIST = "00";

    /// The four empty tables of `SCHEMA` after the types: functions, events, codecs, enum classes.
    private static final String NO_FUNCTION_EVENT_CODEC_OR_ENUM = "00 00 00 00";

    /// The end of `SCHEMA` when no coroutine is saved: the count of `COROUTINES` entries, 0.
    private static final String NO_COROUTINE = " 00";

    /// `COROUTINES` without coroutines, before any tick: the clock, 0.0, the tick, 0, and the ticks per second, 0
    /// for a clock in seconds.
    private static final String NO_COROUTINES = "00 00 00 00 00 00 00 00  00 00 00 00 00 00 00 00  00";

    private static Engine.Builder builder() {
        return Engine.builder()
                .declareStruct(SaveFixtures.Marker.class)
                .declareClass(SaveFixtures.Direction.class)
                .declareClass(SaveFixtures.Item.class)
                .declareCodec("item", SaveFixtures.Item.class, new SaveFixtures.ItemCodec())
                .declareEvent("b", ScriptType.I32)
                .declareEvent("a")
                .defineFunction("weird", SaveFixtures.FloatSource.class, () -> Float.intBitsToFloat(0xFFC00123))
                .defineFunction("item", SaveFixtures.ItemSource.class, SaveFixtures.Item::new)
                .defineFunction("unpaired", SaveFixtures.TextSource.class, () -> "\uD800x");
    }

    private static Vm vmOf(String script) {
        var vm = builder().build().newVm(_ -> {});
        vm.load(Source.of("m.script", script));
        return vm;
    }

    /// Checks the sections of `vm`'s save, and that the save parses.
    private static void assertSections(Vm vm, String... expected) {
        var save = vm.save();
        SavedVm.parse(save);
        assertThat(SaveFiles.sections(save))
                .containsExactly(
                        Arrays.stream(expected).map(SaveFiles::normalised).toArray(String[]::new));
        VmInvariants.check(vm);
    }

    @Test
    void aVmWithoutModulesSavesItsGeneratorAndEmptySections() {
        var vm = builder().build().newVm(_ -> {});

        assertThat(SaveFiles.hex(vm.save())).isEqualTo(SaveFiles.normalised("""
                        89 53 43 52 0d 0a 1a 0a  03 00 00 00
                        01 06  00 00 00 00 00 00
                        02 01  00
                        03 01  00
                        04 01  00
                        05 01  00
                        06 01  00
                        07 08  32 6d ba 84 11 ee 08 1a
                        08 01  00
                        09 11  00 00 00 00 00 00 00 00  00 00 00 00 00 00 00 00  00
                        a2 a5 f4 6f
                        """));
    }

    @Test
    void anI32VariableIsItsFourBytesLittleEndian() {
        var vm = vmOf("var gold = 5;");

        assertSections(
                vm,
                "01 00" + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                // One module "m" of one variable "gold", mutable, of type 0.
                "01 05 6d 01 11 67 6f 6c 64 01 00",
                NONE,
                NONE,
                NONE,
                "05 00 00 00" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// One string table serves the whole file: a string met again, in the data or as a name of the schema, is a
    /// back-reference to its first occurrence (FMT3).
    @Test
    void aRepeatedStringIsABackReference() {
        var vm = vmOf("""
                var a = "hi";
                var b = a;
                let c: string? = null;
                var e = "a";
                """);

        assertSections(
                vm,
                // string, string?
                "02 03 04" + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                // Strings 0 to 4: m, a, b, c, e.
                "01 05 6d 04  05 61 01 00  05 62 01 00  05 63 00 01  05 65 01 00",
                NONE,
                NONE,
                NONE,
                // "hi" is string 5; b refers to it, c is null, e refers to the name of a (string 1).
                "09 68 69  0c  00  04" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// A string is written in the JDK's compact form: Latin-1 when every unit fits a byte, UTF-16LE otherwise,
    /// unpaired surrogates included, its header saying which (4.2).
    @Test
    void stringsAreLatin1OrUtf16LittleEndian() {
        var vm = vmOf("""
                var e = "";
                var l = "\\u{e9}";
                var u = "\\u{65e5}";
                var s = unpaired();
                """);

        assertSections(
                vm,
                "01 03" + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                "01 05 6d 04  05 65 01 00  05 6c 01 00  05 75 01 00  05 73 01 00",
                NONE,
                NONE,
                NONE,
                // Empty; one Latin-1 unit; one UTF-16 unit; two UTF-16 units, the first an unpaired surrogate.
                "01  05 e9  07 e5 65  0b 00 d8 78 00" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    @Test
    void negativeZeroKeepsItsSignAndEveryNanIsCanonical() {
        var vm = vmOf("""
                var z = -0.0;
                var n = 0.0 / 0.0;
                var w = weird();
                """);

        assertSections(
                vm,
                "01 01" + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                "01 05 6d 03  05 7a 01 00  05 6e 01 00  05 77 01 00",
                NONE,
                NONE,
                NONE,
                "00 00 00 80  00 00 c0 7f  00 00 c0 7f" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// Host variables are listed by path with their types, and only those of script-value types carry a value;
    /// a host array opted into saves is written by name, its columns by name, up to its length, with canonical
    /// NaNs (4.10, K8).
    @Test
    void hostVariablesAndAnOptedInHostArray() {
        var vm = builder()
                .declareHostArray("speeds", ScriptType.F32)
                .saveHostArray("speeds")
                .build()
                .newVm(_ -> {});
        vm.hostArray("speeds").bind(2, new float[] {Float.intBitsToFloat(0x7FC00001), 1.5f, 9f});
        vm.defineVariable("player.gold", ScriptType.I32, 12);
        vm.defineVariable("hero", ScriptType.of(SaveFixtures.Item.class), new SaveFixtures.Item(3));
        vm.defineReadOnlyVariable("limit", ScriptType.I32, 9);

        assertSections(
                vm,
                // Item, not nullable; i32. Item's codec is not needed: hero is the host's.
                "02 05 11 49 74 65 6d 00 00" + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                NONE,
                // hero, type 0, not saved; player.gold, type 1, saved. The read-only limit is not state.
                "02 11 68 65 72 6f 00 00  2d 70 6c 61 79 65 72 2e 67 6f 6c 64 01 01",
                NONE,
                NONE,
                "0c 00 00 00" + NO_REGISTRY_LIST,
                GENERATOR,
                // speeds, length 2, one column "value" of f32: the canonical NaN and 1.5.
                "01 19 73 70 65 65 64 73 02 01 15 76 61 6c 75 65 01  00 00 c0 7f  00 00 c0 3f",
                NO_COROUTINES);
    }

    @Test
    void aStructIsItsFieldsInOrder() {
        var vm = vmOf("""
                struct P { x: i32, name: string }
                var p = P { x: 3, name: "a" };
                """);

        assertSections(
                vm,
                // m.P with fields x (type 1) and name (type 2); i32; string.
                "03  07 0d 6d 2e 50 02 05 78 01 11 6e 61 6d 65 02  00  03" + NO_FUNCTION_EVENT_CODEC_OR_ENUM
                        + NO_COROUTINE,
                "01 05 6d 01 05 70 01 00",
                NONE,
                NONE,
                NONE,
                "03 00 00 00 05 61" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// A sum value is its tag, then the fields of the selected variant only: nothing of the others (FMT5).
    @Test
    void aSumValueWritesOnlyItsSelectedVariant() {
        var vm = vmOf("""
                enum E { A, B(i32), C { s: string } }
                var e = E.B(7);
                var f = E.A;
                """);

        assertSections(
                vm,
                // m.E: A unit; B positional, one field of type 1; C named, field s of type 2. i32; string.
                "03  08 0d 6d 2e 45 03 05 41 00 05 42 01 01 01 05 43 02 01 05 73 02  00  03"
                        + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                "01 05 6d 02 05 65 01 00 05 66 01 00",
                NONE,
                NONE,
                NONE,
                // e: tag 1, then 7; f: tag 0 and nothing else.
                "01 07 00 00 00  00" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// An engine struct without fields is one 0 byte per value, as a field and as an element.
    @Test
    void aFieldlessStructIsOneZeroBytePerValue() {
        var vm = vmOf("""
                struct H { m: Marker, v: i32 }
                var h = H { m: Marker {}, v: 1 };
                var n = [Marker {}, Marker {}];
                """);

        assertSections(
                vm,
                // m.H (field m of type 1, v of type 2); Marker, no field; i32; List<Marker>.
                "04  07 0d 6d 2e 48 02 05 6d 01 05 76 02  07 19 4d 61 72 6b 65 72 00  00  0c 01"
                        + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                // The module's name is the field name m, string 1.
                "01 04 02 05 68 01 00 05 6e 01 03",
                NONE,
                NONE,
                // A list of type 3, mortal, length 2: two 0 bytes.
                "01  00 03 00 02 00 00",
                // h: its Marker, then 1; n: object 0.
                "00 01 00 00 00  01" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    @Test
    void aListSharedByTwoVariablesIsOneObjectReferredToTwice() {
        var vm = vmOf("""
                var a: List<i32> = [1, 2];
                var b = a;
                """);

        assertSections(
                vm,
                "02 0c 01 00" + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                "01 05 6d 02 05 61 01 00 05 62 01 00",
                NONE,
                NONE,
                "01  00 00 00 02  01 00 00 00 02 00 00 00",
                "01 01" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// A map is its live entries in insertion order: a key removed then inserted again comes last.
    @Test
    void aMapWritesItsLiveEntriesInInsertionOrder() {
        var vm = vmOf("""
                var stock = ["x": 1, "y": 2, "z": 3];
                stock.remove("x");
                stock["x"] = 4;
                """);

        assertSections(
                vm,
                // Map<string, i32>; string; i32.
                "03 0d 01 02 03 00" + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                "01 05 6d 01 15 73 74 6f 63 6b 01 00",
                NONE,
                NONE,
                // A map of type 0, mortal, 3 entries: keys y, z, x, then values 2, 3, 4.
                "01  01 00 00 03  05 79 05 7a 05 78  02 00 00 00 03 00 00 00 04 00 00 00",
                "01" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// A capturing lambda is an object: its function's index, then its captures; the function's entry lists its
    /// enclosing function first, and its logical captures by name and type (4.4, 4.5).
    @Test
    void aCapturingLambdaIsAnObjectOfItsFunctionAndCaptures() {
        var vm = vmOf("""
                fn make(k: i32) -> fn(i32) -> i32 {
                    return fn(x: i32) => x + k;
                }
                var f = make(5);
                """);

        assertSections(
                vm,
                // Types: fn(i32) -> i32; i32; fn(i32) -> fn(i32) -> i32.
                "03  0e 01 01 01 01  00  0e 01 01 01 00"
                        // Function 0: make, named, of module m, not enclosed, ordinal 0, of type 2.
                        + "02  00 05 6d 11 6d 61 6b 65 00 00 00 00 00 00 00 00 00 00 02"
                        // Function 1: a lambda of m in function 0, ordinal 1, its fingerprint, of type 0,
                        // capturing k of type 1.
                        + "    02 02 21 3c 6c 61 6d 62 64 61 3e 01 01 1b 44 a6 fe 80 df fc 14 00 01 05 6b 01"
                        + "00 00 00" + NO_COROUTINE,
                "01 02 01 05 66 01 00",
                NONE,
                NONE,
                // A function value of function 1 whose capture k is 5.
                "01  02 01 05 00 00 00",
                "00" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// A function value of a module whose installation failed is unavailable: written as a reference to its
    /// function alone, with `f = 2` and no object, its captures dropped; its function entry comes from the failed
    /// installation's schema (m23).
    @Test
    void anUnavailableFunctionValueIsWrittenByItsFunctionAlone() {
        var vm = builder().build().newVm(_ -> {});
        vm.load(Source.of("k.script", """
                fn none() -> i32 { return 0; }
                export var kept: fn() -> i32 = none;
                export var lambdas: List<fn() -> i32> = [];
                export fn keep(f: fn() -> i32) { kept = f; }
                export fn add(f: fn() -> i32) { lambdas.add(f); }
                """));
        assertThatThrownBy(() -> vm.load(Source.of("f.script", """
                        import k;
                        fn seven() -> i32 { return 7; }
                        fn make(n: i32) -> fn() -> i32 { return fn() => n; }
                        k.keep(seven);
                        k.add(make(4));
                        let broken = 1 / 0;
                        """))).isInstanceOf(ScriptTrap.class);

        assertSections(
                vm,
                // Types: fn() -> i32; i32; List<fn() -> i32>; fn(i32) -> fn() -> i32.
                "04  0e 00 01 01  00  0c 00  0e 01 01 01 00"
                        // Function 0: seven, of the failed module f, of type 0.
                        + "03  00 05 66 15 73 65 76 65 6e 00 00 00 00 00 00 00 00 00 00 00"
                        // Function 1: make, of type 3.
                        + "    00 02 11 6d 61 6b 65 00 00 00 00 00 00 00 00 00 00 03"
                        // Function 2: the lambda of make, of type 0, capturing n of type 1.
                        + "    02 02 21 3c 6c 61 6d 62 64 61 3e 02 01 f4 f5 8e 93 17 fc 23 85 00 01 05 6e 01"
                        + "00 00 00" + NO_COROUTINE,
                // Only k is installed: kept of type 0, lambdas of type 2.
                "01 05 6b 02 11 6b 65 70 74 01 00 1d 6c 61 6d 62 64 61 73 01 02",
                NONE,
                NONE,
                // The list holds an unavailable value of function 2, (2 << 2) | 2, without its capture.
                "01  00 02 00 01 0a",
                // kept is an unavailable value of function 0, (0 << 2) | 2; lambdas is object 0.
                "02 01" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// A cancelled subscription is one object for all its handles, with nothing but its state: no event, no
    /// handler (4.6).
    @Test
    void aCancelledSubscriptionSharedByTwoHandlesIsOneObject() {
        var vm = vmOf("""
                var s = events.a.subscribe(fn() => print("x"));
                var t = s;
                s.cancel();
                """);

        assertSections(
                vm,
                "01 0f" + NO_FUNCTION_EVENT_CODEC_OR_ENUM + NO_COROUTINE,
                "01 05 6d 02 05 73 01 00 05 74 01 00",
                NONE,
                NONE,
                "01  03 00",
                "00 00" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// A constant of a declared enum class without a codec is saved by its class's script name and its own name
    /// (K5).
    @Test
    void aDeclaredEnumConstantIsSavedByName() {
        var vm = vmOf("var d = Direction.NORTH;");

        assertSections(
                vm,
                // Direction, not nullable; no function, event or codec; one enum class, Direction (string 0).
                "01 05 25 44 69 72 65 63 74 69 6f 6e 00  00 00 00  01 02" + NO_COROUTINE,
                "01 05 6d 01 05 64 01 00",
                NONE,
                // An enum constant of enum class 0: NORTH.
                "01  01 00 15 4e 4f 52 54 48",
                NONE,
                "01" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// One Java object held twice is written once, by its codec, and referred to twice (K6).
    @Test
    void aCodecValueIsWrittenOnceForTwoHolders() {
        var vm = vmOf("""
                var i = item(4);
                var j = i;
                """);

        assertSections(
                vm,
                // Item, not nullable; no function or event; one codec, item; no enum class.
                "01 05 11 49 74 65 6d 00  00 00  01 11 69 74 65 6d  00" + NO_COROUTINE,
                "01 05 6d 02 05 69 01 00 05 6a 01 00",
                NONE,
                // A codec value of codec 0, its block of 4 bytes: the id 4, big-endian.
                "01  00 00 04 00 00 00 04",
                NONE,
                "01 01" + NO_REGISTRY_LIST,
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }

    /// Events are numbered in the engine's declaration order, `b` before `a`, whatever order the walk meets them
    /// in (R2-m4); subscriptions only the registry lists hold are objects too.
    @Test
    void eventsAreNumberedInDeclarationOrder() {
        var vm = vmOf("""
                events.a.subscribe(fn() => print("x"));
                events.b.subscribe(fn(n) => print("y"));
                """);

        assertSections(
                vm,
                // Types: fn(), met first as the type of the handlers' enclosing initialiser; fn(i32); i32.
                "03  0e 00 00  0e 01 02 00  00"
                        // Function 0: the module initialiser, of type 0.
                        + "03  00 05 6d 51 3c 6d 6f 64 75 6c 65 20 69 6e 69 74 69 61 6c 69 73 65 72 3e"
                        + "    00 00 00 00 00 00 00 00 00 00 00"
                        // Function 1: b's handler, the second lambda of function 0, of type 1, no capture.
                        + "    02 02 21 3c 6c 61 6d 62 64 61 3e 01 02 a4 4b 1d 77 bf c5 e2 ed 01 00"
                        // Function 2: a's handler, the first lambda, of type 0.
                        + "    02 02 06 01 01 9c 40 ad a7 6d 61 72 c5 00 00"
                        // Events: b (one parameter of type 2), then a.
                        + "02  05 62 01 02  05 61 00"
                        + "00 00" + NO_COROUTINE,
                "01 02 00",
                NONE,
                NONE,
                // Two active subscriptions of module 0: to event 0 with function 1, to event 1 with function 2.
                "02  03 01 00 00 05  03 01 01 00 09",
                // Registry lists: event 0 holds object 0, event 1 holds object 1.
                "02  00 01 00  01 01 01",
                GENERATOR,
                NONE,
                NO_COROUTINES);
    }
}
