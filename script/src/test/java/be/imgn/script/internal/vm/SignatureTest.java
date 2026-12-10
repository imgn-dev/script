package be.imgn.script.internal.vm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.internal.semantics.BuiltinStructs;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import org.junit.jupiter.api.Test;

/// The signatures of global variables of struct types (milestone 4 design 8.3): the record class is part of the
/// signature, and messages show it.
class SignatureTest {

    @Test
    void aStructVariableShowsItsRecordClass() {
        var vec3 = BuiltinStructs.VEC3.type();

        assertThat(new VariableSignature(vec3, false, Position.class).describe())
                .isEqualTo("vec3 (record " + Position.class.getName() + ")");
        assertThat(new VariableSignature(vec3, true, Position.class).describe())
                .isEqualTo("read-only vec3 (record " + Position.class.getName() + ")");
        assertThat(new VariableSignature(BuiltinType.I32, true).describe()).isEqualTo("read-only i32");
    }

    @Test
    void twoRecordsOfOneStructGiveTwoSignatures() {
        var vec3 = BuiltinStructs.VEC3.type();

        assertThat(new VariableSignature(vec3, false, Position.class))
                .isNotEqualTo(new VariableSignature(vec3, false, OtherPosition.class))
                .isEqualTo(new VariableSignature(vec3, false, Position.class));
    }

    @Test
    void onlyAStructVariableHasARecordClass() {
        var vec3 = BuiltinStructs.VEC3.type();

        assertThatThrownBy(() -> new VariableSignature(vec3, false))
                .isExactlyInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new VariableSignature(BuiltinType.F32, false, Position.class))
                .isExactlyInstanceOf(IllegalArgumentException.class);
    }

    /// A record of `vec3`.
    record Position(float x, float y, float z) {}

    /// Another record of `vec3`.
    record OtherPosition(float x, float y, float z) {}
}
