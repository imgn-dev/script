package be.imgn.script.internal.save;

import static be.imgn.script.internal.save.SaveParts.bool;
import static be.imgn.script.internal.save.SaveParts.declaredClass;
import static be.imgn.script.internal.save.SaveParts.event;
import static be.imgn.script.internal.save.SaveParts.f32;
import static be.imgn.script.internal.save.SaveParts.function;
import static be.imgn.script.internal.save.SaveParts.i32;
import static be.imgn.script.internal.save.SaveParts.lambda;
import static be.imgn.script.internal.save.SaveParts.list;
import static be.imgn.script.internal.save.SaveParts.map;
import static be.imgn.script.internal.save.SaveParts.module;
import static be.imgn.script.internal.save.SaveParts.namedFunction;
import static be.imgn.script.internal.save.SaveParts.opaqueClass;
import static be.imgn.script.internal.save.SaveParts.option;
import static be.imgn.script.internal.save.SaveParts.save;
import static be.imgn.script.internal.save.SaveParts.schema;
import static be.imgn.script.internal.save.SaveParts.string;
import static be.imgn.script.internal.save.SaveParts.struct;
import static be.imgn.script.internal.save.SaveParts.subscription;
import static be.imgn.script.internal.save.SaveParts.sum;
import static be.imgn.script.internal.save.SaveParts.types;
import static be.imgn.script.internal.save.SaveParts.withRoots;
import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.SavedVm;
import be.imgn.script.Source;
import be.imgn.script.UnsupportedSaveVersionException;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.MapStorage;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Hand-written hostile saves (milestone 7 design 16.5), each built once, each breaking one rule `parse` checks
/// (V1 to V12 as plan refinement 4 gives them to `parse`): every one is rejected with [be.imgn.script
/// .InvalidSaveException] and its message, within the allocation bound of [ParseOracle] and within work linear in
/// its bytes ([WorkMeter]). A few well-formed files the reader must accept stand beside the rules they border;
/// each is also restored under [RestoreOracle], into a VM without modules (plan refinement 11). The timeout only
/// guards against a hang.
@Timeout(60)
class HostileSaveTest {

    /// The save of a VM running coroutines, which the coroutine rows change.
    private static final CoroutineSaves.Parts COROUTINES = CoroutineSaves.parts();

    /// The save of a VM whose clock counts ticks, running coroutines, which the rows of the clock in ticks change.
    private static final CoroutineSaves.Parts TICKS = CoroutineSaves.tickParts();

    private static void assertRejected(byte[] save, String problem) {
        var failure =
                WorkMeter.measure(save.length, () -> ParseOracle.rejected(save)).result();
        assertThat(failure.getMessage()).contains(problem);
    }

    private static void assertAccepted(byte[] save) {
        var parsed = WorkMeter.measure(save.length, () -> ParseOracle.parse(save));
        assertThat(parsed.result()).isNull();
        WorkMeter.measure(save.length, () -> RestoreOracle.restore(RestoreOracle.emptyTarget(), save));
    }

    /// One module variable of type `List<i32>` (type 0; i32 is type 1), whose value is `rootValue`, and the
    /// objects `objects`.
    private static byte[] listVariable(SaveBytes objects, SaveBytes rootValue) {
        return save(schema(types(list(1), i32())), module(0), objects, rootValue.u8(0));
    }

    // V1: framing.

    @Test
    void bytesThatAreNoSaveAreRejected() {
        assertRejected(new byte[0], "invalid save at byte 0: not a save of imgn script");
        assertRejected("hello world, this is text".getBytes(StandardCharsets.US_ASCII), "not a save of imgn script");
    }

    @Test
    void aLaterFormatVersionIsRejected() {
        var save = new SaveFileBuilder().version(4).build();

        var failure = ParseOracle.rejected(save);

        assertThat(failure.getMessage())
                .isEqualTo("this save was written in format 4; this library reads formats 1 to 3");
        assertThat(failure.offset()).isEqualTo(8);
        assertThat(failure).isInstanceOfSatisfying(UnsupportedSaveVersionException.class, unsupported -> {
            assertThat(unsupported.version()).isEqualTo(4);
            assertThat(unsupported.oldestReadable()).isEqualTo(1);
            assertThat(unsupported.newestReadable()).isEqualTo(3);
            assertThat(unsupported.isNewer()).isTrue();
        });
        assertRejected(new SaveFileBuilder().version(0xFFFF_FFFFL).build(), "written in format 4294967295");
    }

    @Test
    void aFormatVersionBelowTheOldestIsUnsupportedToo() {
        var failure = ParseOracle.rejected(new SaveFileBuilder().version(0).build());

        assertThat(failure.getMessage())
                .isEqualTo("this save was written in format 0; this library reads formats 1 to 3");
        assertThat(failure).isInstanceOfSatisfying(UnsupportedSaveVersionException.class, unsupported -> {
            assertThat(unsupported.version()).isZero();
            assertThat(unsupported.isNewer()).isFalse();
        });
    }

    /// Format 2 is the format of milestone 10: `i64` and the engine without the built-in generator came with
    /// format 3, so a file of an earlier version that holds them is malformed.
    @Test
    void anEarlierFormatHoldsNoI64() {
        var engine = Engine.create();
        var vm = engine.newVm(_ -> {});
        vm.load(Source.of("m.script", "var big = 5000000000i64;"));
        var save = vm.save();
        assertAccepted(save);

        assertRejected(CoroutineSaves.asFormat2(save), "unknown type kind 18 in format 2");
        var column = new SaveBytes()
                .u8(1)
                .string("h")
                .u8(1, 1)
                .string("x")
                .u8(SaveFormat.TYPE_I64)
                .i64(7);
        var plain = Engine.create().newVm(_ -> {}).save();
        assertRejected(
                SaveFileBuilder.of(CoroutineSaves.asFormat2(plain))
                        .section(SaveFormat.SECTION_HOST_ARRAYS, column)
                        .build(),
                "a host array column of kind 18 in format 2");
    }

    @Test
    void anEarlierFormatAlwaysHoldsAGenerator() {
        var save = Engine.builder().builtInRandom(false).build().newVm(_ -> {}).save();
        assertThat(SavedVm.parse(save).holdsGenerator()).isFalse();

        assertRejected(CoroutineSaves.asFormat2(save), "an empty GENERATOR section in format 2");
        assertRejected(
                new SaveFileBuilder()
                        .section(SaveFormat.SECTION_GENERATOR, new byte[0])
                        .build(),
                "an empty GENERATOR section in format 1");
    }

    @Test
    void aDamagedSaveIsNoUnsupportedVersion() {
        var save = new SaveFileBuilder().build();
        save[20] ^= 1;

        assertThat(ParseOracle.rejected(save)).isNotInstanceOf(UnsupportedSaveVersionException.class);
    }

    @Test
    void aDamagedSaveIsRejectedByItsChecksum() {
        var save = new SaveFileBuilder().build();
        save[20] ^= 1;

        assertRejected(save, "the checksum does not match; the file is damaged");
    }

    @Test
    void sectionsOutOfOrderMissingOrTooLongAreRejected() {
        var swapped = new SaveFileBuilder().build();
        swapped[12] = 2;
        assertRejected(SaveFileBuilder.withCrc(swapped), "a section of kind 2 where SCHEMA (kind 1) is expected");
        var longer = new SaveFileBuilder().build();
        longer[13] = 0x7F;
        assertRejected(SaveFileBuilder.withCrc(longer), "the section has 127 bytes, but");
        var extra = new SaveBytes().raw(new SaveFileBuilder().build());
        var withTail = extra.toByteArray();
        var grown = Arrays.copyOf(withTail, withTail.length + 3);
        System.arraycopy(withTail, withTail.length - 4, grown, grown.length - 4, 4);
        assertRejected(SaveFileBuilder.withCrc(grown), "3 bytes after the last section");
        assertRejected(
                new SaveFileBuilder()
                        .section(SaveFormat.SECTION_MODULES, new SaveBytes().u8(0, 0))
                        .build(),
                "(MODULES): 1 bytes are left after the content");
    }

    @Test
    void aSaveEndingInsideItsHeaderIsRejected() {
        assertRejected(Arrays.copyOf(SaveFormat.magic(), 10), "the save ends inside its header");
    }

    // V2: every count before its allocation.

    @Test
    void aLengthOf2To31IsRejectedBeforeAnyAllocation() {
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0).varint(1L << 31);

        assertRejected(listVariable(objects, new SaveBytes().u8(1)), "a length of 2147483648 is above the maximum");
    }

    @Test
    void aLengthAboveTheMaximumLengthIsRejected() {
        var maximum = ColumnStorage.maximumLength();
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0).varint(maximum + 1L);

        assertRejected(
                listVariable(objects, new SaveBytes().u8(1)),
                "a length of " + (maximum + 1L) + " is above the maximum, " + maximum);
    }

    @Test
    void aMapCountAboveTheMaximumEntriesIsRejected() {
        var maximum = MapStorage.maximumEntries();
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_MAP, 0, 0).varint(maximum + 1L);
        var save = save(schema(types(map(1, 1), i32())), module(0), objects, new SaveBytes().u8(1, 0));

        assertRejected(save, "a length of " + (maximum + 1L) + " is above the maximum, " + maximum);
    }

    @Test
    void aCountBeyondTheSectionIsRejected() {
        var objects = new SaveBytes().u8(5, SaveFormat.OBJECT_LIST, 0, 0, 0);

        assertRejected(listVariable(objects, new SaveBytes().u8(1)), "(OBJECTS): 5 objects need 10 bytes, 4 are left");
    }

    @Test
    void aCountOf2To32Minus1WithNothingBehindIsRejected() {
        var save = new SaveFileBuilder()
                .section(SaveFormat.SECTION_MODULES, new SaveBytes().varint(0xFFFF_FFFFL))
                .build();

        assertRejected(save, "4294967295 modules need 8589934590 bytes, 0 are left");
    }

    @Test
    void elementsLongerThanTheBytesLeftAreRejected() {
        var objects =
                new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0).varint(1000).raw(new byte[1000]);

        assertRejected(listVariable(objects, new SaveBytes().u8(1)), "1000 i32 values need 4000 bytes, 1000 are left");
    }

    @Test
    void aStringLongerThanTheBytesLeftIsRejected() {
        var save = new SaveFileBuilder()
                .section(SaveFormat.SECTION_MODULES, new SaveBytes().u8(1).varint((1L << 30 << 2) - 3))
                .build();

        assertRejected(save, "string units need");
    }

    @Test
    void varintsLongerThanFiveBytesOrAbove32BitsAreRejected() {
        var tooLong = new SaveFileBuilder()
                .section(SaveFormat.SECTION_MODULES, new SaveBytes().hex("80 80 80 80 80 00"))
                .build();
        var tooLarge = new SaveFileBuilder()
                .section(SaveFormat.SECTION_MODULES, new SaveBytes().hex("ff ff ff ff 1f"))
                .build();

        assertRejected(tooLong, "a varint longer than 5 bytes");
        assertRejected(tooLarge, "a varint above 32 bits");
    }

    // V3: every index in range.

    @Test
    void indicesOutOfRangeAreRejected() {
        assertRejected(
                save(schema(types(list(5))), new SaveBytes().u8(0), new SaveBytes().u8(0), new SaveBytes().u8(0)),
                "type 5 does not exist: there are 1");
        assertRejected(withRoots(types(i32()), new int[] {3}, new SaveBytes()), "type 3 does not exist: there are 1");
        assertRejected(
                listVariable(new SaveBytes().u8(0), new SaveBytes().u8(3)), "object 2 does not exist: there are 0");
        var backReference = new SaveFileBuilder()
                .section(
                        SaveFormat.SECTION_MODULES,
                        new SaveBytes().u8(1).backReference(5).u8(0))
                .build();
        assertRejected(backReference, "string 5 does not exist: there are 0");
    }

    @Test
    void aNullWhereANameIsNeededIsRejected() {
        var save = new SaveFileBuilder()
                .section(SaveFormat.SECTION_MODULES, new SaveBytes().u8(1, 0, 0))
                .build();

        assertRejected(save, "a module name is null");
    }

    // V4: types are well formed.

    @Test
    void aTypeTwiceIsRejected() {
        assertRejected(withRoots(types(i32(), list(0), i32()), new int[0], new SaveBytes()), "i32 appears twice");
        assertRejected(
                withRoots(types(struct("m.S", 1), i32(), sum("m.S", -1)), new int[0], new SaveBytes()),
                "m.S appears twice");
        assertRejected(
                withRoots(types(i32(), list(0), list(0)), new int[0], new SaveBytes()), "List<i32> appears twice");
        assertRejected(
                withRoots(types(i32(), function(0, 0), function(0, 0)), new int[0], new SaveBytes()),
                "fn(i32) -> i32 appears twice");
    }

    @Test
    void namesRepeatedInsideATypeAreRejected() {
        var fields = new SaveBytes()
                .u8(SaveFormat.TYPE_STRUCT)
                .string("m.S")
                .u8(2)
                .string("a")
                .u8(1)
                .string("a")
                .u8(1);
        var variants = new SaveBytes()
                .u8(SaveFormat.TYPE_SUM)
                .string("m.E")
                .u8(2)
                .string("A")
                .u8(0)
                .string("A")
                .u8(0);

        assertRejected(
                withRoots(types(fields, i32()), new int[0], new SaveBytes()), "the field 'a' appears twice in m.S");
        assertRejected(withRoots(types(variants), new int[0], new SaveBytes()), "the variant 'A' appears twice in m.E");
    }

    /// A name a message quotes is cut at the text cap, however long the save's (plan amendment 139).
    @Test
    void aLongRepeatedNameIsCutInTheMessage() {
        var name = "a".repeat(100_000);
        var fields = new SaveBytes()
                .u8(SaveFormat.TYPE_STRUCT)
                .string("m." + name)
                .u8(2)
                .string(name)
                .u8(1)
                .string(name)
                .u8(1);
        var save = withRoots(types(fields, i32()), new int[0], new SaveBytes());

        var failure =
                WorkMeter.measure(save.length, () -> ParseOracle.rejected(save)).result();

        assertThat(failure.getMessage())
                .contains("the field '" + "a".repeat(BoundedText.MESSAGE_LENGTH) + "…' appears twice in m.")
                .hasSizeLessThan(4 * BoundedText.MESSAGE_LENGTH);
    }

    @Test
    void aMapKeyThatIsNoKeyTypeIsRejected() {
        assertRejected(
                withRoots(types(map(1, 2), list(2), i32()), new int[0], new SaveBytes()),
                "the key type List<i32> of Map<List<i32>, i32> cannot be a key");
        assertAccepted(withRoots(
                types(map(1, 2), option(3), i32(), struct("m.K", 2, 4), string()), new int[0], new SaveBytes()));
    }

    @Test
    void unknownKindsAndFormsAreRejected() {
        assertRejected(withRoots(types(new SaveBytes().u8(17)), new int[0], new SaveBytes()), "unknown type kind 17");
        var form = new SaveBytes()
                .u8(SaveFormat.TYPE_SUM)
                .string("m.E")
                .u8(1)
                .string("A")
                .u8(3);
        assertRejected(withRoots(types(form), new int[0], new SaveBytes()), "unknown variant form 3");
        assertRejected(listVariable(new SaveBytes().u8(1, 5, 0), new SaveBytes().u8(1)), "unknown object kind 5");
    }

    @Test
    void aFunctionTypeOfTooManyParametersIsRejected() {
        var parameters = new int[254];

        assertRejected(
                withRoots(types(i32(), function(-1, parameters)), new int[0], new SaveBytes()),
                "a function type of 254 parameters");
    }

    // V5: no unbounded recursion on data.

    @Test
    void aTypeContainingItselfWithoutACollectionIsRejected() {
        assertRejected(
                withRoots(types(struct("m.S", 0)), new int[0], new SaveBytes()),
                "m.S contains itself without a collection or a function type between");
        assertRejected(
                withRoots(types(struct("m.S", 1), option(0)), new int[0], new SaveBytes()),
                "contains itself without a collection");
        assertAccepted(withRoots(types(struct("m.Node", 1), list(0)), new int[0], new SaveBytes()));
    }

    @Test
    void aStructuralTypeContainingItselfIsRejected() {
        assertRejected(withRoots(types(list(0)), new int[0], new SaveBytes()), "contains itself without a named type");
        assertRejected(
                withRoots(types(list(1), map(2, 0), i32()), new int[0], new SaveBytes()),
                "contains itself without a named type");
    }

    @Test
    void thirtyThreeLevelsOfNestingAreRejectedAndThirtyTwoAccepted() {
        assertAccepted(withRoots(nestedStructs(32), new int[] {0}, new SaveBytes().i32(7)));
        assertRejected(withRoots(nestedStructs(33), new int[] {0}, new SaveBytes().i32(7)), "types nest");
    }

    /// Returns `depth` structs, each the only field of the one before, the last holding an `i32`.
    private static SaveBytes nestedStructs(int depth) {
        var entries = new ArrayList<SaveBytes>();
        for (var level = 0; level < depth; level++) {
            entries.add(struct("m.S" + level, level + 1));
        }
        entries.add(i32());
        return types(entries.toArray(SaveBytes[]::new));
    }

    // V7: only backward references, every object referenced.

    @Test
    void aForwardReferenceIsRejected() {
        var objects = new SaveBytes().u8(2, SaveFormat.OBJECT_LIST, 0, 0, 1, 2).u8(SaveFormat.OBJECT_LIST, 1, 0, 0);
        var save = save(schema(types(list(1), list(2), i32())), module(0), objects, new SaveBytes().u8(1, 0));

        assertRejected(
                save, "(OBJECTS, object 0, List<List<i32>>): a reference to object 1, which is not written before");
    }

    @Test
    void aSelfReferenceIsRejected() {
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0, 1, 1);
        var save = save(schema(types(list(0))), module(0), objects, new SaveBytes().u8(1, 0));

        assertRejected(save, "contains itself without a named type");
        var named = save(
                schema(types(list(1), struct("m.Node", 0))),
                module(0),
                new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0, 1, 1),
                new SaveBytes().u8(1, 0));
        assertRejected(named, "a reference to object 0, which is not written before");
    }

    @Test
    void anUnreferencedObjectIsRejected() {
        var objects = new SaveBytes().u8(2, SaveFormat.OBJECT_LIST, 0, 0, 0).u8(SaveFormat.OBJECT_LIST, 0, 0, 0);

        assertRejected(listVariable(objects, new SaveBytes().u8(2)), "(OBJECTS, object 0): object 0 is not referenced");
    }

    // V9: duplicate keys.

    @Test
    void aDuplicateMapKeyIsRejected() {
        var objects = new SaveBytes()
                .u8(1, SaveFormat.OBJECT_MAP, 0, 0, 2)
                .i32(5)
                .i32(5)
                .i32(1)
                .i32(2);
        var save = save(schema(types(map(1, 1), i32())), module(0), objects, new SaveBytes().u8(1, 0));

        assertRejected(save, "the key of entry 1 repeats an earlier key");
    }

    /// A variant numbered 128 or more, whose tag is a negative `byte`, selects its own entries: two keys of one
    /// such variant with equal payloads are one key, unequal ones two.
    @Test
    void keysOfAVariantAbove127CompareThroughTheirPayloads() {
        var variants = new int[130];
        Arrays.fill(variants, -1);
        variants[129] = 2;
        var equal = new SaveBytes()
                .u8(1, SaveFormat.OBJECT_MAP, 0, 0, 2)
                .u8(129, 129)
                .i32(5)
                .i32(5)
                .i32(1)
                .i32(2);
        var distinct = new SaveBytes()
                .u8(1, SaveFormat.OBJECT_MAP, 0, 0, 2)
                .u8(129, 129)
                .i32(5)
                .i32(6)
                .i32(1)
                .i32(2);

        assertRejected(
                save(schema(types(map(1, 2), sum("m.K", variants), i32())), module(0), equal, new SaveBytes().u8(1, 0)),
                "the key of entry 1 repeats an earlier key");
        assertAccepted(save(
                schema(types(map(1, 2), sum("m.K", variants), i32())), module(0), distinct, new SaveBytes().u8(1, 0)));
    }

    /// Keys compare by the identity rule: two NaNs of other bits are one key, `0.0` and `-0.0` two.
    @Test
    void nansOfOtherBitsAreOneKeyAndSignedZerosTwo() {
        var nans = new SaveBytes()
                .u8(1, SaveFormat.OBJECT_MAP, 0, 0, 2)
                .i32(0x7FC00000)
                .i32(0xFFC00001)
                .i32(1)
                .i32(2);
        var zeros = new SaveBytes()
                .u8(1, SaveFormat.OBJECT_MAP, 0, 0, 2)
                .i32(0)
                .i32(0x8000_0000)
                .i32(1)
                .i32(2);
        var mapTypes = types(map(1, 2), f32(), i32());

        assertRejected(save(schema(mapTypes), module(0), nans, new SaveBytes().u8(1, 0)), "repeats an earlier key");
        assertAccepted(save(schema(types(map(1, 2), f32(), i32())), module(0), zeros, new SaveBytes().u8(1, 0)));
    }

    /// A struct key with a string and an `Option`: equal keys are found through their fields and variants;
    /// keys alike but for a variant are distinct.
    @Test
    void structKeysCompareThroughTheirFieldsAndVariants() {
        var mapTypes = types(map(1, 3), struct("m.K", 2, 4), string(), i32(), option(3));
        var equal = keysOfStructs("a", 1, "a", 1);
        var distinct = keysOfStructs("a", 1, "a", -1);

        assertRejected(save(schema(mapTypes), module(0), equal, new SaveBytes().u8(1, 0)), "repeats an earlier key");
        assertAccepted(save(
                schema(types(map(1, 3), struct("m.K", 2, 4), string(), i32(), option(3))),
                module(0),
                distinct,
                new SaveBytes().u8(1, 0)));
    }

    /// Two entries of `Map<K, i32>`, `K` a struct of a string and an `Option<i32>`: `Some(n)`, or `None` for -1.
    private static SaveBytes keysOfStructs(String first, int firstOption, String second, int secondOption) {
        var bytes = new SaveBytes()
                .u8(1, SaveFormat.OBJECT_MAP, 0, 0, 2)
                .string(first)
                .string(second);
        bytes.u8(firstOption < 0 ? 1 : 0, secondOption < 0 ? 1 : 0);
        if (firstOption >= 0) {
            bytes.i32(firstOption);
        }
        if (secondOption >= 0) {
            bytes.i32(secondOption);
        }
        return bytes.i32(1).i32(2);
    }

    /// 2^17 short distinct string keys, all of one `String.hashCode`, exhaust the probe budget (V9, R2-S8).
    @Test
    void manyShortCollidingKeysExhaustTheProbeBudget() {
        var keys = collidingKeys(1 << 17, "");

        assertRejected(stringKeyedMap(keys), "map with pathological key collisions");
    }

    /// 2,048 colliding keys with a common prefix of 1,000 units pay for their comparisons (V9, R2-S8).
    @Test
    void collidingKeysWithALongCommonPrefixExhaustTheProbeBudget() {
        var keys = collidingKeys(2_048, "p".repeat(1_000));

        assertRejected(stringKeyedMap(keys), "map with pathological key collisions");
    }

    /// As many natural keys as the short colliding ones stay far below the budget.
    @Test
    void manyNaturalKeysParse() {
        var keys = new ArrayList<String>();
        for (var index = 0; index < 1 << 17; index++) {
            keys.add("key" + index);
        }

        assertAccepted(stringKeyedMap(keys));
    }

    /// Returns `count` distinct strings of one hash code: `prefix` then blocks of two units, each of 9 pairs whose
    /// `31 * a + b` is equal.
    static List<String> collidingKeys(int count, String prefix) {
        var pairs = new ArrayList<String>();
        for (var first = 60; first <= 68; first++) {
            pairs.add("" + (char) first + (char) (2112 - 31 * first));
        }
        var blocks = 1;
        var combinations = pairs.size();
        while (combinations < count) {
            blocks++;
            combinations *= pairs.size();
        }
        var keys = new ArrayList<String>(count);
        for (var index = 0; index < count; index++) {
            var key = new StringBuilder(prefix);
            var rest = index;
            for (var block = 0; block < blocks; block++) {
                key.append(pairs.get(rest % pairs.size()));
                rest /= pairs.size();
            }
            keys.add(key.toString());
        }
        return keys;
    }

    /// The save of one variable of type `Map<string, bool>` holding `keys`, each with `false`.
    static byte[] stringKeyedMap(List<String> keys) {
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_MAP, 0, 0).varint(keys.size());
        for (var key : keys) {
            objects.string(key);
        }
        objects.raw(new byte[keys.size()]);
        return save(schema(types(map(1, 2), string(), bool())), module(0), objects, new SaveBytes().u8(1, 0));
    }

    // V10: subscriptions and registry lists.

    /// The types of the subscription cases: `fn()`, `Subscription`, `i32`, `fn(i32)`.
    private static SaveBytes subscriptionTypes() {
        return types(function(-1), subscription(), i32(), function(-1, 2));
    }

    /// A save whose events are `events`, whose function 0 is a named `m.h` of type `fn()`, whose module `m` (and
    /// a second module `n` if `twoModules`) has no variable, with the objects `objects` and the registry lists
    /// `lists`.
    private static byte[] subscriptions(SaveBytes events, boolean twoModules, SaveBytes objects, SaveBytes lists) {
        var functions = new SaveBytes().u8(1).append(namedFunction("m", "h", 0));
        var modules = new SaveBytes().u8(twoModules ? 2 : 1).string("m").u8(0);
        if (twoModules) {
            modules.string("n").u8(0);
        }
        return save(schema(subscriptionTypes(), functions, events), modules, objects, lists);
    }

    /// An active subscription to `event` owned by `owner`, its handler the constant of function 0.
    private static SaveBytes active(int event, int owner) {
        return new SaveBytes().u8(SaveFormat.OBJECT_SUBSCRIPTION, 1, event, owner, 1);
    }

    private static SaveBytes oneEvent() {
        return new SaveBytes().u8(1).append(event("e"));
    }

    private static SaveBytes twoEvents() {
        return new SaveBytes().u8(2).append(event("e")).append(event("f"));
    }

    @Test
    void aWellFormedSubscriptionIsAccepted() {
        assertAccepted(subscriptions(
                oneEvent(), false, new SaveBytes().u8(1).append(active(0, 0)), new SaveBytes().u8(1, 0, 1, 0)));
    }

    @Test
    void anActiveSubscriptionMissingFromTheListsIsRejected() {
        var objects = new SaveBytes().u8(1).append(active(0, 0));
        var save = save(
                schema(subscriptionTypes(), new SaveBytes().u8(1).append(namedFunction("m", "h", 0)), oneEvent()),
                module(1),
                objects,
                new SaveBytes().u8(0, 0));

        assertRejected(save, "the active subscription 0 is in no registry list");
    }

    @Test
    void aSubscriptionListedTwiceIsRejected() {
        var save = subscriptions(
                oneEvent(), false, new SaveBytes().u8(1).append(active(0, 0)), new SaveBytes().u8(1, 0, 2, 0, 0));

        assertRejected(save, "the subscription 0 is listed twice");
    }

    @Test
    void aSubscriptionListedUnderAnotherEventIsRejected() {
        var save = subscriptions(
                twoEvents(), false, new SaveBytes().u8(1).append(active(0, 0)), new SaveBytes().u8(1, 1, 1, 0));

        assertRejected(save, "the subscription 0 is to event 0, not 1");
    }

    @Test
    void aCancelledSubscriptionListedIsRejected() {
        var save = subscriptions(
                oneEvent(),
                false,
                new SaveBytes().u8(1, SaveFormat.OBJECT_SUBSCRIPTION, 0),
                new SaveBytes().u8(1, 0, 1, 0));

        assertRejected(save, "object 0 is not an active subscription");
    }

    @Test
    void aHandlerOfAnotherTypeIsRejected() {
        var events = new SaveBytes().u8(1).append(event("e", 2));
        var save = subscriptions(
                events, false, new SaveBytes().u8(1).append(active(0, 0)), new SaveBytes().u8(1, 0, 1, 0));

        assertRejected(save, "function 0 is of type fn() where fn(i32) is expected");
    }

    @Test
    void aHandlerTypeMissingFromTheSchemaIsRejected() {
        var events = new SaveBytes().u8(1).append(event("e", 1));
        var save = subscriptions(
                events, false, new SaveBytes().u8(1).append(active(0, 0)), new SaveBytes().u8(1, 0, 1, 0));

        assertRejected(save, "the schema has no function type for the handlers of the event 'e'");
    }

    @Test
    void anOwnerBeyondTheModulesIsRejected() {
        var save = subscriptions(
                oneEvent(), false, new SaveBytes().u8(1).append(active(0, 1)), new SaveBytes().u8(1, 0, 1, 0));

        assertRejected(save, "module 1 does not exist: there are 1");
    }

    @Test
    void listsOutOfOrderAreRejected() {
        var owners = subscriptions(
                oneEvent(),
                true,
                new SaveBytes().u8(2).append(active(0, 1)).append(active(0, 0)),
                new SaveBytes().u8(1, 0, 2, 0, 1));
        var events = subscriptions(
                twoEvents(),
                false,
                new SaveBytes().u8(2).append(active(1, 0)).append(active(0, 0)),
                new SaveBytes().u8(2, 1, 1, 0, 0, 1, 1));

        assertRejected(owners, "the list is not in dispatch order");
        assertRejected(events, "the lists are not in increasing event order");
    }

    // V11: references typed.

    @Test
    void aReferenceWhoseTypeDiffersFromItsObjectsIsRejected() {
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 1, 0, 0);
        var save =
                save(schema(types(list(2), list(3), i32(), f32())), module(0, 1), objects, new SaveBytes().u8(1, 0, 0));

        assertRejected(save, "object 0 is of type List<f32> where List<i32> is expected");
    }

    @Test
    void aListWhereAMapIsExpectedIsRejected() {
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 1, 0, 0);
        var save = save(schema(types(map(2, 2), list(2), i32())), module(0), objects, new SaveBytes().u8(1, 0));

        assertRejected(save, "object 0 is a list where Map<i32, i32> is expected");
        var mapAsList = save(
                schema(types(map(1, 1), i32())),
                module(0),
                new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0, 0),
                new SaveBytes().u8(1, 0));
        assertRejected(mapAsList, "the type of a list is Map<i32, i32>");
    }

    @Test
    void aFunctionValueOfAnotherFunctionTypeIsRejected() {
        var functions = new SaveBytes().u8(1).append(namedFunction("m", "f", 1));
        var save = save(
                schema(types(function(-1), function(2), i32()), functions, new SaveBytes().u8(0)),
                module(0),
                new SaveBytes().u8(0),
                new SaveBytes().u8(1, 0));

        assertRejected(save, "function 0 is of type fn() -> i32 where fn() is expected");
    }

    @Test
    void capturesOnANamedFunctionAreRejected() {
        var functions = new SaveBytes().u8(1).append(namedFunction("m", "f", 0));
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_FUNCTION, 0).i32(5);
        var save = save(
                schema(types(function(-1), i32()), functions, new SaveBytes().u8(0)),
                module(0),
                objects,
                new SaveBytes().u8(0, 0));

        assertRejected(save, "(OBJECTS): 4 bytes are left after the content");
    }

    @Test
    void theConstantOfALambdaWithCapturesIsRejected() {
        var functions =
                new SaveBytes().u8(2).append(namedFunction("m", "make", 0)).append(lambda("m", 0, 0, 1));
        var save = save(
                schema(types(function(-1), i32()), functions, new SaveBytes().u8(0)),
                module(0),
                new SaveBytes().u8(0),
                new SaveBytes().u8(5, 0));

        assertRejected(save, "function 1 has captures: it has no constant");
    }

    @Test
    void aMalformedFunctionReferenceIsRejected() {
        var functions = new SaveBytes().u8(1).append(namedFunction("m", "f", 0));
        var save = save(
                schema(types(function(-1)), functions, new SaveBytes().u8(0)),
                module(0),
                new SaveBytes().u8(0),
                new SaveBytes().u8(3, 0));

        assertRejected(save, "a malformed function reference");
    }

    @Test
    void aBadFunctionTableIsRejected() {
        assertRejected(functionTable(lambda("m", 0, 0)), "the enclosing function 0 does not come before function 0");
        assertRejected(
                functionTable(namedFunction("m", "f", 0), lambda("m", 1, 0)),
                "the enclosing function 1 does not come before function 1");
        assertRejected(
                functionTable(namedFunction("m", "f", 0), lambda("n", 0, 0)),
                "a lambda of module 'n' in a function of module 'm'");
        assertRejected(functionTable(namedFunction("m", "f", 1)), "the type of a function is i32");
        var named = new SaveBytes()
                .u8(SaveFormat.FUNCTION_NAMED)
                .string("m")
                .string("f")
                .u8(1, 0)
                .i64(0)
                .u8(0);
        assertRejected(functionTable(namedFunction("m", "f", 0), named), "only a lambda has an enclosing function");
        var orphan = new SaveBytes()
                .u8(SaveFormat.FUNCTION_LAMBDA)
                .string("m")
                .string("<lambda>")
                .u8(0, 0)
                .i64(0)
                .u8(0, 0);
        assertRejected(functionTable(orphan), "a lambda without an enclosing function");
    }

    private static byte[] functionTable(SaveBytes... entries) {
        var functions = new SaveBytes().varint(entries.length);
        for (var entry : entries) {
            functions.append(entry);
        }
        return save(
                schema(types(function(-1), i32()), functions, new SaveBytes().u8(0)),
                new SaveBytes().u8(0),
                new SaveBytes().u8(0),
                new SaveBytes().u8(0));
    }

    @Test
    void javaValuesMustExistBeNonNullWhereRequiredAndBeReferenced() {
        var item = types(declaredClass("Item", false));
        assertRejected(withRoots(item, new int[] {0}, new SaveBytes().u8(0)), "a null where the type is not nullable");
        assertRejected(
                withRoots(types(declaredClass("Item", false)), new int[] {0}, new SaveBytes().u8(5)),
                "Java value 4 does not exist: there are 0");
        var enums = new SaveBytes()
                .append(types(declaredClass("Dir", true)))
                .hex("00 00 00 01")
                .string("Dir");
        var java = new SaveBytes().u8(1, SaveFormat.JAVA_ENUM, 0).string("NORTH");
        var unreferenced = new SaveFileBuilder()
                .section(SaveFormat.SECTION_SCHEMA, enums)
                .section(SaveFormat.SECTION_MODULES, module(0))
                .section(SaveFormat.SECTION_JAVA, java)
                .section(SaveFormat.SECTION_ROOTS, new SaveBytes().u8(0, 0))
                .build();
        assertRejected(unreferenced, "(JAVA): Java value 0 is not referenced");
    }

    // V12: tags, bools, null, binding host variables, fieldless structs.

    @Test
    void aBoolOf2IsRejected() {
        assertRejected(
                withRoots(types(bool()), new int[] {0}, new SaveBytes().u8(2)), "a bool byte is 2: it must be 0 or 1");
    }

    @Test
    void aTagBeyondTheVariantsIsRejected() {
        assertRejected(
                withRoots(types(sum("m.E", -1, -1)), new int[] {0}, new SaveBytes().u8(2)),
                "the tag 2 is beyond the 2 variants");
        assertRejected(
                withRoots(types(option(1), i32()), new int[] {0}, new SaveBytes().u8(2)),
                "the tag 2 is beyond the 2 variants");
    }

    @Test
    void aFieldlessStructByteOf1IsRejected() {
        assertRejected(
                withRoots(types(struct("Marker")), new int[] {0}, new SaveBytes().u8(1)),
                "the byte of a struct without fields is 1: it must be 0");
    }

    @Test
    void aUnitByteOf1IsRejected() {
        assertRejected(
                withRoots(types(option(1), SaveParts.unit()), new int[] {0}, new SaveBytes().u8(0, 1)),
                "the byte of a value of () is 1: it must be 0");
        assertAccepted(withRoots(types(option(1), SaveParts.unit()), new int[] {0}, new SaveBytes().u8(0, 0)));
    }

    @Test
    void aNullStringWhereNoneIsAllowedIsRejected() {
        assertRejected(withRoots(types(string()), new int[] {0}, new SaveBytes().u8(0)), "a string is null");
        assertAccepted(withRoots(types(SaveParts.nullableString()), new int[] {0}, new SaveBytes().u8(0)));
    }

    @Test
    void aHostVariableSavedOrNotAgainstItsTypeIsRejected() {
        var notSaved = new SaveFileBuilder()
                .section(SaveFormat.SECTION_SCHEMA, schema(types(i32())))
                .section(
                        SaveFormat.SECTION_HOST,
                        new SaveBytes().u8(1).string("p").u8(0, 0))
                .build();
        var saved = new SaveFileBuilder()
                .section(SaveFormat.SECTION_SCHEMA, schema(types(declaredClass("Item", false))))
                .section(
                        SaveFormat.SECTION_HOST,
                        new SaveBytes().u8(1).string("p").u8(0, 1))
                .build();

        assertRejected(notSaved, "the value of a host variable of a script-value type is not saved");
        assertRejected(saved, "the value of a host variable of a Java type is saved");
    }

    // Names unique in their tables.

    @Test
    void repeatedNamesAreRejected() {
        var modules = new SaveBytes().u8(2).string("m").u8(0).string("m").u8(0);
        assertRejected(
                new SaveFileBuilder()
                        .section(SaveFormat.SECTION_MODULES, modules)
                        .build(),
                "(MODULES, module 1): the module 'm' appears twice");
        var variables = new SaveBytes()
                .u8(1)
                .string("m")
                .u8(2)
                .string("v")
                .u8(1, 0)
                .string("v")
                .u8(1, 0);
        assertRejected(
                save(schema(types(i32())), variables, new SaveBytes().u8(0), new SaveBytes().u8(0)),
                "the variable 'v' appears twice");
        var hosts = new SaveBytes().u8(2).string("p").u8(0, 1).string("p").u8(0, 1);
        assertRejected(
                new SaveFileBuilder()
                        .section(SaveFormat.SECTION_SCHEMA, schema(types(i32())))
                        .section(SaveFormat.SECTION_HOST, hosts)
                        .section(
                                SaveFormat.SECTION_ROOTS,
                                new SaveBytes().i32(1).i32(2).u8(0))
                        .build(),
                "the host variable 'p' appears twice");
        assertRejected(
                save(
                        schema(
                                types(i32()),
                                new SaveBytes().u8(0),
                                new SaveBytes().u8(2).append(event("e")).append(event("e"))),
                        new SaveBytes().u8(0),
                        new SaveBytes().u8(0),
                        new SaveBytes().u8(0)),
                "the event 'e' appears twice");
    }

    // Reserved and identity-mode encodings.

    @Test
    void coroutinesAreRejectedInFormat1() {
        assertRejected(
                listVariable(new SaveBytes().u8(1, SaveFormat.OBJECT_COROUTINE, 0), new SaveBytes().u8(1)),
                "a coroutine object: no format saves one");
        assertRejected(
                new SaveFileBuilder()
                        .section(SaveFormat.SECTION_COROUTINES, new SaveBytes().u8(1))
                        .build(),
                "1 coroutines: format 1 saves none");
    }

    @Test
    void identityModeEncodingsAreRejected() {
        var java = new SaveFileBuilder()
                .section(SaveFormat.SECTION_JAVA, new SaveBytes().u8(1, 2, 0, 0))
                .build();
        assertRejected(java, "an entry of a reload's identity table, which only a reload reads");
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_SUBSCRIPTION, 2, 0, 0, 1, 0);
        var save = subscriptions(oneEvent(), false, objects, new SaveBytes().u8(1, 0, 1, 0));
        assertRejected(save, "a subscription kept by identity, which only a reload reads");
    }

    // Host arrays.

    @Test
    void aHostArrayWithBadColumnsIsRejectedAndOneOfAFieldlessStructAccepted() {
        var noColumn = new SaveBytes().u8(1).string("h").varint(1000).u8(0);
        assertAccepted(new SaveFileBuilder()
                .section(SaveFormat.SECTION_HOST_ARRAYS, noColumn)
                .build());
        var badKind = new SaveBytes().u8(1).string("h").u8(1, 1).string("x").u8(3, 0);
        assertRejected(
                new SaveFileBuilder()
                        .section(SaveFormat.SECTION_HOST_ARRAYS, badKind)
                        .build(),
                "a host array column of kind 3");
        var twice = new SaveBytes()
                .u8(1)
                .string("h")
                .u8(1, 2)
                .string("x")
                .u8(2, 1)
                .string("x")
                .u8(2, 0);
        assertRejected(
                new SaveFileBuilder()
                        .section(SaveFormat.SECTION_HOST_ARRAYS, twice)
                        .build(),
                "the column 'x' appears twice");
    }

    /// Nesting found through types finished already: listed innermost first, 33 levels never fill the work list,
    /// and the depth itself is refused.
    @Test
    void thirtyThreeLevelsListedInnermostFirstAreRejected() {
        var entries = new ArrayList<SaveBytes>();
        entries.add(i32());
        for (var level = 1; level <= 33; level++) {
            entries.add(struct("m.S" + level, level - 1));
        }
        var save = withRoots(types(entries.toArray(SaveBytes[]::new)), new int[0], new SaveBytes());

        assertRejected(save, "types nest 33 levels deep; the limit is 32");
    }

    @Test
    void aSumOfMoreThan256VariantsIsRejected() {
        var variants = new int[257];
        Arrays.fill(variants, -1);

        assertRejected(
                withRoots(types(sum("m.E", variants)), new int[0], new SaveBytes()), "257 variants: the limit is 256");
    }

    @Test
    void badFunctionEntriesAreRejected() {
        var unknownKind =
                new SaveBytes().u8(4).string("m").string("f").u8(0, 0).i64(0).u8(0);
        var largeOrdinal = new SaveBytes()
                .u8(SaveFormat.FUNCTION_NAMED)
                .string("m")
                .string("f")
                .u8(0)
                .varint(1L << 31);
        largeOrdinal.i64(0).u8(0);
        var globalPath = new SaveBytes()
                .u8(SaveFormat.FUNCTION_GLOBAL_PATH)
                .string("m")
                .string("spawn")
                .u8(0, 0)
                .i64(0)
                .u8(0);
        var twoCaptures = new SaveBytes()
                .u8(SaveFormat.FUNCTION_LAMBDA)
                .string("m")
                .string("<lambda>")
                .u8(1, 0)
                .i64(0)
                .u8(0, 2)
                .string("c")
                .u8(1)
                .string("c")
                .u8(1);

        assertRejected(functionTable(unknownKind), "unknown function kind 4");
        assertRejected(functionTable(largeOrdinal), "an ordinal of 2147483648 is above the maximum");
        assertRejected(functionTable(globalPath, lambda("m", 0, 0)), "a global path cannot enclose a lambda");
        assertRejected(functionTable(namedFunction("m", "f", 0), twoCaptures), "the capture 'c' appears twice");
    }

    @Test
    void aSubscriptionLeafNamingAListIsRejected() {
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 1, 0, 0);
        var save = save(schema(types(subscription(), list(2), i32())), module(0), objects, new SaveBytes().u8(0, 0));

        assertRejected(save, "object 0 is a list where a subscription is expected");
    }

    @Test
    void aHostArrayNamedTwiceIsRejected() {
        var twice = new SaveBytes().u8(2).string("h").u8(0, 0).string("h").u8(0, 0);

        assertRejected(
                new SaveFileBuilder()
                        .section(SaveFormat.SECTION_HOST_ARRAYS, twice)
                        .build(),
                "the host array 'h' appears twice");
    }

    @Test
    void aSaveWithoutSectionsIsRejected() {
        var save = new SaveBytes()
                .raw(SaveFormat.magic())
                .i32(SaveFormat.VERSION)
                .i32(0)
                .toByteArray();

        assertRejected(
                SaveFileBuilder.withCrc(save), "invalid save at byte 12 (SCHEMA): the save ends before the section");
    }

    @Test
    void aFunctionLeafNamingAnotherKindOfObjectOrNoFunctionIsRejected() {
        var functions = new SaveBytes().u8(1).append(namedFunction("m", "f", 0));
        var listAsFunction = save(
                schema(types(function(-1), list(2), i32()), functions, new SaveBytes().u8(0)),
                module(0),
                new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 1, 0, 0),
                new SaveBytes().u8(0, 0));
        var missing = save(
                schema(
                        types(function(-1)),
                        new SaveBytes().u8(1).append(namedFunction("m", "f", 0)),
                        new SaveBytes().u8(0)),
                module(0),
                new SaveBytes().u8(0),
                new SaveBytes().u8(5, 0));

        assertRejected(listAsFunction, "object 0 is a list where a function value is expected");
        assertRejected(missing, "function 1 does not exist: there are 1");
    }

    /// 2,048 colliding struct keys of 30 fields, alike but for the last two (whose `31 × a + b` is equal), pay
    /// for every field they compare (V9, R2-S8).
    @Test
    void collidingStructKeysPayForEachFieldTheyCompare() {
        var count = 2_048;
        var fieldCount = 30;
        var fields = new int[fieldCount];
        Arrays.fill(fields, 2);
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_MAP, 0, 0).varint(count);
        for (var field = 0; field < fieldCount - 2; field++) {
            objects.raw(new byte[count * Integer.BYTES]);
        }
        for (var entry = 0; entry < count; entry++) {
            objects.i32(entry);
        }
        for (var entry = 0; entry < count; entry++) {
            objects.i32(-31 * entry);
        }
        objects.raw(new byte[count * Integer.BYTES]);
        var mapTypes = types(map(1, 2), struct("m.K", fields), i32());

        assertRejected(
                save(schema(mapTypes), module(0), objects, new SaveBytes().u8(1, 0)),
                "map with pathological key collisions");
    }

    // Beyond the rules: what the file names is never loaded, and nested sums cost their bytes.

    /// Elements of no width cost nothing to claim: a list's values take a byte each at least, so a million
    /// fieldless structs without their bytes are rejected; a host array of a fieldless struct has no column, and
    /// its length, the largest, allocates nothing at parse.
    @Test
    void zeroWidthElementsCannotClaimMemory() {
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0).varint(1_000_000);
        var save = save(schema(types(list(1), struct("Marker"))), module(0), objects, new SaveBytes().u8(1, 0));
        var widest = new SaveBytes()
                .u8(1)
                .string("h")
                .varint(ColumnStorage.maximumLength())
                .u8(0);

        assertRejected(save, "1000000 elements need 1000000 bytes, 0 are left");
        assertAccepted(new SaveFileBuilder()
                .section(SaveFormat.SECTION_HOST_ARRAYS, widest)
                .build());
    }

    /// Types may refer forward and to themselves through a collection; function entries may not.
    @Test
    void typesReferForwardButFunctionsOnlyBackward() {
        assertAccepted(withRoots(types(list(1), struct("m.Node", 0)), new int[] {0}, new SaveBytes().u8(0)));
        assertAccepted(withRoots(types(struct("m.Node", 1), list(0)), new int[0], new SaveBytes()));
        assertRejected(
                functionTable(namedFunction("m", "f", 0), lambda("m", 2, 0), lambda("m", 0, 0)),
                "the enclosing function 2 does not come before function 1");
    }

    /// A checksum is no proof of form: garbage behind a valid header and checksum is rejected by the reader.
    @Test
    void aValidChecksumOverGarbageIsRejected() {
        var random = new Random(7);
        for (var length = 0; length < 64; length++) {
            var garbage = new byte[length];
            random.nextBytes(garbage);
            var save = new SaveBytes()
                    .raw(SaveFormat.magic())
                    .i32(SaveFormat.VERSION)
                    .raw(garbage)
                    .i32(0)
                    .toByteArray();

            ParseOracle.rejected(SaveFileBuilder.withCrc(save));
        }
    }

    /// The file's own varints and strings need not be canonical: an overlong varint within five bytes and a
    /// string written twice instead of referred back to are accepted (canonical bytes are a guarantee of the
    /// writer, not a rule of the reader).
    @Test
    void nonCanonicalVarintsAndStringsAreAccepted() {
        var modules = new SaveBytes().paddedVarint(1, 5).string("m").paddedVarint(2, 3);
        modules.string("a").u8(1).paddedVarint(0, 5).string("b").u8(1).u8(0);
        var save = save(
                schema(types(i32())),
                modules,
                new SaveBytes().u8(0),
                new SaveBytes().i32(1).i32(2).u8(0));

        assertAccepted(save);
    }

    @Test
    void anOpaqueTypeNamingARuntimeClassParsesWithoutLoadingIt() {
        assertAccepted(withRoots(types(opaqueClass("java.lang.Runtime")), new int[0], new SaveBytes()));
    }

    /// 31 nested two-variant sums, each variant holding the next: a layout of slots per variant would give each
    /// value 2^31 leaves. A list of a million of them parses in work and memory linear in its bytes (B1, FMT5),
    /// and the same list one byte short is rejected as cheaply. The restore of such a list is shown on a thousand
    /// elements, to keep within the build's time.
    @Test
    void thirtyOneNestedSumsWithAMillionElementsParseInLinearWorkAndMemory() {
        var count = 1_000_000;
        var save = nestedSums(count);
        assertThat(WorkMeter.measure(save.length, () -> ParseOracle.parse(save)).result())
                .isNull();
        assertAccepted(nestedSums(1_000));
        // The list without its last byte, behind a valid checksum.
        var cut = SaveFileBuilder.of(save);
        var objects = cut.section(SaveFormat.SECTION_OBJECTS);
        cut.section(SaveFormat.SECTION_OBJECTS, Arrays.copyOf(objects, objects.length - 1));
        assertRejected(cut.build(), "1000000 i32 values need 4000000 bytes, 3999999 are left");
    }

    /// The save of a list of `count` values of 31 nested two-variant sums, each variant holding the next.
    private static byte[] nestedSums(int count) {
        var depth = 31;
        var entries = new ArrayList<SaveBytes>();
        entries.add(list(1));
        for (var level = 0; level < depth; level++) {
            entries.add(sum("m.E" + level, level + 2, level + 2));
        }
        entries.add(i32());
        var objects = new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0).varint(count);
        for (var level = 0; level < depth; level++) {
            objects.raw(new byte[count]);
        }
        objects.raw(new byte[count * Integer.BYTES]);
        return save(schema(types(entries.toArray(SaveBytes[]::new))), module(0), objects, new SaveBytes().u8(1, 0));
    }

    // Coroutines (milestone 10 design 6.3): each row changes one thing in the save of a VM running coroutines.

    @Test
    void theCoroutineSaveTheRowsChangeIsAccepted() {
        assertAccepted(COROUTINES.save());
        var timer = COROUTINES.entry("timer");
        assertAccepted(
                COROUTINES.withEntry(timer, COROUTINES.entries().get(timer).withDeadline(Double.POSITIVE_INFINITY)));
    }

    @Test
    void aStateIndexOutOfRangeIsRejected() {
        var plain = COROUTINES.entry("plain");
        assertRejected(
                COROUTINES.withEntry(plain, COROUTINES.entries().get(plain).withState(5)),
                "state 5 does not exist: there are 1");
    }

    @Test
    void theValuesOfAnotherStatesLiveSetAreRejected() {
        var twice = COROUTINES.entry("twice");
        var entry = COROUTINES.entries().get(twice);
        assertThat(entry.state()).isEqualTo(1);
        var secondState = new ArrayList<>(entry.values());
        secondState.add(CoroutineSaves.i32(4));
        assertRejected(
                COROUTINES.withEntry(twice, entry.withValues(secondState)),
                "(COROUTINES): 4 bytes are left after the content");
        assertRejected(COROUTINES.withEntry(twice, entry.withState(2)), "1 i32 values need 4 bytes, 0 are left");
    }

    @Test
    void aFrameWhoseParameterIsNotTheFunctionTypesIsRejected() {
        var child = COROUTINES.description("child");
        var string = COROUTINES.schema().types().indexOf(new SavedType.Simple(SaveFormat.TYPE_STRING));
        assertThat(string).isNotNegative();
        assertRejected(
                COROUTINES.withOtherFingerprint(
                        "child",
                        child.withVariable(0, child.variables().getFirst().withType(string))),
                "the frame variable 0 is not the parameter of the function type");
        assertRejected(
                COROUTINES.withOtherFingerprint("child", child.withVariables(List.of())),
                "0 frame variables, fewer than the 1 parameters");
    }

    @Test
    void loopCountersMustHoldALiveCollectionAndHaveAKnownRole() {
        var walk = COROUTINES.description("walk");
        var counter = walk.counter();
        var held = (int) walk.variables().get(counter).held();
        var state = walk.states().getFirst();
        var live = new ArrayList<>(state.live());
        live.remove(Long.valueOf(held));
        assertRejected(
                COROUTINES.withOtherFingerprint(
                        "walk", walk.withState(0, new CoroutineSaves.State(state.form(), state.callee(), live))),
                "holds the loop counter " + counter + " without its held collection");
        var i32 = walk.variables().get(counter).type();
        assertRejected(
                COROUTINES.withOtherFingerprint(
                        "walk",
                        walk.withVariable(held, walk.variables().get(held).withType(i32))),
                "the loop counter " + counter + " holds the frame variable " + held
                        + ", which is no collection its loop can hold");
        assertRejected(
                COROUTINES.withOtherFingerprint(
                        "walk",
                        walk.withVariable(counter, walk.variables().get(counter).withRole(3, held))),
                "unknown frame variable role 3");
    }

    @Test
    void unknownStatusesWaitsAndFormsAreRejected() {
        var plain = COROUTINES.entry("plain");
        assertRejected(
                COROUTINES.withEntry(plain, COROUTINES.entries().get(plain).withStatus(4)),
                "unknown coroutine status 4");
        assertRejected(
                COROUTINES.withEntry(plain, COROUTINES.entries().get(plain).withWait(4)), "unknown wait 4");
        var description = COROUTINES.description("plain");
        var state = description.states().getFirst();
        assertRejected(
                COROUTINES.withOtherFingerprint(
                        "plain", description.withState(0, new CoroutineSaves.State(5, state.callee(), state.live()))),
                "unknown state form 5");
    }

    @Test
    void joinsMustNameAnotherEntryWithAnOwnedFlag() {
        var watcher = COROUTINES.entry("watcher");
        var entry = COROUTINES.entries().get(watcher);
        assertRejected(COROUTINES.withEntry(watcher, entry.withJoin(watcher, 0)), "a coroutine joins itself");
        assertRejected(
                COROUTINES.withEntry(watcher, entry.withJoin(entry.joined(), 2)),
                "an owned byte is 2: it must be 0 or 1");
    }

    @Test
    void aWaitMustSuitTheFormOfItsState() {
        var owner = COROUTINES.entry("owner");
        var ownerEntry = COROUTINES.entries().get(owner);
        assertRejected(
                COROUTINES.withEntry(owner, ownerEntry.withWait(SaveFormat.WAIT_NEXT)),
                "the wait 0 does not suit the form of state 1");
        assertRejected(
                COROUTINES.withEntry(owner, ownerEntry.withJoin(COROUTINES.entry("other"), 1)),
                "is no child the owner's state can join");
        var watcher = COROUTINES.entry("watcher");
        var watcherEntry = COROUTINES.entries().get(watcher);
        assertRejected(
                COROUTINES.withEntry(watcher, watcherEntry.withJoin(watcherEntry.joined(), 1)),
                "the wait 2 does not suit the form of state 1");
    }

    @Test
    void aLoopCounterOutsideItsCollectionIsRejected() {
        var walk = COROUTINES.entry("walk");
        var entry = COROUTINES.entries().get(walk);
        var description = COROUTINES.description("walk");
        var index = description.states().getFirst().live().indexOf((long) description.counter());
        assertRejected(
                COROUTINES.withEntry(walk, entry.withValue(index, CoroutineSaves.i32(-5))),
                "is -5, outside its collection of 3");
        assertRejected(
                COROUTINES.withEntry(walk, entry.withValue(index, CoroutineSaves.i32(Integer.MAX_VALUE))),
                "is 2147483647, outside its collection of 3");
    }

    @Test
    void aStartingModuleOutOfRangeIsRejected() {
        var plain = COROUTINES.entry("plain");
        assertRejected(
                COROUTINES.withEntry(plain, COROUTINES.entries().get(plain).withModule(5)),
                "module 5 does not exist: there are 1");
    }

    @Test
    void aChildHasAtMostOneOwnerAndAResultExactlyOne() {
        var second = COROUTINES.entry("owner", 1);
        var firstChild = COROUTINES.entries().get(COROUTINES.entry("owner")).joined();
        assertRejected(
                COROUTINES.withEntry(second, COROUTINES.entries().get(second).withJoin(firstChild, 1)),
                "the coroutine " + firstChild + " has two owners");
        var other = COROUTINES.entry("other");
        var result = new CoroutineSaves.Entry(
                SaveFormat.COROUTINE_RESULT,
                COROUTINES.entries().get(other).function(),
                0,
                0,
                0,
                0,
                0,
                0,
                0,
                List.of(CoroutineSaves.i32(2)));
        assertRejected(
                COROUTINES.withEntry(other, result), "the coroutine " + other + " holds a result but has no owner");
    }

    @Test
    void deadlinesClockAndTicksMustBeInRange() {
        var timer = COROUTINES.entry("timer");
        var entry = COROUTINES.entries().get(timer);
        assertRejected(
                COROUTINES.withEntry(timer, entry.withDeadline(Double.NaN)),
                "the deadline NaN is not a non-negative time");
        assertRejected(
                COROUTINES.withEntry(timer, entry.withDeadline(-1)), "the deadline -1.0 is not a non-negative time");
        assertRejected(
                COROUTINES.with(Double.doubleToRawLongBits(Double.NaN), COROUTINES.tick(), COROUTINES.entries()),
                "the clock NaN is not a finite, non-negative number");
        assertRejected(
                COROUTINES.with(COROUTINES.clockBits(), 1L << 62, COROUTINES.entries()),
                "the tick 4611686018427387904 is out of range");
        var plain = COROUTINES.entry("plain");
        assertRejected(
                COROUTINES.withEntry(plain, COROUTINES.entries().get(plain).withSuspendedTick(COROUTINES.tick() + 1)),
                "the suspension tick 1 is after the saved tick");
    }

    @Test
    void aWaitMustSuitTheClock() {
        var timer = COROUTINES.entry("timer");
        var timerEntry = COROUTINES.entries().get(timer);
        assertRejected(
                COROUTINES.withEntry(
                        timer, timerEntry.withWait(SaveFormat.WAIT_TICK).withTickDeadline(10)),
                "a wait for a tick on a clock in seconds");
        var timed = TICKS.entry("timed");
        var timedEntry = TICKS.entries().get(timed);
        assertRejected(
                TICKS.withEntry(
                        timed, timedEntry.withWait(SaveFormat.WAIT_SECONDS).withDeadline(1)),
                "a wait for seconds on a clock in ticks");
        var counted = TICKS.entry("counted");
        var countedEntry = TICKS.entries().get(counted);
        assertRejected(
                TICKS.withEntry(
                        counted, countedEntry.withWait(SaveFormat.WAIT_JOIN).withJoin(timed, 0)),
                "the wait 2 does not suit the form of state 1");
    }

    @Test
    void theClockInTicksMustBeInRange() {
        assertAccepted(TICKS.save());
        assertRejected(
                TICKS.with(TICKS.clockBits(), TICKS.tick(), 1L << (Integer.SIZE - 1), TICKS.entries()),
                "the clock's 2147483648 ticks per second are out of range");
        assertRejected(
                TICKS.with(Double.doubleToRawLongBits(1), TICKS.tick(), TICKS.ticksPerSecond(), TICKS.entries()),
                "a clock in ticks has a time of 1.0 seconds");
        var counted = TICKS.entry("counted");
        var entry = TICKS.entries().get(counted);
        assertRejected(
                TICKS.withEntry(counted, entry.withTickDeadline(entry.suspendedTick())),
                "the tick deadline " + entry.suspendedTick() + " is not after the suspension tick "
                        + entry.suspendedTick());
        assertRejected(
                TICKS.withEntry(counted, entry.withTickDeadline(Long.MIN_VALUE)),
                "the tick deadline " + Long.MIN_VALUE + " is not after the suspension tick");
    }

    @Test
    void format2KnowsNoClockInTicks() {
        assertAccepted(CoroutineSaves.asFormat2(COROUTINES.save()));
        var timer = COROUTINES.entry("timer");
        var timerEntry = COROUTINES.entries().get(timer);
        assertRejected(
                CoroutineSaves.asFormat2(COROUTINES.withEntry(
                        timer, timerEntry.withWait(SaveFormat.WAIT_TICK).withTickDeadline(10))),
                "a wait for a tick on a clock in seconds");
        var description = COROUTINES.description("plain");
        var state = description.states().getFirst();
        assertRejected(
                CoroutineSaves.asFormat2(COROUTINES.withOtherFingerprint(
                        "plain",
                        description.withState(
                                0, new CoroutineSaves.State(SaveFormat.FORM_TICKS, state.callee(), state.live())))),
                "unknown state form 4");
    }

    @Test
    void aTruncatedCoroutinesSectionIsRejected() {
        var section = COROUTINES.file().section(SaveFormat.SECTION_COROUTINES);
        var truncated = SaveFileBuilder.of(COROUTINES.save())
                .section(SaveFormat.SECTION_COROUTINES, Arrays.copyOf(section, section.length - 3))
                .build();
        assertRejected(truncated, "(COROUTINES, coroutine ");
    }
}
