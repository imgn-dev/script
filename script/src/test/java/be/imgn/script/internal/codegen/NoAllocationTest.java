package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.runtime.support.VectorMath;
import be.imgn.script.internal.semantics.MemberFixtures;
import be.imgn.script.internal.vm.GlobalScope;
import java.io.File;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Struct values live in locals, parameters, return registers and cells, one per scalar: the code that builds,
/// copies, passes, returns, stores and compares them allocates nothing, neither an object or an array nor a boxed
/// scalar (milestone 4 design 7), as the bytecode of each kind of code shows and a measurement of warmed-up code
/// confirms (design 14).
class NoAllocationTest {

    private static final Set<Opcode> ALLOCATIONS =
            Set.of(Opcode.NEW, Opcode.NEWARRAY, Opcode.ANEWARRAY, Opcode.MULTIANEWARRAY);

    private static final Set<ClassDesc> WRAPPERS = Set.of(
            ClassDesc.of("java.lang.Integer"),
            ClassDesc.of("java.lang.Float"),
            ClassDesc.of("java.lang.Boolean"),
            ClassDesc.of("java.lang.Long"),
            ClassDesc.of("java.lang.Double"),
            ClassDesc.of("java.lang.Short"),
            ClassDesc.of("java.lang.Byte"),
            ClassDesc.of("java.lang.Character"));

    private static final long ONE_KIB = 1024;

    /// The size of the smallest object with a field, a header and the field: a bound below the size of a record.
    private static final long SMALLEST_OBJECT = 16;

    private static final String MODULE = """
            struct Vec { x: f32, y: f32 }
            struct Body { name: string, position: Vec, hp: i32, alive: bool }
            var player = Body { name: "p", position: Vec { x: 0.0, y: 0.0 }, hp: 10, alive: true };
            fn moved(body: Body, by: Vec) -> Body {
                var next = body;
                next.position = Vec { x: body.position.x + by.x, y: body.position.y + by.y };
                return next;
            }
            fn origin() -> Vec { return Vec { x: 0.0, y: 0.0 }; }
            fn pick(c: bool, a: Body, b: Body) -> Body {
                let chosen = if c { a } else { { b } };
                return chosen;
            }
            fn same(a: Body, b: Body) -> bool { return a == b && a.position != b.position; }
            fn step() -> i32 {
                player = moved(player, Vec { x: 1.0, y: 2.0 });
                player.hp -= 1;
                player.position.x = origin().x;
                let other = pick(player.alive, player, moved(player, origin()));
                if same(player, other) { return 1; }
                return player.hp;
            }
            print(step());
            """;

    private static final String SUM_TYPE_MODULE = """
            enum Weapon { Sword { reach: f32, name: string }, Bow(i32), Fists }
            struct Fighter { weapon: Weapon, hp: i32 }
            var current = Weapon.Bow(3);
            const fists = Weapon.Fists;
            fn upgraded(weapon: Weapon, by: f32) -> Weapon {
                if weapon == fists { return Weapon.Sword { reach: by, name: "short" }; }
                return weapon;
            }
            fn chosen(c: bool, a: Weapon) -> Weapon {
                let weapon = if c { a } else { Weapon.Bow(1) };
                return weapon;
            }
            fn step() -> i32 {
                current = upgraded(current, 1.5);
                var fighter = Fighter { weapon: chosen(true, current), hp: 3 };
                fighter.weapon = Weapon.Fists;
                if fighter.weapon != current { return 1; }
                return fighter.hp;
            }
            print(step());
            """;

    /// `Ok` and `Err` need an expected type, which comes later: the `Result` values come from parameters.
    private static final String OPTION_MODULE = """
            struct Slot { item: Option<string>, count: i32 }
            var held = Some(2);
            fn wrapped(value: i32) -> Option<i32> {
                return Some(value);
            }
            fn passed(result: Result<i32, string>, empty: Option<()>) -> Result<i32, string> {
                if empty == Some() { return result; }
                return result;
            }
            fn same(a: Result<i32, string>, b: Result<i32, string>) -> bool {
                return passed(a, Some()) == b;
            }
            fn step() -> i32 {
                held = wrapped(3);
                var slot = Slot { item: Some("sword"), count: 1 };
                slot.item = Some("shield");
                let chosen = if slot.count > 0 { held } else { Some(0) };
                if chosen != Some(3) { return 0; }
                return slot.count;
            }
            print(step());
            """;

    private static final String MATCH_MODULE = """
            struct Vec { x: f32, y: f32 }
            enum Move { Walk { to: Vec, speed: f32 }, Jump(f32), Rest }
            fn next(move: Move, n: i32) -> Move {
                let chosen = match move {
                    Move.Walk { to: Vec { x, .. }, speed } if speed > 1.0 => Move.Jump(x),
                    Move.Walk { to, .. } => Move.Walk { to: to, speed: 2.0 },
                    Move.Jump(_) | Move.Rest => match n { 0 => Move.Rest, 1..=9 => Move.Jump(1.0), _ => move },
                };
                return chosen;
            }
            fn step(held: Option<Vec>) -> f32 {
                let at = if let Some(Vec { x, .. }) = held { x } else { 1.0 };
                match next(Move.Rest, 3) {
                    Move.Jump(height) => print(height + at),
                    _ => print(at),
                }
                return at;
            }
            print(step(Some(Vec { x: 1.0, y: 0.0 })));
            """;

    /// The operations of the built-in structs (milestone 4 design 7.9), expanded inline into `f32` operations.
    private static final String VECTOR_MODULE = """
            struct Body { position: vec3, velocity: vec3 }
            var gravity = vec3(0.0, -9.8, 0.0);
            fn moved(body: Body, dt: f32) -> Body {
                var next = body;
                next.velocity += gravity * dt;
                next.position = next.position + dt * next.velocity;
                return next;
            }
            fn turned(q: quat, v: vec2) -> quat {
                let w = -(v * v - v / 2.0) / v;
                return if w == vec2(0.0, 0.0) { -q } else { q };
            }
            fn measured(a: vec3, b: vec3, q: quat, t: f32) -> quat {
                let n = a.normalized() + a.cross(b).lerp(b, t) * a.dot(b) * a.distance(b) * a.length();
                let r = quat.fromAxisAngle(q.rotate(n), a.lengthSquared()) * q.conjugate();
                let flat = vec2(t, t).normalized().x + vec4(t, t, t, t).normalized().w;
                return r.slerp(q, flat).normalized();
            }
            fn step() -> f32 {
                let body = moved(Body { position: vec3(0.0, 0.0, 0.0), velocity: vec3(1.0, 0.0, 0.0) }, 0.5);
                gravity /= 2.0;
                let q = measured(body.position, body.velocity, quat(0.0, 0.0, 0.0, 1.0), 0.5);
                return body.position.x + turned(q, vec2(1.0, 2.0)).w;
            }
            """;

    /// Mapped Java calls matched as `Result` values (milestone 4 design 7.8): their scalars are written by the call's
    /// normal path and handler, without a `Result` object.
    private static final String MAPPED_CALL_MODULE = """
            fn step(lookup: Lookup) -> i32 {
                let parsed = match lookup.parse("1") { Ok(n) => n, Err(_) => 0 };
                return parsed + if let Ok(box) = lookup.find(2) { box.size } else { 0 };
            }
            """;

    @Test
    void mappedCallCodeAllocatesNothing() {
        var methods = new ArrayList<String>();
        var allocations = allocationsOf(MAPPED_CALL_MODULE, MemberFixtures.mappingScope(), methods);

        assertThat(methods).contains("step");
        assertThat(allocations).isEmpty();
    }

    @Test
    void vectorCodeAllocatesNothing() {
        var methods = new ArrayList<String>();
        var allocations = allocationsOf(VECTOR_MODULE, methods);

        assertThat(methods).contains("moved", "turned", "measured", "step", "$init$gravity");
        assertThat(allocations).isEmpty();
    }

    /// `normalized()` calls `VectorMath`, whose methods return through the registers without allocating either.
    @Test
    void vectorMathAllocatesNothing() throws IOException {
        var allocations = new ArrayList<String>();
        try (var input = Objects.requireNonNull(VectorMath.class.getResourceAsStream("VectorMath.class"))) {
            for (var method : ClassFile.of().parse(input.readAllBytes()).methods()) {
                allocations.addAll(allocationsIn(method));
            }
        }

        assertThat(allocations).isEmpty();
    }

    @Test
    void structCodeAllocatesNothing() {
        var methods = new ArrayList<String>();
        var allocations = allocationsOf(MODULE, methods);

        assertThat(methods).contains("moved", "origin", "pick", "same", "step", "$init$player");
        assertThat(allocations).isEmpty();
    }

    @Test
    void sumTypeCodeAllocatesNothing() {
        var methods = new ArrayList<String>();
        var allocations = allocationsOf(SUM_TYPE_MODULE, methods);

        assertThat(methods).contains("upgraded", "chosen", "step", "$init$current");
        assertThat(allocations).isEmpty();
    }

    @Test
    void optionAndResultCodeAllocatesNothing() {
        var methods = new ArrayList<String>();
        var allocations = allocationsOf(OPTION_MODULE, methods);

        assertThat(methods).contains("wrapped", "passed", "same", "step", "$init$held");
        assertThat(allocations).isEmpty();
    }

    @Test
    void matchCodeAllocatesNothing() {
        var methods = new ArrayList<String>();
        var allocations = allocationsOf(MATCH_MODULE, methods);

        assertThat(methods).contains("next", "step");
        assertThat(allocations).isEmpty();
    }

    /// Warmed-up script code allocates nothing at run time either, whether or not escape analysis removes what it
    /// could (plan refinement 9): 100,000 calls of a function of vector arithmetic, struct returns, sum type
    /// matches, `Option` returns and a mapped call on its `Ok` path allocate less than 1 KiB on the calling thread;
    /// and 100,000 records passed to Java allocate what 100,000 records built by Java do, within 1 KiB. Measured
    /// by [AllocationProbe] in a JVM of its own.
    @ParameterizedTest
    @ValueSource(strings = {"-XX:+DoEscapeAnalysis", "-XX:-DoEscapeAnalysis"})
    void warmedUpCodeAllocatesOnlyTheRecordsItPassesToJava(String escapeAnalysis, @TempDir Path directory)
            throws IOException, InterruptedException, URISyntaxException {
        var measured = measureInChildJvm(escapeAnalysis, directory.resolve("allocation.txt"));
        var recordBytes = bytesOf(measured, AllocationProbe.JAVA);

        assertThat(bytesOf(measured, AllocationProbe.STEP)).isLessThan(ONE_KIB);
        assertThat(recordBytes).isGreaterThanOrEqualTo((long) AllocationProbe.MEASURED_CALLS * SMALLEST_OBJECT);
        assertThat(bytesOf(measured, AllocationProbe.CROSSING)).isBetween(recordBytes - ONE_KIB, recordBytes + ONE_KIB);
    }

    /// Compiles `module` and returns the allocations of its methods, whose names it adds to `methods`.
    private static List<String> allocationsOf(String module, List<String> methods) {
        return allocationsOf(module, GlobalScope.EMPTY, methods);
    }

    /// Compiles `module` against `globals` and returns the allocations of its methods, whose names it adds to
    /// `methods`.
    private static List<String> allocationsOf(String module, GlobalScope globals, List<String> methods) {
        var result = Compiler.compile(Source.of("game.script", module), "game", globals);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var allocations = new ArrayList<String>();
        for (var compiled : result.classes()) {
            for (var method : ClassFile.of().parse(compiled.classBytes()).methods()) {
                methods.add(method.methodName().stringValue());
                allocations.addAll(allocationsIn(method));
            }
        }
        return allocations;
    }

    private static List<String> allocationsIn(MethodModel method) {
        var found = new ArrayList<String>();
        method.code()
                .ifPresent(code -> code.elementStream()
                        .filter(Instruction.class::isInstance)
                        .map(Instruction.class::cast)
                        .filter(NoAllocationTest::allocates)
                        .forEach(instruction -> found.add(method.methodName().stringValue() + ": " + instruction)));
        return found;
    }

    private static boolean allocates(Instruction instruction) {
        if (ALLOCATIONS.contains(instruction.opcode())) {
            return true;
        }
        return instruction instanceof InvokeInstruction invoke
                && invoke.name().equalsString("valueOf")
                && WRAPPERS.contains(invoke.owner().asSymbol());
    }

    /// Runs [AllocationProbe] in a JVM of its own with the option `escapeAnalysis`, on a class path of the build's
    /// own classes only, and returns what it measured, by name, which it writes to `file`.
    private static Map<String, Long> measureInChildJvm(String escapeAnalysis, Path file)
            throws IOException, InterruptedException, URISyntaxException {
        var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var classPath = locationOf(AllocationProbe.class) + File.pathSeparator + locationOf(Engine.class);
        var process = new ProcessBuilder(
                        java, escapeAnalysis, "-cp", classPath, AllocationProbe.class.getName(), file.toString())
                .redirectErrorStream(true)
                .start();
        var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

        assertThat(process.waitFor()).as(output).isZero();
        var measured = new HashMap<String, Long>();
        for (var line : Files.readAllLines(file)) {
            var separator = line.indexOf('=');
            var name = separator < 0 ? line : line.substring(0, separator);
            if (List.of(AllocationProbe.STEP, AllocationProbe.CROSSING, AllocationProbe.JAVA)
                    .contains(name)) {
                measured.put(name, Long.parseLong(line.substring(separator + 1)));
            }
        }
        assertThat(measured).as(output).hasSize(3);
        return measured;
    }

    private static long bytesOf(Map<String, Long> measured, String name) {
        return Objects.requireNonNull(measured.get(name), name);
    }

    private static String locationOf(Class<?> type) throws URISyntaxException {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                .toString();
    }
}
