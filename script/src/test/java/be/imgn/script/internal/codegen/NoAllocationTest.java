package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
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
import java.util.TreeSet;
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

    /// Collection code of every kind but text forms (milestone 5 design 2.5).
    private static final String COLLECTION_MODULE = """
            struct Unit { hp: i32, speed: f32, alive: bool }
            enum Order { Hold, Move(f32), Attack { target: i32 } }
            struct Cell { x: i32, y: i32 }
            var units = [Unit { hp: 3, speed: 1.0, alive: true }, Unit { hp: 1, speed: 0.5, alive: false }];
            var orders = [Order.Hold, Order.Move(1.5), Order.Attack { target: 2 }];
            var grid = [[1, 2], [3]];
            var byId = [1: 10, 2: 20];
            var byName = ["a": [1], "b": []];
            var byCell = [Cell { x: 1, y: 2 }: 0.5];
            var pool = [1, 2, 3];
            fn total(values: List<i32>) -> i32 {
                var sum = 0;
                for value in values { sum += value; }
                return sum;
            }
            fn grown() -> i32 {
                pool.add(1);
                return 0;
            }
            fn collections(n: i32) -> i32 {
                var sum = units[n % 2].hp + grid[1][0];
                units[n % 2].hp += 1;
                orders[n % 3] = Order.Move(f32(n));
                sum += match orders[1] { Order.Attack { target } => target, Order.Move(x) => i32(x), Order.Hold => 0 };
                for var unit in units { unit.hp -= 1; unit.alive = unit.hp > 0; sum += total(pool); }
                for var a in units { for b in units { a.speed += b.speed; } }
                for i, row in grid { sum += row.length + i; }
                for cell in pool { sum += cell + grown(); }
                for key, value in byId { sum += key + value; }
                for name, var list in byName { list.add(name.length); }
                sum += match units.get(n) { Some(unit) => unit.hp, None => 0 };
                sum += byId[1] + match byId.get(n) { Some(v) => v, None => 0 };
                byId[2] += 1;
                byId[n] = 3;
                byName["a"][0] = n;
                byCell[Cell { x: 1, y: 2 }] = 1.5;
                if byCell.contains(Cell { x: n, y: n }) && grid == [[1]] { sum += 1; }
                let last = pool.swapRemove(0);
                pool.add(last);
                pool.insert(0, pool.removeAt(1));
                sum += match pool.removeLast() { Some(v) => v, None => 0 };
                sum += match byId.remove(n) { Some(v) => v, None => 0 };
                let copied = List.filled(2, grid[0]).toArray().toList();
                return sum + copied.length;
            }
            print(collections(1));
            """;

    /// Text forms of collections.
    private static final String TEXT_MODULE = """
            struct Unit {
                hp: i32,
                fn toString(self) -> string { return "#${self.hp}"; }
            }
            let units = [Unit { hp: 1 }];
            let names = ["a": [true]];
            print("${units} ${names} ${string([0.5])}");
            """;

    /// Collection code (milestone 5 design 2.5): element reads and writes on lists of structs and sum
    /// types and on nested lists, loops of every form (snapshot, protected, `for var`, live, over a map),
    /// loans of a pinned list, `get`, `contains`, map lookups by `i32`, `string` and struct keys, updates
    /// of present keys, insertions, removals, `filled` and conversions: growth, copies and new storages
    /// are the runtime's, so the generated methods, map helpers and `==` included, hold no allocation.
    @Test
    void collectionCodeAllocatesNothing() {
        var methods = new ArrayList<String>();
        var allocations = allocationsOf(COLLECTION_MODULE, methods);

        assertThat(methods)
                .contains("collections", "total", "grown", "$init$units")
                .anyMatch(name -> name.startsWith("$find$"))
                .anyMatch(name -> name.startsWith("$equals$"));
        assertThat(allocations).isEmpty();
    }

    /// A text form allocates its strings and one `String[]` of its elements' texts (design 2.5): its helper's only
    /// allocation is an `anewarray` of `String`.
    @Test
    void textFormsAllocateOnlyTheArrayOfTheirElementsTexts() {
        var methods = new ArrayList<String>();
        var allocations = allocationsOf(TEXT_MODULE, methods);

        assertThat(methods).anyMatch(name -> name.startsWith("$text$"));
        assertThat(allocations)
                .isNotEmpty()
                .allMatch(allocation -> allocation.contains("ANEWARRAY") && allocation.contains("java/lang/String"));
    }

    /// The start and resume methods of coroutines (milestone 10 design 4.1, 4.3) allocate nothing themselves: the
    /// frame is the runtime's, and a spill or a reload moves scalars and references between locals and its slots.
    @Test
    void coroutineCodeAllocatesNothing() {
        var methods = new ArrayList<String>();
        var allocations = allocationsOf(AllocationProbe.COROUTINES_MODULE, methods);

        assertThat(methods).contains("pulse$start", "pulse$$resume");
        assertThat(allocations).isEmpty();
    }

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

    /// The function code of milestone 6 (design 2.2): inlined, direct and scoped lambdas, named and capture-free
    /// values, calls through values, the sorts, the searches and `removeWhere`, calls of another module's
    /// functions and raises hold no allocation. A function value is made only by `FunctionSlot.newValue`, which
    /// only the two functions that store capturing lambdas call: `store`, and `subscribeAll`, whose lambdas
    /// `subscribe` keeps; the capturing lambdas `lambdas` passes to a script call take arena objects instead.
    @Test
    void functionCodeAllocatesOnlyTheLambdasItStores() {
        var vm = Engine.builder().declareEvent("struck", ScriptType.I32).build().newVm(_ -> {});
        vm.load(Source.of("rules.script", AllocationProbe.RULES_MODULE));
        var scope = ApiAccess.factory().runtimeOf(vm).globals().scope();
        var result =
                Compiler.compile(Source.of("functions.script", AllocationProbe.FUNCTIONS_MODULE), "functions", scope);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        var methods = new ArrayList<String>();
        var allocations = new ArrayList<String>();
        var newValues = new TreeSet<String>();
        var scopedValues = new TreeSet<String>();
        for (var compiled : result.classes()) {
            for (var method : ClassFile.of().parse(compiled.classBytes()).methods()) {
                var name = method.methodName().stringValue();
                methods.add(name);
                allocations.addAll(allocationsIn(method));
                if (calls(method, "newValue")) {
                    newValues.add(name);
                }
                if (calls(method, "pushScoped")) {
                    scopedValues.add(name);
                }
            }
        }

        assertThat(methods).contains("lambdas", "members", "modules", "subscribeAll", "store");
        assertThat(allocations).isEmpty();
        assertThat(newValues).containsExactly("store", "subscribeAll");
        assertThat(scopedValues).containsExactly("lambdas");
    }

    /// Returns whether `method` calls a method named `name`.
    private static boolean calls(MethodModel method, String name) {
        return method.code()
                .map(code -> code.elementStream()
                        .anyMatch(element -> element instanceof InvokeInstruction invoke
                                && invoke.name().equalsString(name)))
                .orElse(false);
    }

    /// Warmed-up script code allocates nothing at run time either, whether or not escape analysis removes what it
    /// could (plan refinement 9): 100,000 calls of a function of vector arithmetic, struct returns, sum type
    /// matches, `Option` returns and a mapped call on its `Ok` path allocate less than 1 KiB on the calling thread;
    /// 100,000 calls of a function of collection code (element reads and writes on lists of structs and sum types,
    /// `for var` over a list and a host array, live and snapshot loops, the loan of a pinned list, map lookups and
    /// updates by `i32`, `string` and struct keys, `get` returning `Option`s, and a `swapRemove` then an `add` at a
    /// steady capacity) allocate less than 1 KiB too (milestone 5 design 2.5), as do 100,000 raises from Java, then
    /// as many from a script, of an event with ten declared handlers (milestone 6 design 9.6); and 100,000 records
    /// passed to Java allocate what 100,000 records built by Java do, within 1 KiB. So do the function code of
    /// milestone 6 (design 2.2, 4.3, 6.6 and 9.7): 100,000 calls of a function passing capturing lambdas to a
    /// helper that calls them, calling direct lambdas, a lambda where it is written and named, capture-free and
    /// stored function values; of a function sorting, searching and removing with `sortBy`, `sort`, `indexWhere`,
    /// `find`, `any` and `removeWhere`, inlined and called by name, at a steady capacity; of a function calling
    /// another module's functions; and 100,000 raises from Java of an event with ten subscriptions, six of them
    /// capturing lambdas, each allocate less than 1 KiB. A capturing lambda that is stored allocates its value and
    /// its capture arrays, what Java allocates for as many values of its layout, within 1 KiB. The calls of a VM
    /// that watches an unchanged `i32` or `List<f32>`, compared after each call, allocate less than 1 KiB too, and
    /// so do the ticks that resume 1,000 coroutines waiting for the next tick in a loop, 100,000 resumes in all
    /// (milestone 10 design 4.3). 100,000 crossings of the host boundary with `i64` values, each calling declared
    /// methods returning `long`, `int` and `float`, a host function, an exported function, an event, a host
    /// variable, a snippet and a host array, all unboxed, allocate less than 1 KiB too. Measured by
    /// [AllocationProbe] in a JVM of its own.
    @ParameterizedTest
    @ValueSource(strings = {"-XX:+DoEscapeAnalysis", "-XX:-DoEscapeAnalysis"})
    void warmedUpCodeAllocatesOnlyTheRecordsItPassesToJava(String escapeAnalysis, @TempDir Path directory)
            throws IOException, InterruptedException, URISyntaxException {
        var measured = measureInChildJvm(escapeAnalysis, directory.resolve("allocation.txt"));
        var recordBytes = bytesOf(measured, AllocationProbe.JAVA);

        assertThat(bytesOf(measured, AllocationProbe.STEP)).isLessThan(ONE_KIB);
        assertThat(recordBytes).isGreaterThanOrEqualTo((long) AllocationProbe.MEASURED_CALLS * SMALLEST_OBJECT);
        assertThat(bytesOf(measured, AllocationProbe.CROSSING)).isBetween(recordBytes - ONE_KIB, recordBytes + ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.COLLECTIONS)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.EVENTS)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.LAMBDAS)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.MEMBERS)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.MODULES)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.SUBSCRIPTIONS)).isLessThan(ONE_KIB);
        var valueBytes = bytesOf(measured, AllocationProbe.STORED_IN_JAVA);
        assertThat(valueBytes).isGreaterThanOrEqualTo((long) AllocationProbe.MEASURED_CALLS * 3 * SMALLEST_OBJECT);
        assertThat(bytesOf(measured, AllocationProbe.STORED)).isBetween(valueBytes - ONE_KIB, valueBytes + ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.WATCHED_INT)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.WATCHED_LIST)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.TICKS)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.I64_BOUNDARY)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.TEXTS)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.FROM_JAVA)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.METERED)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.TIMED)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.RECORD_EVENTS)).isLessThan(ONE_KIB);
        assertThat(bytesOf(measured, AllocationProbe.HOST_VARIABLES)).isLessThan(ONE_KIB);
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
            if (AllocationProbe.NAMES.contains(name)) {
                measured.put(name, Long.parseLong(line.substring(separator + 1)));
            }
        }
        assertThat(measured).as(output).hasSize(AllocationProbe.NAMES.size());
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
