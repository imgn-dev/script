package be.imgn.script.internal.save.evolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.imgn.script.Engine;
import be.imgn.script.Migration;
import be.imgn.script.Mismatch;
import be.imgn.script.Resolution;
import be.imgn.script.SavedVm;
import be.imgn.script.Source;
import be.imgn.script.StateMismatchException;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.internal.runtime.support.FunctionValue;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32C;
import org.junit.jupiter.api.Test;

/// B4 (milestone 7 design 7.2, R2-S3): a saved lambda value binds only to a current lambda with the same capture
/// names, whatever its fingerprint says, since a file can copy a fingerprint; a capture whose type changed is
/// asked as a field of the lambda. Each save here has the fingerprint of the current lambda written over its own.
class CaptureCheckTest {

    private static final String SAVED = """
            m:
            fn make(a: i32, b: i32) -> fn() -> i32 { return fn() => a + b; }
            var f = make(1, 2);
            """;

    private static final int TRAILER = 4;
    private static final int BYTE_MASK = 0xFF;

    private final Engine engine = Evolution.engine();

    /// Returns a save of [#SAVED] whose lambda has the fingerprint of the lambda of `current`.
    private byte[] saveWithFingerprintOf(String current) {
        var bytes = Evolution.save(engine, SAVED);
        var saved = littleEndian(fingerprintOf(SAVED));
        var copied = littleEndian(fingerprintOf(current));
        var at = indexOf(bytes, saved);
        System.arraycopy(copied, 0, bytes, at, copied.length);
        var crc = new CRC32C();
        crc.update(bytes, 0, bytes.length - TRAILER);
        var value = (int) crc.getValue();
        for (var index = 0; index < TRAILER; index++) {
            bytes[bytes.length - TRAILER + index] = (byte) (value >>> (Byte.SIZE * index));
        }
        return bytes;
    }

    private long fingerprintOf(String module) {
        var vm = engine.newVm(_ -> {});
        var source = Source.of("m.script", module.substring(module.indexOf(':') + 1));
        var compiled = engine.compileAll(List.of(source), vm.definitions()).getFirst();
        var schema = Objects.requireNonNull(
                ApiAccess.factory().compilationResultOf(compiled).stateSchema());
        return schema.lambdas().getFirst().identity().fingerprint();
    }

    private static byte[] littleEndian(long value) {
        var bytes = new byte[Long.BYTES];
        for (var index = 0; index < Long.BYTES; index++) {
            bytes[index] = (byte) (value >>> (Byte.SIZE * index));
        }
        return bytes;
    }

    private static int indexOf(byte[] bytes, byte[] part) {
        for (var at = 0; at <= bytes.length - part.length; at++) {
            var found = true;
            for (var index = 0; index < part.length && found; index++) {
                found = (bytes[at + index] & BYTE_MASK) == (part[index] & BYTE_MASK);
            }
            if (found) {
                return at;
            }
        }
        throw new IllegalStateException("the fingerprint is not in the save");
    }

    @Test
    void aLambdaWithTheSameCapturesBinds() {
        var state = Evolution.decode(engine, Evolution.save(engine, SAVED), Migration.DEFAULT, SAVED);

        var value = (FunctionValue)
                state.modules().getFirst().variables().getFirst().scalars()[0];
        assertThat(value.intCapture(0)).isEqualTo(1);
        assertThat(value.intCapture(1)).isEqualTo(2);
        assertThat(value.slot().identity().displayText()).isEqualTo("make.<lambda>");
    }

    @Test
    void aSavedValueThatOmitsACaptureIsAFunctionMissing() {
        var current = "m:\nfn make(a: i32, b: i32) -> fn() -> i32 { let c = a; return fn() => a + b + c; }\n"
                + "var f = make(0, 0);";

        assertThatThrownBy(() -> Evolution.decode(engine, saveWithFingerprintOf(current), Migration.DEFAULT, current))
                .isInstanceOf(StateMismatchException.class)
                .hasMessageEndingWith(
                        "function 'm.make.<lambda>' of type 'fn() -> i32' captures differ, held at 'm.f'");
    }

    @Test
    void aSavedValueThatAddsACaptureIsAFunctionMissing() {
        var current = "m:\nfn make(a: i32, b: i32) -> fn() -> i32 { return fn() => a; }\nvar f = make(0, 0);";

        assertThatThrownBy(() -> Evolution.decode(engine, saveWithFingerprintOf(current), Migration.DEFAULT, current))
                .isInstanceOf(StateMismatchException.class)
                .hasMessageEndingWith(
                        "function 'm.make.<lambda>' of type 'fn() -> i32' captures differ, held at 'm.f'");
    }

    @Test
    void aSavedValueWhoseCaptureIsNamedOtherwiseIsAFunctionMissing() {
        var current = "m:\nfn make(a: i32, c: i32) -> fn() -> i32 { return fn() => a + c; }\nvar f = make(0, 0);";

        assertThatThrownBy(() -> Evolution.decode(engine, saveWithFingerprintOf(current), Migration.DEFAULT, current))
                .isInstanceOf(StateMismatchException.class)
                .hasMessageEndingWith(
                        "function 'm.make.<lambda>' of type 'fn() -> i32' captures differ, held at 'm.f'");
    }

    @Test
    void aCaptureWhoseTypeChangedIsAskedAsAFieldOfTheLambda() {
        var current = """
                m:
                fn make(a: i32, n: i32) -> fn() -> i32 { let b = 0.5; return fn() => if b > 0.0 { a + 1 } else { a }; }
                var f = make(0, 0);
                """;
        var bytes = saveWithFingerprintOf(current);

        assertThatThrownBy(() -> Evolution.decode(engine, bytes, Migration.DEFAULT, current))
                .isInstanceOf(StateMismatchException.class)
                .hasMessageEndingWith("field 'm.make.<lambda>.b' was of type 'i32' and is now of type 'f32'");
        var state = Evolution.decode(engine, bytes, _ -> Resolution.convert(value -> (Integer) value * 2.0f), current);

        var value = (FunctionValue)
                state.modules().getFirst().variables().getFirst().scalars()[0];
        assertThat(value.intCapture(0)).isEqualTo(1);
        assertThat(value.floatCapture(0)).isEqualTo(4.0f);
        assertThat(state.report()).containsExactly(new Mismatch.FieldTypeChanged("m.make.<lambda>", "b", "i32", "f32"));
    }
    /// The same saves through `vm.restore` (design 16.5, R2-S3): refused, the VM unchanged and usable; the
    /// converted capture restores and is used by the restored lambda.
    @Test
    void throughRestoreDifferentCapturesAreRefusedAndAConvertedCaptureIsUsed() {
        var omitting = "m:\nfn make(a: i32, b: i32) -> fn() -> i32 { let c = a; return fn() => a + b + c; }\n"
                + "var f = make(0, 0);";
        var adding = "m:\nfn make(a: i32, b: i32) -> fn() -> i32 { return fn() => a; }\nvar f = make(0, 0);";
        var renaming = "m:\nfn make(a: i32, c: i32) -> fn() -> i32 { return fn() => a + c; }\nvar f = make(0, 0);";
        for (var current : List.of(omitting, adding, renaming)) {
            var vm = engine.newVm(_ -> {});
            var modules = engine.compileAll(List.of(sourceOf(current)), vm.definitions());

            assertThatThrownBy(() -> vm.restore(SavedVm.parse(saveWithFingerprintOf(current)), modules))
                    .isInstanceOf(StateMismatchException.class)
                    .hasMessageEndingWith("captures differ, held at 'm.f'");
            VmInvariants.check(vm);
            assertThat(vm.evaluate("1 + 1")).isEqualTo(2);
        }
        var retyped = """
                m:
                fn make(a: i32, n: i32) -> fn() -> i32 { let b = 0.5; return fn() => if b > 0.0 { a + 1 } else { a }; }
                var f = make(0, 0);
                export fn call() -> i32 { return f(); }
                """;
        var vm = engine.newVm(_ -> {});

        vm.restore(
                SavedVm.parse(saveWithFingerprintOf(retyped)),
                engine.compileAll(List.of(sourceOf(retyped)), vm.definitions()),
                _ -> Resolution.convert(value -> (Integer) value * 2.0f));

        VmInvariants.check(vm);
        assertThat(vm.call("m", "call")).isEqualTo(2);
    }

    private static Source sourceOf(String module) {
        return Source.of("m.script", module.substring(module.indexOf(':') + 1));
    }
}
