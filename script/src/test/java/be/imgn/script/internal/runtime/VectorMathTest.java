package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.VectorMath;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;

/// Pins the bits of the operations of the built-in structs (milestone 4 design 6.2), through `VectorMath` and through
/// scripts run by the public API.
///
/// The expected bits were computed once, outside this project's code, by a separate transcription of design 6.2's
/// formulas (`float` arithmetic rounded at each step, sums associated to the left, `StrictMath` through `double`
/// for `sqrt`, `sin`, `cos` and `acos`, as `DeterministicMath` does), and pasted in. The inputs are chosen so that
/// another association of a sum, or a fused multiply-add, gives other bits ([#theInputsTellOtherOrdersApart()]).
/// A NaN's bits are not fixed by the Java specification, so an expected NaN only requires a NaN.
class VectorMathTest {

    /// The expected bits of any NaN.
    private static final int NAN = 0x7fc0_0000;

    /// 1 + 2⁻¹²: its square, 1 + 2⁻¹¹ + 2⁻²⁴, rounds to 1 + 2⁻¹¹, which a fused multiply-add keeps exact.
    private static final float ABOVE_ONE = 1f + 0x1p-12f;

    /// 1 + 2⁻¹¹, the rounded square of [#ABOVE_ONE].
    private static final float SQUARE_ABOVE_ONE = 1f + 0x1p-11f;

    private static final float SMALL = 0x1p-12f;
    private static final float INFINITY = Float.POSITIVE_INFINITY;

    /// sin(π/4) and cos(π/4) rounded to `float`: a rotation by a quarter turn about `z`.
    private static final float HALF_SQRT_2 = 0.70710677f;

    /// sin(0.5) and cos(0.5) rounded to `float`: a rotation by one radian about `z`.
    private static final float SINE_HALF = 0.47942555f;

    private static final float COSINE_HALF = 0.87758255f;

    private static final String MODULE = """
            fn of2(v: vec2, i: i32) -> f32 { return if i == 0 { v.x } else { v.y }; }
            fn of3(v: vec3, i: i32) -> f32 { return if i == 0 { v.x } else if i == 1 { v.y } else { v.z }; }
            fn of4(v: vec4, i: i32) -> f32 {
                return if i < 2 { of2(vec2(v.x, v.y), i) } else { of2(vec2(v.z, v.w), i - 2) };
            }
            fn ofQuat(q: quat, i: i32) -> f32 { return of4(vec4(q.x, q.y, q.z, q.w), i); }
            export fn dot2(ax: f32, ay: f32, bx: f32, by: f32) -> f32 { return vec2(ax, ay).dot(vec2(bx, by)); }
            export fn dot3(ax: f32, ay: f32, az: f32, bx: f32, by: f32, bz: f32) -> f32 {
                return vec3(ax, ay, az).dot(vec3(bx, by, bz));
            }
            export fn dot4(ax: f32, ay: f32, az: f32, aw: f32, bx: f32, by: f32, bz: f32, bw: f32) -> f32 {
                return vec4(ax, ay, az, aw).dot(vec4(bx, by, bz, bw));
            }
            export fn lengthSquared3(x: f32, y: f32, z: f32) -> f32 { return vec3(x, y, z).lengthSquared(); }
            export fn length3(x: f32, y: f32, z: f32) -> f32 { return vec3(x, y, z).length(); }
            export fn distance3(ax: f32, ay: f32, az: f32, bx: f32, by: f32, bz: f32) -> f32 {
                return vec3(ax, ay, az).distance(vec3(bx, by, bz));
            }
            export fn normalized2(x: f32, y: f32, i: i32) -> f32 { return of2(vec2(x, y).normalized(), i); }
            export fn normalized3(x: f32, y: f32, z: f32, i: i32) -> f32 {
                return of3(vec3(x, y, z).normalized(), i);
            }
            export fn normalized4(x: f32, y: f32, z: f32, w: f32, i: i32) -> f32 {
                return of4(vec4(x, y, z, w).normalized(), i);
            }
            export fn normalizedQuat(x: f32, y: f32, z: f32, w: f32, i: i32) -> f32 {
                return ofQuat(quat(x, y, z, w).normalized(), i);
            }
            export fn lerp3(ax: f32, ay: f32, az: f32, bx: f32, by: f32, bz: f32, t: f32, i: i32) -> f32 {
                return of3(vec3(ax, ay, az).lerp(vec3(bx, by, bz), t), i);
            }
            export fn cross(ax: f32, ay: f32, az: f32, bx: f32, by: f32, bz: f32, i: i32) -> f32 {
                return of3(vec3(ax, ay, az).cross(vec3(bx, by, bz)), i);
            }
            export fn fromAxisAngle(x: f32, y: f32, z: f32, angle: f32, i: i32) -> f32 {
                return ofQuat(quat.fromAxisAngle(vec3(x, y, z), angle), i);
            }
            export fn quatMultiply(
                qx: f32, qy: f32, qz: f32, qw: f32, rx: f32, ry: f32, rz: f32, rw: f32, i: i32
            ) -> f32 {
                return ofQuat(quat(qx, qy, qz, qw) * quat(rx, ry, rz, rw), i);
            }
            export fn conjugate(x: f32, y: f32, z: f32, w: f32, i: i32) -> f32 {
                return ofQuat(quat(x, y, z, w).conjugate(), i);
            }
            export fn rotate(qx: f32, qy: f32, qz: f32, qw: f32, vx: f32, vy: f32, vz: f32, i: i32) -> f32 {
                return of3(quat(qx, qy, qz, qw).rotate(vec3(vx, vy, vz)), i);
            }
            export fn slerp(
                qx: f32, qy: f32, qz: f32, qw: f32, rx: f32, ry: f32, rz: f32, rw: f32, t: f32, i: i32
            ) -> f32 {
                return ofQuat(quat(qx, qy, qz, qw).slerp(quat(rx, ry, rz, rw), t), i);
            }
            """;

    /// Each operation of design 6.2 on inputs that tell orders apart, on zero, infinite and NaN components, and
    /// `slerp` on each of its paths.
    private static final List<GoldenCase> CASES = List.of(
            new GoldenCase("dot2", floats(ABOVE_ONE, SQUARE_ABOVE_ONE, ABOVE_ONE, -1f), 0x0000_0000),
            new GoldenCase("dot2", floats(INFINITY, 1f, 0f, 1f), NAN),
            new GoldenCase("dot3", floats(1e8f, -1e8f, 1f, 1f, 1f, 1f), 0x3f80_0000),
            new GoldenCase("dot3", floats(INFINITY, 0f, 1f, 1f, 1f, 1f), 0x7f80_0000),
            new GoldenCase("dot4", floats(1e8f, 1f, -1e8f, 1f, 1f, 1f, 1f, 1f), 0x3f80_0000),
            new GoldenCase("lengthSquared3", floats(ABOVE_ONE, SMALL, 0f), 0x3f80_1000),
            new GoldenCase("length3", floats(ABOVE_ONE, SMALL, 0f), 0x3f80_0800),
            new GoldenCase("length3", floats(2e19f, 0f, 0f), 0x7f80_0000),
            new GoldenCase("distance3", floats(ABOVE_ONE, SMALL, 3f, 0f, 0f, 3f), 0x3f80_0800),
            new GoldenCase("normalized2", floats(3f, 4f), 0x3f19_999a, 0x3f4c_cccd),
            new GoldenCase("normalized2", floats(0f, -0f), 0x0000_0000, 0x8000_0000),
            new GoldenCase("normalized2", floats(INFINITY, 1f), NAN, 0x0000_0000),
            new GoldenCase("normalized3", floats(ABOVE_ONE, SMALL, 0f), 0x3f80_0000, 0x397f_f001, 0x0000_0000),
            new GoldenCase("normalized3", floats(Float.NaN, 1f, 0f), NAN, NAN, NAN),
            new GoldenCase("normalized3", floats(2e19f, 0f, 0f), 0x0000_0000, 0x0000_0000, 0x0000_0000),
            new GoldenCase("normalized4", floats(1f, 2f, 2f, 4f), 0x3e4c_cccd, 0x3ecc_cccd, 0x3ecc_cccd, 0x3f4c_cccd),
            new GoldenCase(
                    "normalizedQuat", floats(0f, 0f, 1f, 1f), 0x0000_0000, 0x0000_0000, 0x3f35_04f3, 0x3f35_04f3),
            new GoldenCase(
                    "lerp3",
                    floats(-SQUARE_ABOVE_ONE, 1f, 2f, -SMALL, 3f, -2f, ABOVE_ONE),
                    0x0000_0000,
                    0x4040_0800,
                    0xc000_1000),
            new GoldenCase(
                    "cross",
                    floats(2f, ABOVE_ONE, SQUARE_ABOVE_ONE, 3f, 1f, ABOVE_ONE),
                    0x0000_0000,
                    0x3f80_2000,
                    0xbf80_1800),
            new GoldenCase("cross", floats(INFINITY, 0f, 0f, 0f, 1f, 0f), 0x0000_0000, NAN, 0x7f80_0000),
            new GoldenCase(
                    "fromAxisAngle", floats(0f, 0.6f, 0.8f, 1f), 0x0000_0000, 0x3e93_4790, 0x3ec4_5f6a, 0x3f60_a940),
            new GoldenCase(
                    "quatMultiply",
                    floats(1e8f, 1f, 1e8f, 1f, 1f, 1f, -1f, 1f),
                    0x0000_0000,
                    0x4d3e_bc20,
                    0x4d3e_bc20,
                    0x0000_0000),
            new GoldenCase("conjugate", floats(1f, -0f, 3f, 2f), 0xbf80_0000, 0x0000_0000, 0xc040_0000, 0x4000_0000),
            new GoldenCase(
                    "rotate",
                    floats(0f, 0f, HALF_SQRT_2, HALF_SQRT_2, 1f, 2f, 3f),
                    0xbfff_fffe,
                    0x3f80_0001,
                    0x4040_0000),
            new GoldenCase(
                    "slerp",
                    floats(0f, 0f, 0f, 1f, 0f, 0f, 0.01f, 0.99995f, 0.5f),
                    0x0000_0000,
                    0x0000_0000,
                    0x3ba3_d791,
                    0x3f7f_ff2f),
            new GoldenCase(
                    "slerp",
                    floats(0f, 0f, 0f, 1f, 0f, 0f, -0.01f, -0.99995f, 0.5f),
                    0x0000_0000,
                    0x0000_0000,
                    0x3ba3_d791,
                    0x3f7f_ff2f),
            new GoldenCase(
                    "slerp",
                    floats(0f, 0f, 0f, 1f, 0f, 0f, SINE_HALF, COSINE_HALF, 0.25f),
                    0x0000_0000,
                    0x0000_0000,
                    0x3dff_5577,
                    0x3f7e_00aa),
            new GoldenCase(
                    "slerp",
                    floats(0f, 0f, 0f, 1f, 0f, 0f, -SINE_HALF, -COSINE_HALF, 0.25f),
                    0x0000_0000,
                    0x0000_0000,
                    0x3dff_5577,
                    0x3f7e_00aa));

    @Test
    void scriptsGiveTheGoldenBits() {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("golden.script", MODULE));

        for (var golden : CASES) {
            assertBits(golden, scriptResult(vm, golden));
        }
    }

    @Test
    void normalizedGivesTheGoldenBits() {
        var registers = new ReturnRegisters();

        for (var golden : CASES) {
            var arguments = golden.arguments();
            switch (golden.function()) {
                case "normalized2" -> {
                    var x = VectorMath.normalized2(registers, arguments[0], arguments[1]);
                    assertBits(golden, floats(x, registers.getFloat(0)));
                }
                case "normalized3" -> {
                    var x = VectorMath.normalized3(registers, arguments[0], arguments[1], arguments[2]);
                    assertBits(golden, floats(x, registers.getFloat(0), registers.getFloat(1)));
                }
                case "normalized4", "normalizedQuat" -> {
                    var x = VectorMath.normalized4(registers, arguments[0], arguments[1], arguments[2], arguments[3]);
                    assertBits(golden, floats(x, registers.getFloat(0), registers.getFloat(1), registers.getFloat(2)));
                }
                default -> {
                    // The other operations are expanded inline: only scripts compute them.
                }
            }
        }
    }

    /// The golden inputs would give other bits to an implementation that associated a sum otherwise, or fused a
    /// multiplication and an addition.
    @Test
    void theInputsTellOtherOrdersApart() {
        // dot3 and dot4: a sum associated to the right.
        assertThat(bits(1e8f + (-1e8f + 1f))).isNotEqualTo(0x3f80_0000);
        assertThat(bits(1e8f + (1f + (-1e8f + 1f)))).isNotEqualTo(0x3f80_0000);
        // dot2: ax*bx fused with the addition of ay*by.
        assertThat(bits(Math.fma(ABOVE_ONE, ABOVE_ONE, SQUARE_ABOVE_ONE * -1f))).isNotEqualTo(0x0000_0000);
        // lengthSquared3: x*x fused with the addition of y*y.
        assertThat(bits(Math.fma(ABOVE_ONE, ABOVE_ONE, SMALL * SMALL))).isNotEqualTo(0x3f80_1000);
        // lerp3: (b - a) * t fused with the addition of a.
        var difference = -SMALL - -SQUARE_ABOVE_ONE;
        assertThat(bits(Math.fma(difference, ABOVE_ONE, -SQUARE_ABOVE_ONE))).isNotEqualTo(0x0000_0000);
        // cross: ay*bz fused with the subtraction of az*by.
        assertThat(bits(Math.fma(ABOVE_ONE, ABOVE_ONE, -(SQUARE_ABOVE_ONE * 1f))))
                .isNotEqualTo(0x0000_0000);
        // quatMultiply: x = qw*rx + qx*rw + qy*rz - qz*ry associated to the right.
        assertThat(bits(1f * 1f + (1e8f * 1f + (1f * -1f - 1e8f * 1f)))).isNotEqualTo(0x0000_0000);
    }

    /// `VectorMath` computes with `float` operations and the deterministic math only: no `Math`, no `StrictMath`,
    /// no fused multiply-add.
    @Test
    void vectorMathCallsOnlyTheDeterministicMathAndTheRegisters() throws IOException {
        var allowedOwners = Set.of(CompilerRuntime.DETERMINISTIC_MATH, CompilerRuntime.RETURN_REGISTERS);
        var owners = new ArrayList<String>();
        try (var input = Objects.requireNonNull(VectorMath.class.getResourceAsStream("VectorMath.class"))) {
            var model = ClassFile.of().parse(input.readAllBytes());
            for (var method : model.methods()) {
                for (var element : method.code().orElseThrow()) {
                    if (element instanceof InvokeInstruction invoke
                            && !allowedOwners.contains(invoke.owner().asSymbol())) {
                        owners.add(invoke.owner().asInternalName() + "." + invoke.name());
                    }
                }
            }
        }

        // The private constructor calls Object's.
        assertThat(owners).containsOnly("java/lang/Object.<init>");
    }

    /// Calls the exported function of `golden` once per component of its result, which takes the component's index
    /// as its last argument when there are several.
    private static float[] scriptResult(Vm vm, GoldenCase golden) {
        var count = golden.expectedBits().length;
        var results = new float[count];
        for (var index = 0; index < count; index++) {
            var arguments = new ArrayList<Object>();
            for (var argument : golden.arguments()) {
                arguments.add(argument);
            }
            if (count > 1) {
                arguments.add(index);
            }
            results[index] = (Float) Objects.requireNonNull(vm.call("golden", golden.function(), arguments.toArray()));
        }
        return results;
    }

    private static void assertBits(GoldenCase golden, float[] results) {
        var expected = golden.expectedBits();
        assertThat(results).as(golden.toString()).hasSize(expected.length);
        for (var index = 0; index < expected.length; index++) {
            var description = golden + ", component " + index;
            if (expected[index] == NAN) {
                assertThat(results[index]).as(description).isNaN();
            } else {
                assertThat(bits(results[index])).as(description).isEqualTo(expected[index]);
            }
        }
    }

    private static int bits(float value) {
        return Float.floatToRawIntBits(value);
    }

    private static float[] floats(float... values) {
        return values;
    }

    /// An exported function of [#MODULE], its arguments, and the expected bits of each component of its result.
    private static final class GoldenCase {

        private final String function;
        private final float[] arguments;
        private final int[] expectedBits;

        GoldenCase(String function, float[] arguments, int... expectedBits) {
            this.function = function;
            this.arguments = arguments.clone();
            this.expectedBits = expectedBits.clone();
        }

        String function() {
            return function;
        }

        float[] arguments() {
            return arguments.clone();
        }

        int[] expectedBits() {
            return expectedBits.clone();
        }

        @Override
        public String toString() {
            return function + Arrays.toString(arguments);
        }
    }
}
