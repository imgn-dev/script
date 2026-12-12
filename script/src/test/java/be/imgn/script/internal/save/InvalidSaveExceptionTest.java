package be.imgn.script.internal.save;

import static be.imgn.script.internal.save.SaveParts.bool;
import static be.imgn.script.internal.save.SaveParts.i32;
import static be.imgn.script.internal.save.SaveParts.list;
import static be.imgn.script.internal.save.SaveParts.map;
import static be.imgn.script.internal.save.SaveParts.module;
import static be.imgn.script.internal.save.SaveParts.save;
import static be.imgn.script.internal.save.SaveParts.schema;
import static be.imgn.script.internal.save.SaveParts.struct;
import static be.imgn.script.internal.save.SaveParts.sum;
import static be.imgn.script.internal.save.SaveParts.types;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/// The messages and offsets of [be.imgn.script.InvalidSaveException] (milestone 7 design 6.1), word for word: the
/// offset is that of the first byte of what is wrong, and the context names the section, the module, the object,
/// its type and the part and field being read.
class InvalidSaveExceptionTest {

    @Test
    void aBadBoolInAFieldOfAListNamesTheObjectTheTypeAndTheField() {
        var save = save(
                schema(types(list(1), struct("m.S", 2, 3), bool(), i32())),
                module(0),
                new SaveBytes()
                        .u8(1, SaveFormat.OBJECT_LIST, 0, 0, 2, 1, 2)
                        .i32(4)
                        .i32(5),
                new SaveBytes().u8(1, 0));

        var failure = ParseOracle.rejected(save);

        assertThat(failure.getMessage())
                .isEqualTo("invalid save at byte 62 (OBJECTS, object 0, List<m.S>, field 'f0'): a bool byte is 2: it"
                        + " must be 0 or 1");
        assertThat(failure.offset()).isEqualTo(62);
        assertThat(save[failure.offset()]).isEqualTo((byte) 2);
    }

    @Test
    void aTagBeyondTheVariantsPointsAtTheTag() {
        var save = save(
                schema(types(list(1), struct("m.S", 2), sum("m.E", -1, 3), i32())),
                module(0),
                new SaveBytes().u8(1, SaveFormat.OBJECT_LIST, 0, 0, 2, 0, 2),
                new SaveBytes().u8(1, 0));

        var failure = ParseOracle.rejected(save);

        assertThat(failure.getMessage())
                .isEqualTo("invalid save at byte 73 (OBJECTS, object 0, List<m.S>, field 'f0'): the tag 2 is beyond"
                        + " the 2 variants");
        assertThat(save[failure.offset()]).isEqualTo((byte) 2);
    }

    @Test
    void aRepeatedKeyPointsAtTheMapsKeys() {
        var save = save(
                schema(types(map(1, 1), i32())),
                module(0),
                new SaveBytes()
                        .u8(1, SaveFormat.OBJECT_MAP, 0, 0, 2)
                        .i32(5)
                        .i32(5)
                        .i32(1)
                        .i32(2),
                new SaveBytes().u8(1, 0));

        var failure = ParseOracle.rejected(save);

        assertThat(failure.getMessage())
                .isEqualTo("invalid save at byte 47 (OBJECTS, object 0, Map<i32, i32>, keys): the key of entry 1"
                        + " repeats an earlier key");
        assertThat(save[failure.offset()]).isEqualTo((byte) 5);
    }

    @Test
    void aBadRootNamesTheModuleTheVariableAndItsType() {
        var save = save(schema(types(bool())), module(0, 0), new SaveBytes().u8(0), new SaveBytes().u8(1, 7, 0));

        var failure = ParseOracle.rejected(save);

        assertThat(failure.getMessage())
                .isEqualTo("invalid save at byte 48 (ROOTS, module 'm', variable 'v1', bool): a bool byte is 7: it"
                        + " must be 0 or 1");
        assertThat(save[failure.offset()]).isEqualTo((byte) 7);
    }

    @Test
    void framingFailuresHaveNoContext() {
        var later = new SaveFileBuilder().version(2).build();
        var damaged = new SaveFileBuilder().build();
        damaged[damaged.length - 1] ^= 1;

        assertThat(ParseOracle.rejected(new byte[3]).getMessage())
                .isEqualTo("invalid save at byte 0: not a save of imgn script");
        assertThat(ParseOracle.rejected(later).getMessage())
                .isEqualTo("this save was written in format 2; this engine reads formats up to 1");
        assertThat(ParseOracle.rejected(damaged).getMessage())
                .isEqualTo("invalid save at byte " + (damaged.length - Integer.BYTES)
                        + ": the checksum does not match; the file is damaged");
        assertThat(ParseOracle.rejected(damaged).offset()).isEqualTo(damaged.length - Integer.BYTES);
    }
}
