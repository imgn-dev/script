package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;

import be.imgn.script.Engine;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptStackFrame;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.compiler.BatchCompiler;
import be.imgn.script.internal.compiler.BatchCompiler.BatchSource;
import be.imgn.script.internal.compiler.CompilationResult;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.compiler.CompilerSettings;
import be.imgn.script.internal.compiler.ModuleCompilation;
import be.imgn.script.internal.runtime.support.BoolCell;
import be.imgn.script.internal.runtime.support.BorrowChecks;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.CoroutineFrame;
import be.imgn.script.internal.runtime.support.CoroutineHandle;
import be.imgn.script.internal.runtime.support.CoroutineStarter;
import be.imgn.script.internal.runtime.support.DeterministicMath;
import be.imgn.script.internal.runtime.support.DeterministicRandom;
import be.imgn.script.internal.runtime.support.EventRegistry;
import be.imgn.script.internal.runtime.support.EventSubscriber;
import be.imgn.script.internal.runtime.support.ExceptionMapping;
import be.imgn.script.internal.runtime.support.F32Cell;
import be.imgn.script.internal.runtime.support.Floats;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.I32Cell;
import be.imgn.script.internal.runtime.support.I64Cell;
import be.imgn.script.internal.runtime.support.IntegerArithmetic;
import be.imgn.script.internal.runtime.support.JavaAdapter;
import be.imgn.script.internal.runtime.support.JavaBoundary;
import be.imgn.script.internal.runtime.support.JavaConversions;
import be.imgn.script.internal.runtime.support.LongArithmetic;
import be.imgn.script.internal.runtime.support.MapStorage;
import be.imgn.script.internal.runtime.support.ModuleIndex;
import be.imgn.script.internal.runtime.support.Numbers;
import be.imgn.script.internal.runtime.support.Overflows;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReferenceCell;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.StringCell;
import be.imgn.script.internal.runtime.support.Strings;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.runtime.support.VectorMath;
import be.imgn.script.internal.runtime.support.VmServices;
import be.imgn.script.internal.runtime.support.WarmUpTarget;
import be.imgn.script.internal.semantics.BuiltinType;
import be.imgn.script.internal.semantics.ExpectedResult;
import be.imgn.script.internal.semantics.JavaClassType;
import be.imgn.script.internal.vm.GlobalEntry;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// Runs every support method generated code can reach, on every path, creates one trap of each kind, runs small
/// generated modules, and calls into script code as a host does (typed entry points, boxed calls, snippet handles and
/// evaluations), once per process before any script runs (design 4, milestone 2 design 10.2).
///
/// A [StackOverflowError] thrown while the JVM initialises a class leaves that class unusable for the rest of the
/// process. A script can recurse to near the end of the stack and then make the first call that initialises a class
/// (the JDK's float formatting, the trap classes, the method handles behind a dynamic constant...); after the warm-up,
/// every such class is already initialised and linked. Each support method added to [CompilerRuntime] must be called
/// here, which `RuntimeWarmUpTest` checks; `WarmUpCoverageTest` checks that calling them with extreme arguments, and
/// running generated code, afterwards initialises no class, so a path that needs a class of its own (such as the
/// large angles of `sin`) must be run here too. Each path of milestone 4 design 10.4, and of milestone 5 design 8.7, is
/// marked by a comment
/// `// warm-up: <path>`, in the modules' texts or beside the host's call, here and in the test's probe, which
/// `WarmUpCoverageTest` checks.
///
/// It runs from the static initialiser of [WarmUp], before the first [VmRuntime] is created, and installs its modules
/// through a [VmRuntime] of its own, as a VM installs any module: the runtime of a VM of an internal engine that
/// declares [WarmUpTarget], so that a module also runs Java calls (milestone 3 design 10).
final class RuntimeWarmUp {

    /// The seed of the generator of [#warmUpRandom(List)].
    static final long RANDOM_SEED = 1;

    /// The draws of [#warmUpRandom(List)] over 2³¹ + 1 values: enough that, from [#RANDOM_SEED], several take
    /// the rejection loop of the bounded draw, which `DeterministicRandomTest` checks.
    static final int REDRAWING_DRAWS = 16;

    /// An angle large enough for `StrictMath`'s sine, cosine and tangent to reduce it with their large-argument path
    /// (`FdLibm.RemPio2` and `FdLibm.KernelRemPio2`), whose classes a small angle leaves uninitialised.
    private static final float LARGE_ANGLE = 0x1p30f;

    private static final float NEGATIVE_ZERO = -0f;

    /// The ticks that run [#COROUTINES_MODULE]'s coroutines to their ends, and one more.
    private static final int COROUTINE_TICKS = 3;

    /// The children the warm-up's Java joiner joins: one for each kind of a result's first scalar, and one without
    /// a result.
    private static final int JOINED_CHILDREN = 5;

    /// The warm-up's Java child that finishes with a `long`.
    private static final int LONG_RESULT_CHILD = 3;

    /// The seconds the warm-up's Java coroutine waits.
    private static final float HALF_SECOND = 0.5f;

    /// Texts for `Numbers` to parse, each parser's every path among them: an integer, `i32.min` and `i32.max`, out
    /// of range, `i64.min` and `i64.max`, out of range and far out of range; decimals with a fraction, an exponent
    /// and both, one that overflows `f32` and one that underflows it, a subnormal, `f32.max`, a halfway case and a
    /// text past it by more digits than `Float.parseFloat` reads in its fast path; the special values; and texts
    /// that are not numbers, cut short at each step of the grammar.
    private static final List<String> NUMBER_TEXTS = List.of(
            "0",
            "-2147483648",
            "2147483647",
            "2147483648",
            "-9223372036854775808",
            "9223372036854775807",
            "9223372036854775808",
            "99999999999999999999",
            "1.5",
            "-25e-1",
            "0.1E+2",
            "1e60",
            "1e-60",
            "1.4E-45",
            "3.4028235E38",
            "1.000000059604644775390625",
            "1.00000005960464477539062500000000000000001",
            "NaN",
            "Infinity",
            "-Infinity",
            "",
            "-",
            "1.",
            ".5",
            "1e",
            "1e+",
            "1x",
            "+1",
            "\u0661");

    /// A module that prints, calls a function, reads and writes a module variable of each cell class (a `string?`
    /// one compared with `null` and with a `string`) and a global variable, calls host functions, draws from the
    /// random generator, and traps, for the paths only generated code reaches: the first execution of each `ldc` of
    /// a linkage entry (the VM's services and generator, a cell of each class, a global's cell) resolves a dynamic
    /// constant through `Linkage.entry`, which links method handles and spins `LambdaForm` classes; the first call
    /// of a host function links its `invokedynamic` through `Linkage.callSite`, and a call after the host function
    /// was redefined goes through its retargeted call site; installation creates the cells and the call site of the
    /// exported function; a variable's initialiser method runs; and a trap raised under script frames builds script
    /// stack frames. A struct module variable, one cell per scalar, is initialised by a method that returns it
    /// through the return registers and updated field by field, and a function, a method and an operator definition
    /// return a struct of every register kind, whose result is read (milestone 4 design 5, 10.4). A `match` on a
    /// sum type's tags (a `tableswitch`), one on sparse `i32` literals and ranges (a `lookupswitch` and
    /// comparisons) with a guard two paths share, a `match` whose value is a struct, an `if let` with a struct
    /// pattern, a `match` on `f32` (zeros by `Floats.identical`, NaN, other literals and ranges) and one on
    /// `string` literals (a switch on their hash codes, with two literals of one hash code) and a range run the
    /// code of decision trees (milestone 4 design 7.7). The operations of the built-in structs, compound
    /// assignment included, run inline, and their text form is printed; `normalized` calls `VectorMath`, and
    /// `slerp` takes each of its four paths (design 7.9). `indexOf`, `i32.parse` and `f32.parse` give an `Option`
    /// read by a `match`, `Some` and `None` (design 3.6). Collection module variables of `i32`, `string`, a struct
    /// with a `bool`, a sum type and a nested list, and an `Array`, are made by literals (`[]` included), read and
    /// written element by element, grown, shrunk, copied on write, passed as a protected argument and read from an
    /// owned value, iterated by `for var` loops, over a module variable, a local and a nested place, around a live
    /// loop, a loan to a call and the store of a pinned list, which copies it; maps are looked up, grown, emptied,
    /// iterated and nested; collections, and values holding them, are compared and printed through their helpers;
    /// the host array `warm.spots` is iterated by a `for var` loop and a snapshot loop, written and copied;
    /// the trap comes from a function holding counted locals and a protection, which its cleanup handler and
    /// the host entry release (milestone 5 design 8.7).
    private static final String MODULE = """
            enum Shape { Circle(f32), Square(i32), Point }
            struct Sample {
                count: i32, ratio: f32, name: string, ready: bool
                // warm-up: struct-method
                fn doubled(self) -> Sample {
                    return Sample { count: self.count * 2, ratio: self.ratio, name: self.name, ready: !self.ready };
                }
                // warm-up: operator
                operator +(self, other: Sample) -> Sample {
                    return Sample { count: self.count + other.count, ratio: self.ratio, name: other.name, ready: true };
                }
            }
            // warm-up: struct-module-variable
            var sample = Sample { count: 1, ratio: 0.5, name: "warm", ready: false };
            var calls = 0;
            var ratio = 0.5;
            var ready = false;
            var label = "warm";
            var maybe: string? = null;
            game.level += 1;
            fn inverse(n: i32) -> i32 {
                calls += 1;
                ratio = ratio * 2.0;
                ready = !ready;
                label = label + "ed";
                maybe = label;
                return 1 / n;
            }
            // warm-up: struct-return
            fn sampled(n: i32) -> Sample {
                return Sample { count: n, ratio: 0.25, name: "sampled", ready: true };
            }
            export fn identity(n: i32) -> i32 { return n; }
            print(inverse(1));
            let made = sampled(2);
            print("${made.count} ${made.ratio} ${made.name} ${made.ready}");
            sample.count += made.count;
            sample.name = made.name;
            print("${sample.count} ${sample.name}");
            let doubled = made.doubled();
            print("${doubled.count} ${doubled.ready}");
            print((made + doubled).count);
            print("${calls} ${ratio} ${ready} ${label} ${game.level}");
            print(maybe == null || maybe != label);
            print(warm.twice(2));
            warm.retarget();
            print(warm.twice(2));
            print(random.nextI32(6) + random.range(1, 6) + random.range(i32.min, i32.max));
            print(random.nextF32() + random.range(0.0, 1.0));
            // warm-up: match-tag
            fn area(shape: Shape) -> f32 {
                return match shape {
                    Shape.Circle(r) => r * r * 3.0, Shape.Square(s) => f32(s * s), Shape.Point => 0.0,
                };
            }
            // warm-up: match-int
            fn bucket(n: i32) -> i32 {
                return match n {
                    0 | 1000 | 100000 => 0,
                    2..=9 | 20..=99 if n > calls => 1,
                    i32.min..=-1 => 2,
                    _ => 3,
                };
            }
            print("${area(Shape.Circle(1.5))} ${area(Shape.Square(2))} ${bucket(1000)} ${bucket(5)} ${bucket(-4)}");
            let picked = match bucket(7) {
                1 => made,
                _ => Sample { count: 0, ratio: 0.0, name: "none", ready: false },
            };
            if let Sample { count: 2, name, .. } = picked {
                print(name);
            }
            // warm-up: match-float
            fn sign(x: f32) -> i32 {
                return match x { 0.0 => 0, -0.0 => 1, f32.nan => 2, 0.5..=1.0 => 3, 2.5 => 4, 3.0..4.0 => 5, _ => 6 };
            }
            // warm-up: match-string
            fn word(s: string) -> i32 {
                return match s { "north" => 0, "south" => 1, "Aa" | "BB" => 2, "a".."n" => 3, _ => 4 };
            }
            print("${sign(0.0)} ${sign(-0.0)} ${sign(f32.nan)} ${sign(0.75)} ${sign(2.5)} ${sign(3.5)} ${sign(9.0)}");
            print(word("south") + word("BB") * 10 + word("cat") * 100 + word("zebra") * 1000 + word("Ab") * 10000);
            // warm-up: vector-math
            var drift = vec3(1.0, 2.0, 3.0);
            drift += 0.5 * (drift * vec3(2.0, 2.0, 2.0) / vec3(1.0, 1.0, 4.0) - drift) / 0.5;
            print("${-drift} ${-quat(0.0, 0.0, 0.0, 1.0)}");
            let turn = quat.fromAxisAngle(vec3(0.0, 0.0, 1.0), 1.0);
            let near = quat(0.0, 0.0, 0.01, 0.99995).normalized();
            let still = quat(0.0, 0.0, 0.0, 1.0);
            print("${still.slerp(turn, 0.5)} ${still.slerp(-turn, 0.5)}");
            print("${still.slerp(near, 0.5)} ${still.slerp(-near, 0.5)}");
            print("${drift.normalized()} ${vec2(0.0, 0.0).normalized()} ${vec4(1.0, 2.0, 2.0, 4.0).normalized()}");
            print("${drift.dot(drift)} ${drift.cross(vec3(0.0, 0.0, 1.0))} ${(turn * near).conjugate().rotate(drift)}");
            fn found(at: Option<i32>) -> i32 { return match at { Some(i) => i, None => -1 }; }
            // warm-up: parse
            fn parsed(text: string) -> f32 { return match f32.parse(text) { Some(x) => x, None => 0.0 }; }
            // warm-up: index-of
            print("${found("warm".indexOf("rm"))} ${found("warm".indexOf("x"))} ${found(i32.parse("-12"))}");
            print("${found(i32.parse("12x"))} ${parsed("2.5e1")} ${parsed("x")}");
            // warm-up: collection-literal
            // warm-up: collection-module-variable
            var cells = [1, 2, 3];
            var words = ["warm", "up"];
            var samples = [sample];
            var shapes = [Shape.Point, Shape.Circle(1.0)];
            var grid = [[1], [2, 3]];
            var fixed: Array<i32> = [4, 5];
            var none: List<i32> = [];
            fn grown() -> i32 {
                cells.add(4);
                return 0;
            }
            fn total(values: List<i32>, n: i32) -> i32 { return values.length + n; }
            fn nested() -> List<List<i32>> { return [[1], [2]]; }
            // warm-up: element-access
            cells[0] += fixed[1];
            words[1] = words[0];
            samples[0].ready = !samples[0].ready;
            shapes[0] = Shape.Square(2);
            print("${cells[0]} ${words[1]} ${samples[0].ready} ${area(shapes[0])} ${grid[1][1]} ${none.length}");
            // warm-up: collection-change
            words.add("ed");
            none.add(1);
            let last = match cells.removeLast() { Some(n) => n, None => 0 };
            let gotten = match cells.get(9) { Some(n) => n, None => -1 };
            print(last + gotten + match none.get(0) { Some(n) => n, None => 0 });
            // warm-up: list-removal
            cells.insert(0, 7);
            cells.insert(cells.length, 8);
            let removed = cells.removeAt(0) + cells.swapRemove(cells.length - 1);
            var refilled = List.filled(2, [removed]);
            let moved = refilled.removeAt(1);
            refilled.insert(0, moved);
            let refilledLength = refilled.toArray().length;
            print(refilled.swapRemove(0).length + Array.filled(1, 0.5).toList().length + refilledLength);
            refilled.clear();
            // warm-up: copy-on-write
            var copied = grid;
            copied[0].add(4);
            print(copied[0].length + grid[0].length);
            // warm-up: protected-argument
            print(total(cells, grown()));
            // warm-up: nested-release
            print(nested()[1][0] + { let t = nested(); t }[0].length);
            // warm-up: collection-in-compound
            struct Bag { items: List<i32>, n: i32 }
            var bags = [Bag { items: cells, n: 1 }];
            print(bags[0].items.length + Bag { items: [1], n: 2 }.items[0]);
            // warm-up: collection-option
            print(match grid.get(0) { Some(row) if row.length > 5 => 0, Some(row) => row.length, None => 0 });
            print(if let Some(bag) = bags.removeLast() { bag.n } else { 0 });
            // warm-up: snapshot-loop
            fn summed(rows: List<List<i32>>) -> i32 {
                var sum = 0;
                for i, row in rows { sum += row.length + i; }
                for value in nested()[1] { sum += value; }
                return sum;
            }
            fn scanned() -> i32 {
                var sum = 0;
                for cell in cells { sum += cell + grown(); }
                return sum;
            }
            print(summed(grid) + scanned());
            // warm-up: for-var
            fn shifted() -> i32 {
                var sum = 0;
                for var cell in cells { cell += 1; sum += cell; }
                for i, var bag in bags { bag.n += i; }
                for var value in grid[1] { value *= 2; }
                for var word in words { word = "${word}!"; }
                var local = [1, 2];
                for var value in local { value -= sum; }
                return sum + local[0];
            }
            // warm-up: live-loop
            fn pulled() -> i32 {
                var sum = 0;
                for var row in grid { for other in grid { row.add(other.length); sum += other.length; } }
                return sum;
            }
            // warm-up: loan
            // warm-up: pinned-store-copy
            fn lent() -> i32 {
                var sum = 0;
                for var cell in cells { sum += total(cells, cell); let kept = cells; sum += kept.length; }
                return sum;
            }
            print(shifted() + pulled() + lent());
            // warm-up: host-array
            fn drifted() -> f32 {
                var sum = 0.0;
                for var spot in warm.spots { spot.x += spot.y; sum += spot.x; }
                for spot in warm.spots { sum += spot.y + warm.spotSum(spot); }
                warm.spots[0].y = sum;
                let kept = warm.spots;
                return sum + kept[0].x + f32(kept.length);
            }
            print(drifted());
            // warm-up: trap-with-counted-locals
            fn held(rows: List<List<i32>>, n: i32) -> i32 {
                var local = rows;
                local[0].add(n);
                return total(cells, inverse(n));
            }
            print(held(grid, 0));
            // warm-up: map-lookup
            // warm-up: map-insertion
            struct Key { x: i32, name: string }
            var counts = [1: 10, 2: 20];
            var names = ["a": [1], "b": []];
            var keyed = [Key { x: 1, name: "k" }: 0.5];
            var weights: Map<f32, string?> = [0.5: null];
            counts[3] = counts[1] + match counts.get(2) { Some(n) => n, None => 0 };
            counts[1] += 1;
            names["c"] = [3];
            keyed[Key { x: 2, name: "j" }] = 1.5;
            weights[-0.0] = "zero";
            print(counts.contains(3) && names.contains("a") && keyed.contains(Key { x: 1, name: "k" }));
            print(weights.contains(f32.nan) || weights.length > 1);
            // warm-up: map-removal
            let removedCount = match counts.remove(2) { Some(n) => n, None => 0 };
            print(removedCount + match names.remove("b") { Some(list) => list.length, None => 0 });
            weights.clear();
            // warm-up: map-iteration
            fn mapped() -> i32 {
                var sum = 0;
                for key, value in counts { sum += key + value; }
                for name, var list in names { list.add(name.length); sum += list.length; }
                for key, var value in keyed { value += f32(key.x); }
                return sum;
            }
            print(mapped());
            // warm-up: map-nesting
            var nestedMaps = [["x": [1]], [:]];
            var copiedMaps = nestedMaps;
            copiedMaps[0]["x"].add(2);
            copiedMaps[1]["y"] = [];
            print(copiedMaps[0]["x"].length + nestedMaps[0]["x"].length);
            // warm-up: collection-equality
            struct Shelf { items: List<i32>, label: string }
            enum Held { Ints(List<i32>), Words(List<string?>), Empty }
            print(counts == [1: 11, 3: 21] && [[0.5], []] != [[f32.nan]] && names != [:]);
            let shelf = Shelf { items: [1], label: "b" };
            print(shelf == Shelf { items: [1], label: "b" } && [Key { x: 1, name: "k" }] == []);
            print(Held.Words(["a", null]) == Held.Words(["a", null]) || Held.Ints([1]) != Held.Empty);
            // warm-up: collection-text
            struct Shown {
                n: i32,
                fn toString(self) -> string { return "#${self.n}"; }
            }
            let texts: List<string?> = ["a\\\"\\n", null, "\\u{1}"];
            print(texts);
            print("${[Shown { n: 1 }]} ${keyed.length} ${[1: [true]]} ${string([vec2(1.0, 2.0)])} ${[0.5]}");
            // warm-up: function-constant
            // warm-up: function-value-call
            // warm-up: function-value-store
            fn warmTwice(x: i32) -> i32 { return x * 2; }
            fn warmPoint(x: i32, label: string) -> vec2 { return vec2(f32(x), f32(label.length)); }
            const warmPicked: fn(i32) -> i32 = warmTwice;
            var warmFunctions: List<fn(i32) -> i32> = [warmTwice];
            var warmCurrent: fn(i32) -> i32 = warmPicked;
            warmFunctions.add(warmCurrent);
            warmCurrent = warmFunctions[1];
            let warmMade = warmPoint;
            print(warmFunctions[0](3) + warmCurrent(1) + warmPicked(2) + i32(warmMade(4, "ab").y));
            // warm-up: lambda-create
            // warm-up: capture-read
            // warm-up: lambda-release
            {
                let items = [1, 2];
                let offset = 3;
                let scale = 0.5;
                var adder: fn(i32) -> i32 = fn(x) => x + offset + i32(scale * 2.0) + items.length;
                let pure = fn(x: i32) => x * 2;
                print(adder(1) + pure(2));
                adder = pure;
                print(adder(1));
            }
            // warm-up: direct-lambda
            // warm-up: scoped-call
            // warm-up: scoped-copy
            fn warmApply(f: fn(i32) -> i32, x: i32) -> i32 { return f(x); }
            fn warmKeep(f: fn(i32) -> i32) -> i32 {
                warmCurrent = f;
                return f(1);
            }
            {
                let items = [1, 2];
                let offset = 3;
                let direct = fn(x: i32) => x + offset + items.length;
                print(direct(1) + warmApply(fn(x) => x * offset + items.length, 2) + warmKeep(fn(x) => x + offset));
                print(warmCurrent(2));
            }
            // warm-up: search-called
            // warm-up: remove-where
            // warm-up: sort-elements
            // warm-up: sort-by
            fn warmOdd(x: i32) -> bool { return x % 2 == 1; }
            {
                var pool = [5, 2, 7, 4];
                var labels = ["b", "c", "a"];
                var weights = [0.5, -1.0];
                let firstOdd = match pool.find(warmOdd) { Some(x) => x, None => 0 };
                let at = match pool.indexWhere(fn(x) => x > firstOdd) { Some(i) => i, None => 0 };
                print(pool.any(warmOdd) && labels.any(fn(s) => s == "a"));
                print(pool.removeWhere(warmOdd) + labels.removeWhere(fn(s) => s == "c") + at);
                pool.sort();
                labels.sortDescending();
                weights.sort();
                pool.sortBy(fn(x) => 0 - x);
                labels.sortByDescending(fn(s) => s);
                weights.sortBy(fn(w) => w);
                print(f32(pool[0] + labels.length) + weights[0]);
            }
            """;

    /// A module whose `removeWhere` predicate traps (milestone 6 design 4.2), so that the cleanup handler and the
    /// host entry unwind the pins of its first pass.
    private static final String REMOVE_WHERE_TRAP_MODULE = """
            var doomed = [1, 0];
            // warm-up: trap-in-remove-where
            print(doomed.removeWhere(fn(x) => 10 / x > 1));
            """;

    /// A module that traps inside a `for var` loop, so that its cleanup handler and the host entry unwind the pin.
    private static final String FOR_VAR_TRAP_MODULE = """
            var items = [1, 2];
            // warm-up: trap-in-for-var
            for var item in items { item += 10 / (item - 1); }
            """;

    /// A module whose lambda traps, so that the cleanup handlers of the lambda's frame and of the frame that
    /// created it release their counted locals.
    private static final String LAMBDA_TRAP_MODULE = """
            {
                let items = [1, 2];
                let divisor = items.length - 2;
                // warm-up: trap-in-lambda
                var divide = fn(x: i32) => x / divisor + items.length;
                print(divide(1));
            }
            """;

    /// A module whose scoped lambda traps (milestone 6 design F11 rule 7), so that the unwind pops its arena
    /// entry with the pin stack.
    private static final String SCOPED_LAMBDA_TRAP_MODULE = """
            fn warmApply(f: fn(i32) -> i32, x: i32) -> i32 { return f(x); }
            {
                let items = [1, 2];
                let divisor = items.length - 2;
                // warm-up: trap-in-scoped-lambda
                print(warmApply(fn(x) => x / divisor + items.length, 1));
            }
            """;

    /// A module whose host function throws a [StackOverflowError], which no handler of the adapter or of the
    /// module catches: the host entry turns it into a `call depth exceeded` trap and marks the counts dirty.
    private static final String OVERFLOWING_HOST_FUNCTION_MODULE = "print(warm.overflow(0));";

    /// A module whose initialiser gives `warm.target` a function to keep, then traps: its installation fails and
    /// retires its slots (milestone 6 design 2.5).
    private static final String FAILED_INSTALLATION_MODULE = """
            warm.target.keepAction(fn() => print("never"));
            print(1 / warm.zero);
            """;

    /// A module that has `warm.target` run the function of [#FAILED_INSTALLATION_MODULE], which traps with
    /// `function unavailable`.
    private static final String UNAVAILABLE_FUNCTION_MODULE = """
            // warm-up: function-unavailable
            warm.target.runAction();
            """;

    /// A module of declared handlers (milestone 6 design 9.2) of the events `warm.hit`, of an `i32`, and
    /// `warm.spotted`, of the struct of [WarmUpTarget.Spot], whose exported function raises both (design 9.4):
    /// the second and third handlers of `warm.hit` trap when it is raised with 1, so that its dispatch takes
    /// the trap path twice, the second trap suppressed by the first (design 9.5). Its other exported function
    /// subscribes a handler that cancels a later subscription, of a counted handler, during the dispatch that
    /// skips it (design 9.3).
    private static final String EVENTS_MODULE = """
            // warm-up: event-handler
            on warm.hit(n) { print(n); }
            on warm.hit(n) { print(10 / (n - 1)); }
            on warm.hit(n) { print(n / (n - 1)); }
            on warm.spotted(spot) { print(spot.x + spot.y); }
            export fn fire(n: i32) {
                // warm-up: event-raise
                events.warm.hit.raise(n);
                // warm-up: event-record-raise
                events.warm.spotted.raise(Spot { x: f32(n), y: 0.5 });
            }
            var victim: Option<Subscription> = None;
            export fn churn(n: i32) {
                let items = [n];
                // warm-up: subscribe
                let canceller = events.warm.hit.subscribe(fn(m) {
                    if let Some(s) = victim {
                        // warm-up: cancel
                        s.cancel();
                    }
                });
                victim = Some(events.warm.hit.subscribe(fn(m) => print(m + items[0])));
                // warm-up: dispatch-skips-cancelled
                events.warm.hit.raise(n);
                canceller.cancel();
            }
            """;

    /// A module of coroutines (milestone 10 design 4.1, 4.3, 4.4): starts one with an `i32`, a `string`, a counted
    /// `List<i32>` and an `f32` frame variable, whose start method retains the list and whose resume method
    /// reloads them after `wait next` and `wait` for seconds, iterates the list across a suspension, reads its
    /// handle's `done`, and starts another that it cancels while it is suspended, which releases its list.
    private static final String COROUTINES_MODULE = """
            coroutine fn half(n: i32) -> f32 {
                wait next;
                return f32(n) * 0.5;
            }
            coroutine fn count(n: i32) -> i32 {
                return n + 1;
            }
            coroutine fn label(s: string) -> string {
                return s;
            }
            coroutine fn steps(n: i32, s: string, items: List<i32>) {
                let x = wait half(n);
                var c = 0;
                c = wait count(n);
                let t = wait label(s);
                wait label(t);
                print(s);
                for item in items {
                    wait x;
                    print(f32(item + c) + x);
                }
            }
            coroutine fn joiner(c: Coroutine) {
                wait c;
            }
            let first = start steps(2, "warm", [1]);
            print(first.done);
            start joiner(first);
            let second = start steps(3, "cancelled", [2]);
            second.cancel();
            """;

    /// A module whose host function throws: the adapter's exception path creates a `java exception` trap.
    private static final String THROWING_HOST_FUNCTION_MODULE = "warm.fail();";

    /// A module whose host function returns `null` for a `string`: the adapter creates a `java returned null` trap.
    private static final String NULL_RESULT_MODULE = "print(warm.nothing());";

    /// A module of Java calls on [WarmUpTarget], which the warm-up's engine declares (milestone 3 design 10). It
    /// constructs the class, calls instance and static methods, reads a field, which checks the value for `null`,
    /// keeps an object in a `ReferenceCell` variable and narrows it with `if let`, runs each conversion form, and
    /// takes the `Ok` and the `Err` of mapped calls, with a `string` error (the first load of an exception
    /// mapping's linkage constant, its handler, `messageOf`) and with an error of a declared class (the handler's
    /// `checkcast`), and matches both outcomes of a mapped call with `match` (milestone 4 design 7.8). It matches
    /// a sealed interface by type (an `instanceof`, a `checkcast` into the binding, and the last cell taken
    /// without a test) and a Java enum by constant (a `getstatic` and an `if_acmpne`), each on both paths
    /// (milestone 4 design 7.7, 10.4). It reads a record that a method returns, and a nullable one as an `Option`
    /// on both paths, and passes records to methods, a non-null one, and nullable ones as `None` and `Some` to
    /// [WarmUpTarget.Sight], and to and from host functions (design 8.2). It writes a field of the struct global
    /// `warm.place`, then the whole value, and reads it (design 8.3). Its exported functions trap: through an
    /// exception no mapping covers, through one a mapped call does not match, and on a `null` result under a
    /// non-null type.
    private static final String JAVA_MODULE = """
            let target = new WarmUpTarget(1);
            var kept: WarmUpTarget? = null;
            kept = target;
            if let held = kept {
                print(held.next() + WarmUpTarget.twice(2));
            }
            print(WarmUpTarget.NAME);
            print(i32(WarmUpTarget.widen(3)) + i32.wrap(WarmUpTarget.widen(4)));
            print(f32.fromDouble(WarmUpTarget.halve(1)));
            print(i32.fromShort(WarmUpTarget.echoShort(i32.toShort(5))));
            print(i32.fromByte(WarmUpTarget.echoByte(i32.toByte(6))));
            print(i32.fromChar(WarmUpTarget.echoChar(i32.toChar(7))));
            if let Ok(number) = target.parse("8") {
                print(number);
            }
            if let Err(message) = target.parse("eight") {
                print(message);
            }
            if let Ok(code) = target.refuse(0) {
                print(code);
            }
            if let Err(refusal) = target.refuse(9) {
                print(refusal.code());
            }
            // warm-up: mapped-call-result
            print(match target.parse("9") { Ok(n) => "${n}", Err(e) => e });
            print(match target.parse("nine") { Ok(n) => "${n}", Err(e) => e });
            // warm-up: match-java-type
            fn sides(shape: Shape) -> i32 {
                return match shape { Round round => 1, Flat flat => 2 };
            }
            // warm-up: match-java-enum
            fn power(mode: Mode) -> i32 {
                return match mode { Mode.ON => 1, Mode.OFF => 0 };
            }
            print(sides(WarmUpTarget.shape(0)) + sides(WarmUpTarget.shape(1)));
            print(power(WarmUpTarget.mode(0)) + power(WarmUpTarget.mode(1)));
            // warm-up: record-from-java
            let spot = target.spot();
            print(spot.x + spot.y);
            fn spotX(found: Option<Spot>) -> f32 {
                return match found { Some(s) => s.x, None => 0.0 };
            }
            print(spotX(target.maybeSpot(true)) + spotX(target.maybeSpot(false)));
            // warm-up: record-to-java
            target.move(spot);
            // warm-up: nullable-record
            let aimed = spotX(Sight.aimed(None)) + spotX(Sight.aimed(Some(spot)));
            print(aimed + spotX(Sight.aimed(target.maybeSpot(true))));
            print(spotX(target.kept()));
            // warm-up: record-host-function
            print(warm.spotSum(warm.spot()));
            // warm-up: struct-global
            warm.place.x += spot.y;
            warm.place = Spot { x: warm.place.y, y: warm.place.x };
            print(warm.place.x + warm.place.y);
            // warm-up: java-conversion
            // warm-up: proxy-call
            fn warmTriple(x: i32) -> i32 { return x * 3; }
            {
                let items = [1, 2];
                print(WarmUpTarget.applyTo(warmTriple, 2) + WarmUpTarget.applyTo(fn(x) => x + items.length, 1));
                WarmUpTarget.runNow(fn() => print(items.length));
            }
            export fn fail() {
                target.fail();
            }
            export fn refuseWrongly() -> i32 {
                if let Ok(code) = target.refuse(-1) {
                    return code;
                }
                return 0;
            }
            export fn nothing() -> string {
                return target.nothing();
            }
            """;

    /// The exported functions of [#JAVA_MODULE], each of which traps.
    private static final List<String> TRAPPING_JAVA_FUNCTIONS = List.of("fail", "refuseWrongly", "nothing");

    /// A module that installs, so that the host can call its exported functions through a typed entry point and
    /// through a boxed call: one of scalars, called through its own method, and one taking and returning the struct
    /// of [WarmUpTarget.Spot], called through its host bridge (milestone 4 design 8.3, 10.4). It publishes a
    /// function, and replaces the host function `warmRoll` with the host's permission (milestone 6 design 7.2,
    /// 7.3). [#IMPORTER_MODULE] imports it.
    private static final String ENTRIES_MODULE = """
            export fn identity(n: i32) -> i32 { return n; }
            export global fn spread(n: i32) -> i32 { return n; }
            export global fn warmRoll(sides: i32) -> i32 { return sides; }
            export fn flipped(spot: Spot) -> Spot { return Spot { x: spot.y, y: spot.x }; }
            export var factor = 2;
            export var names = ["a", "b"];
            export const picked: fn(i32) -> i32 = identity;
            export struct Pair {
                left: i32, right: i32 = 1
                fn sum(self) -> i32 { return self.left + self.right; }
            }
            export fn pair(left: i32) -> Option<Pair> { return Some(Pair { left: left }); }
            """;

    /// A module that imports [#ENTRIES_MODULE]: it calls its functions through script call sites, one of them
    /// returning a struct, takes one as a value, and reads its variables and its constant holding a function
    /// (milestone 6 design 6.6); it calls a method of a type of [#ENTRIES_MODULE] it reaches through an
    /// `Option`, so that installing it checks the fingerprints of a method and of a layout (design 6.5). It calls
    /// the published function through its path, and through the path's value, and calls the replaced host
    /// function, whose call site reaches the module's function (design 7.2, 7.3).
    private static final String IMPORTER_MODULE = """
            import warmUpEntries;
            // warm-up: cross-module-call
            // warm-up: imported-variable
            // warm-up: imported-function-value
            let taken = warmUpEntries.identity;
            // warm-up: path-value-call
            let spreading = spread;
            // warm-up: replaced-host-function
            print(spreading(1) + spread(2) + warmRoll(3));
            let moved = warmUpEntries.flipped(Spot { x: f32(warmUpEntries.factor), y: 0.5 });
            print(taken(1) + warmUpEntries.picked(2) + warmUpEntries.names.length + i32(moved.y));
            if let Some(pair) = warmUpEntries.pair(1) {
                print(pair.sum());
            }
            """;

    private static final String MODULE_NAME = "warmUp";

    /// The name of the module of the metered warm-up.
    private static final String METERED_MODULE_NAME = "meteredWarmUp";

    /// The module of the metered warm-up (milestone 8 design 4.2), compiled metered: a recursive function, whose
    /// entry checks the meter; a heavy branch; a `while` loop, a range loop and loops over a list and a map; the
    /// loops of the helpers that compare, print and look up collections; and a loop that never ends, which a
    /// budget stops, and a recursion, which a call depth stops.
    private static final String METERED_MODULE = """
            var total = 0;
            var held: string? = null;
            var ratio = 0.5;
            struct Person { first: string, last: string }
            var person = Person { first: "a", last: "b" };
            var people = [Person { first: "a", last: "b" }];
            var peopleById: Map<i32, Person> = [1: Person { first: "a", last: "b" }];
            var texts: List<string> = [];
            var labels: Map<string, string> = [:];
            var makers: List<fn() -> string> = [];
            fn grow(k: i32) -> i32 {
                held = "h${k}";
                texts.add("a");
                texts.insert(0, "b");
                texts[0] = "c";
                texts.removeAt(0);
                texts.add("d");
                texts.swapRemove(0);
                texts.removeLast();
                labels["k${k}"] = "v";
                labels.remove("k${k}");
                let tag = "m${k}";
                makers.add(fn() => tag);
                makers.clear();
                texts = List.filled(k, "x");
                // warm-up: metered-whole-store
                person = Person { first: tag, last: tag };
                people[0] = person;
                peopleById[1] = person;
                return texts.length;
            }
            fn charged(k: i32) -> i32 {
                var words = ["${k}b ".trim(), "ab".substring(0, 1), "c" + "${k}"];
                if words[0].contains("b") && words[1].startsWith("a") && words[1].endsWith("a") && words[1] < words[2] {
                    words.sort();
                }
                words.removeWhere(fn(w) => w.length > 5);
                var counts: Map<string, i32> = [:];
                for i in 0..9 {
                    counts["${i}"] = i;
                }
                let gone = match counts.remove("0") { Some(v) => v, None => 0 };
                var copy = words;
                copy.add("${words}");
                let at = match "abc".indexOf("c") { Some(i) => i, None => 0 };
                held = "${ratio}";
                return words.length + counts.length + copy.length + gone + at;
            }
            fn work(k: i32) -> i32 {
                total = math.wrappingAdd(math.wrappingMul(total, 31), k * 7 + (total ^ k) % 1000 * (k % 5));
                total = math.wrappingAdd(math.wrappingMul(total, 31), k * 7 + (total ^ k) % 1000 * (k % 5));
                total = math.wrappingAdd(math.wrappingMul(total, 31), k * 7 + (total ^ k) % 1000 * (k % 5));
                total = math.wrappingAdd(math.wrappingMul(total, 31), k * 7 + (total ^ k) % 1000 * (k % 5));
                return total & 1023;
            }
            // warm-up: metered-entry
            export fn down(n: i32) -> i32 {
                if n > 0 {
                    return down(n - 1) + 1;
                }
                return 0;
            }
            export fn loops(k: i32) -> i32 {
                var sum = 0;
                // warm-up: metered-branch
                if k > 0 {
                    sum = work(k) + work(k + 1) + work(k + 2);
                }
                // warm-up: metered-loop
                while sum < 3 {
                    sum += 1;
                }
                // warm-up: metered-range-loop
                for i in 0..k {
                    sum += i;
                }
                // warm-up: metered-collection-loop
                let numbers = [k, k + 1];
                for n in numbers {
                    sum += n;
                }
                // warm-up: metered-map-loop
                let named = [1: "a", 2: "b"];
                for key, name in named {
                    sum += key;
                }
                // warm-up: metered-helper-loop
                if numbers == [k, k + 1] && named[2] == "b" {
                    print(" ");
                }
                // warm-up: metered-runtime-work
                sum += charged(k);
                // warm-up: metered-size
                sum += grow(k);
                return sum;
            }
            export fn spin(first: i32) -> i32 {
                var n = first;
                while true {
                    n += 1;
                }
            }
            """;

    /// The name of the module of the timed warm-up.
    private static final String TIMED_MODULE_NAME = "timedWarmUp";

    /// The event the timed warm-up's engine declares, of an `i32`.
    private static final String TIMED_EVENT = "timed.hit";

    /// The event of a reference the timed warm-up's engine declares, whose boxed raise builds a timing layer of a
    /// reference parameter, as a raise of a struct or a Java object does.
    private static final String TIMED_NAMED_EVENT = "timed.named";

    /// The module of the timed warm-up (milestone 9 design 4.3): a handler, which a dispatch switches the timer to;
    /// a function that raises the event and passes a function to Java, which calls it back; and one that traps.
    private static final String TIMED_MODULE = """
            var total = 0;
            on timed.hit(n) { total += n; }
            export fn fire(n: i32) -> i32 {
                // warm-up: timed-switch
                events.timed.hit.raise(n);
                // warm-up: timed-callback
                timed.run(fn() { total += 1; });
                return total;
            }
            export fn fail(n: i32) -> i32 {
                return 1 / n;
            }
            """;

    /// The timed warm-up's host function `timed.run`, `(Runnable)V`, which calls back the function it is given.
    private static final MethodHandle RUN_CALLBACK = runCallback();

    /// The execution budget under which `spin` traps, in steps.
    private static final long METERED_BUDGET = 1000;

    /// The call depth under which `down` traps, in units, and the levels it recurses: past a host entry's 12, so
    /// that the trap is raised at the entry of a recursive call, in script code (milestone 8 design TR4).
    private static final int METERED_CALL_DEPTH = 40;

    /// The VM size under which `loops` traps, in bytes.
    private static final long METERED_VM_SIZE = 1;

    /// The host array of [WarmUpTarget.Spot] the warm-up's engine declares and its module iterates, writes and copies.
    private static final String SPOTS = "warm.spots";

    /// The events the warm-up's engine declares and [#EVENTS_MODULE] handles and raises.
    private static final String HIT_EVENT = "warm.hit";

    private static final String SPOTTED_EVENT = "warm.spotted";

    /// The shape descriptor of the storages of [#warmUpStorages(List)]: a column of every kind, the last one holding
    /// storages of [#ELEMENT_DESCRIPTOR].
    private static final String STORAGE_DESCRIPTOR = "TZIJFRC/{}/Warm";

    /// The shape descriptor of the maps of [#warmUpMaps(ColumnShape, List)]: an `i32` key, and a value with a column
    /// of every kind, then one holding lists of `i32` and one holding such maps.
    private static final String MAP_DESCRIPTOR = "I:TZIJFRCM/{}/Warm";

    /// The shape descriptor of a list of `i32`.
    private static final String ELEMENT_DESCRIPTOR = "I//i32";

    /// The shape descriptor of a list of function values.
    private static final String FUNCTIONS_DESCRIPTOR = "V//fn(i32) -> i32";

    /// The elements [#warmUpStorages(List)] appends to a storage of capacity 1: it grows to 8, then doubles.
    private static final int GROWN_LENGTH = 8;

    /// The length of the storages [#warmUpFunctionMembers(ColumnShape, List)] sorts and compacts: enough for
    /// several merge passes and permutation cycles.
    private static final int WARM_SORT_LENGTH = 5;

    /// The shape descriptors of lists of `i32`, `i64`, `f32` and `string`, the elements `sort` sorts.
    private static final List<String> SORTED_ELEMENT_DESCRIPTORS =
            List.of(ELEMENT_DESCRIPTOR, "J//i64", "F//f32", "R//string");

    /// More linkage constants than the JDK resolves through one bootstrap method handle before it customizes the
    /// handle, spinning a `LambdaForm` class (`java.lang.invoke.MethodHandle.CUSTOMIZE_THRESHOLD`, 127 by default),
    /// with a margin. The JVM resolves the bootstrap `Linkage.entry` to one handle for every unit, so without them
    /// the customization would come with the constants of later modules, at any depth of the stack.
    private static final int LINKAGE_CONSTANTS = 256;

    /// More protections than the pin stack holds at first, so that it grows.
    private static final int PROTECTIONS = 17;

    /// The capacity of the warm-up's snippet caches: smaller than the number of snippets it evaluates, so that both
    /// caches evict as well as hit.
    private static final int SNIPPET_CACHE_CAPACITY = 4;

    /// The snippets of the warm-up's handles and evaluations, one of each result shape (plan amendment 25). Each uses
    /// the constant `warm.bonus`, so that redefining it makes each handle compile its snippet again.
    private static final String I32_SNIPPET = "warm.bonus + game.level";

    private static final String F32_SNIPPET = "f32(warm.bonus) * 0.5";
    private static final String BOOL_SNIPPET = "warm.bonus > 0";
    private static final String STRING_SNIPPET = "\"${warm.bonus}\"";
    private static final String VOID_SNIPPET = "game.level += warm.bonus;";

    /// A snippet whose value is a struct, which the host receives as the record [WarmUpTarget.Spot]: through a typed
    /// handle, and as its primary record when evaluated (milestone 4 design 8.3, 10.4).
    private static final String SPOT_SNIPPET = "Spot { x: f32(warm.bonus), y: 0.5 }";

    private RuntimeWarmUp() {}

    /// Defines the globals the warm-up modules use in a runtime of its own, of an engine that declares
    /// [WarmUpTarget], then compiles and installs each module; returns the innermost frame of each module's trap
    /// and of the traps of the Java module's functions. Then runs the host's calls into script code: the exported
    /// function of a module, snippets, and the bridge of a struct global variable.
    private static List<ScriptStackFrame> runGeneratedCode(List<Object> results) {
        var runtime = newRuntime();
        runtime.globals().defineVariable("game.level", BuiltinType.I32, false, 1);
        runtime.globals().defineConstant("warm.bonus", BuiltinType.I32, 1);
        runtime.globals().defineConstant("warm.unused", BuiltinType.I32, 1);
        defineHostFunction(runtime, "warm.twice", lookUp("twice", MethodType.methodType(int.class, int.class)));
        defineHostFunction(
                runtime,
                "warm.retarget",
                lookUp("retarget", MethodType.methodType(void.class, VmRuntime.class))
                        .bindTo(runtime));
        defineHostFunction(runtime, "warm.fail", lookUp("fail", MethodType.methodType(void.class)));
        defineHostFunction(runtime, "warm.overflow", lookUp("overflow", MethodType.methodType(int.class, int.class)));
        defineHostFunction(runtime, "warm.nothing", lookUp("nothing", MethodType.methodType(String.class)));
        // A host function the entries module replaces (milestone 6 design 7.3), which the importer calls.
        defineHostFunction(runtime, "warmRoll", lookUp("twice", MethodType.methodType(int.class, int.class)));
        runtime.globals().permitReplacement("warmRoll", MODULE_NAME + "Entries");
        runtime.globals().defineConstant("warm.zero", BuiltinType.I32, 0);
        defineWarmTarget(runtime);
        defineHostFunction(runtime, "warm.spot", lookUp("spot", MethodType.methodType(WarmUpTarget.Spot.class)));
        defineHostFunction(
                runtime,
                "warm.spotSum",
                lookUp("spotSum", MethodType.methodType(float.class, WarmUpTarget.Spot.class)));
        var structGlobal = defineStructGlobal(runtime);
        bindSpots(runtime, results);
        var frames = new ArrayList<ScriptStackFrame>();
        frames.add(installToTrap(runtime, MODULE_NAME, MODULE));
        frames.add(installToTrap(runtime, MODULE_NAME + "ForVar", FOR_VAR_TRAP_MODULE));
        frames.add(installToTrap(runtime, MODULE_NAME + "Lambda", LAMBDA_TRAP_MODULE));
        frames.add(installToTrap(runtime, MODULE_NAME + "ScopedLambda", SCOPED_LAMBDA_TRAP_MODULE));
        frames.add(installToTrap(runtime, MODULE_NAME + "RemoveWhere", REMOVE_WHERE_TRAP_MODULE));
        frames.add(installToTrap(runtime, MODULE_NAME + "Overflowing", OVERFLOWING_HOST_FUNCTION_MODULE));
        // The `call depth exceeded` trap above marked the counts dirty: installing the next module recounts them
        // first.
        // warm-up: recount
        frames.add(installToTrap(runtime, MODULE_NAME + "Throwing", THROWING_HOST_FUNCTION_MODULE));
        frames.add(installToTrap(runtime, MODULE_NAME + "NullResult", NULL_RESULT_MODULE));
        frames.addAll(runJavaModule(runtime));
        frames.add(installToTrap(runtime, MODULE_NAME + "Failed", FAILED_INSTALLATION_MODULE));
        frames.add(installToTrap(runtime, MODULE_NAME + "Unavailable", UNAVAILABLE_FUNCTION_MODULE));
        resolveLinkageConstants(runtime);
        frames.addAll(warmUpEvents(runtime, results));
        warmUpCoroutines(runtime, results);
        warmUpHostCalls(runtime, results);
        warmUpSnippets(runtime, results);
        warmUpStructGlobal(structGlobal, results);
        return frames;
    }

    /// Defines the read-only global variable `warm.target`, a [WarmUpTarget] that keeps the function of
    /// [#FAILED_INSTALLATION_MODULE].
    private static void defineWarmTarget(VmRuntime runtime) {
        var declared = runtime.engineState()
                .javaClasses()
                .declaredClassOf(WarmUpTarget.class)
                .orElseThrow();
        runtime.globals().defineVariable("warm.target", new JavaClassType(declared), true, new WarmUpTarget(0));
    }

    /// Binds the host array [#SPOTS] to two spots, as a host binds arrays to a new VM, and sets its length; then
    /// pins it, as a `for var` loop does, and lends it, as a call does, each of which refuses both (milestone 5
    /// design 6.2).
    private static void bindSpots(VmRuntime runtime, List<Object> results) {
        var spots = requireNonNull(runtime.hostArrays().get(SPOTS));
        var arrays = new Object[] {new float[] {1, 2}, new float[] {2, 1}};
        spots.bind(2, arrays);
        spots.setLength(1);
        spots.setLength(2);
        var pinStack = new PinStack();
        var depth = pinStack.depth();
        pinStack.pin(spots.storage());
        refuseSpots(spots, arrays, results);
        pinStack.unwindTo(depth);
        pinStack.protect(spots.storage());
        refuseSpots(spots, arrays, results);
        pinStack.unwindTo(depth);
    }

    /// Binds `spots` to `arrays` again and sets its length, each of which a pin or a loan of it refuses.
    private static void refuseSpots(HostArrayBinding spots, Object[] arrays, List<Object> results) {
        try {
            spots.bind(2, arrays);
        } catch (IllegalStateException refused) {
            results.add(refused.getMessage());
        }
        try {
            spots.setLength(2);
        } catch (IllegalStateException refused) {
            results.add(refused.getMessage());
        }
    }

    /// Creates a runtime as a VM of the warm-up's engine has: the engine declares [WarmUpTarget], its exception
    /// [WarmUpTarget.Refusal] and the types of its matches through the internal entry that accepts the runtime
    /// library's package, and the record [WarmUpTarget.Spot] as a struct through its counterpart for structs;
    /// it maps the exceptions of `parse` and `refuse`, and declares `nothing` non-null, though it returns `null`,
    /// and the results of `maybeSpot` and `kept` nullable: by options, not by annotations, since JSpecify, which
    /// the library requires statically only, may be missing at run time. [WarmUpTarget.Sight] is declared without
    /// options, so that its nullable record parameter is nullable either way. It declares the host array [#SPOTS].
    private static VmRuntime newRuntime() {
        var builder = Engine.builder().snippetCacheCapacity(SNIPPET_CACHE_CAPACITY);
        var api = ApiAccess.factory();
        api.declareRuntimeSupportClass(builder, WarmUpTarget.Refusal.class, _ -> {});
        api.declareRuntimeSupportClass(builder, WarmUpTarget.Shape.class, _ -> {});
        api.declareRuntimeSupportClass(builder, WarmUpTarget.Round.class, _ -> {});
        api.declareRuntimeSupportClass(builder, WarmUpTarget.Flat.class, _ -> {});
        api.declareRuntimeSupportClass(builder, WarmUpTarget.Mode.class, _ -> {});
        api.declareRuntimeSupportClass(builder, WarmUpTarget.Sight.class, _ -> {});
        api.declareRuntimeSupportStruct(builder, WarmUpTarget.Spot.class);
        builder.declareClass(Runnable.class);
        builder.declareClass(IntUnaryOperator.class);
        // warm-up: host-array
        builder.declareHostArray(SPOTS, ScriptType.of(WarmUpTarget.Spot.class));
        builder.declareEvent(HIT_EVENT, ScriptType.I32);
        builder.declareEvent(SPOTTED_EVENT, ScriptType.of(WarmUpTarget.Spot.class));
        api.declareRuntimeSupportClass(
                builder,
                WarmUpTarget.class,
                target -> target.nullMarked()
                        .nonNull("nothing")
                        .nullable("maybeSpot", "kept")
                        .mapException("parse", NumberFormatException.class)
                        .mapException("refuse", WarmUpTarget.Refusal.class));
        return api.runtimeOf(builder.build().newVm(_ -> {}));
    }

    /// Compiles and installs the module of Java calls, then calls each of its functions that trap; returns the
    /// innermost frame of each trap.
    private static List<ScriptStackFrame> runJavaModule(VmRuntime runtime) {
        var moduleName = MODULE_NAME + "Java";
        runtime.install(compile(runtime, moduleName, JAVA_MODULE));
        var frames = new ArrayList<ScriptStackFrame>();
        for (var functionName : TRAPPING_JAVA_FUNCTIONS) {
            try {
                runtime.call(moduleName, functionName, new Object[0]);
            } catch (ScriptTrap trap) {
                frames.add(trap.scriptStackTrace().getFirst());
                continue;
            }
            throw new IllegalStateException("the warm-up function " + functionName + " did not trap");
        }
        return frames;
    }

    /// Installs a module of [#LINKAGE_CONSTANTS] module variables, each written by the module's code, so that each
    /// one's linkage constant is resolved.
    private static void resolveLinkageConstants(VmRuntime runtime) {
        var text = new StringBuilder();
        for (var index = 0; index < LINKAGE_CONSTANTS; index++) {
            text.append("var v").append(index).append(" = 0;\nv").append(index).append(" += 1;\n");
        }
        runtime.install(compile(runtime, MODULE_NAME + "Linkage", text.toString()));
    }

    /// Installs [#EVENTS_MODULE], which registers its handlers, then raises its events (milestone 6 design 9):
    /// from the module's functions, without a trap, one of them subscribing and cancelling; then with the traps
    /// of two handlers, which the dispatch throws once every handler ran, then passes to a listener that
    /// returns, then to one that throws, which leaves the raise as a `java exception` trap; then from the host,
    /// through an interface and boxed. Then calls each member of the event bridge on the registry of
    /// `warm.hit`, as the bridge does, and subscribes and cancels there. Returns the innermost frame of each trap
    /// that left a raise.
    private static List<ScriptStackFrame> warmUpEvents(VmRuntime runtime, List<Object> results) {
        var moduleName = MODULE_NAME + "Events";
        runtime.install(compile(runtime, moduleName, EVENTS_MODULE));
        runtime.call(moduleName, "fire", new Object[] {2});
        runtime.call(moduleName, "churn", new Object[] {2});
        var frames = new ArrayList<ScriptStackFrame>();
        // warm-up: handler-trap
        frames.add(callToTrap(runtime, moduleName, "fire", 1));
        var events = runtime.events();
        // warm-up: trap-listener
        events.setListener((path, trap) -> results.add(path + trap.kind()));
        runtime.call(moduleName, "fire", new Object[] {1});
        // warm-up: listener-throw
        events.setListener((path, trap) -> {
            throw new IllegalStateException(path, trap);
        });
        frames.add(callToTrap(runtime, moduleName, "fire", 1));
        events.setListener(null);
        // warm-up: host-raise
        events.event(HIT_EVENT, IntConsumer.class).accept(2);
        events.raise(SPOTTED_EVENT, new Object[] {new WarmUpTarget.Spot(1, 2)});
        warmUpEventRegistry(events.registry(HIT_EVENT), results);
        return frames;
    }

    /// Installs [#COROUTINES_MODULE] and advances the VM, in a transaction rolled back, in one committed, then
    /// until its coroutines end, which links both starters' and the resume slots' linkage entries and the
    /// scheduler's resumer, runs the journal, and runs joins, results and cascades; then drives a coroutine of
    /// [#resumeWarm(FunctionValue, CoroutineFrame)] through each member of its frame and of its starter, as
    /// generated code does.
    private static void warmUpCoroutines(VmRuntime runtime, List<Object> results) {
        runtime.install(compile(runtime, MODULE_NAME + "Coroutines", COROUTINES_MODULE));
        // The first coroutine waits, holding its list: a root of a recount.
        results.add(runtime.scheduler().heldReferences().size());
        // A transaction's journal records the scheduler and the frames a tick changes, which a rollback writes back
        // and a commit releases (milestone 10 design 7.4).
        try {
            runtime.transaction(() -> {
                runtime.advance(1);
                throw new IllegalStateException("rolled back");
            });
        } catch (IllegalStateException rolledBack) {
            results.add(rolledBack.getMessage());
        }
        runtime.transaction(() -> runtime.advance(1));
        for (var tick = 0; tick < COROUTINE_TICKS; tick++) {
            runtime.advance(1);
        }
        var target = lookUp("resumeWarm", MethodType.methodType(int.class, FunctionValue.class, CoroutineFrame.class));
        var layout = new CaptureLayout(List.of("n"), List.of("x"), List.of("l"), List.of("s"));
        var slot = new FunctionSlot(FunctionIdentity.coroutine(MODULE_NAME, "warm"), layout, target);
        var starter = new CoroutineStarter(runtime.scheduler(), ModuleIndex.NONE, false);
        var frame = starter.create(slot, 0, 0, 0, 0);
        frame.storeInt(0, 1);
        frame.storeFloat(0, HALF_SECOND);
        frame.storeLong(0, 1);
        frame.storeReference(0, MODULE_NAME);
        var handle = starter.start(frame);
        results.add(handle.done());
        // The borrow checker's assertion at a suspension, which code compiled with it calls.
        BorrowChecks.checkSuspension(frame, 1);
        runtime.advance(1);
        handle.cancel();
        results.add(handle.done());
        warmUpJoins(runtime, results);
    }

    /// Drives a coroutine of [#resumeWarmJoiner(FunctionValue, CoroutineFrame)] through the joins of the
    /// children of [#resumeWarmChild(FunctionValue, CoroutineFrame)] it owns, each finished with a result whose
    /// first scalar is of another kind, the last one without a result, as generated code does.
    private static void warmUpJoins(VmRuntime runtime, List<Object> results) {
        var childTarget =
                lookUp("resumeWarmChild", MethodType.methodType(int.class, FunctionValue.class, CoroutineFrame.class));
        var childSlot = new FunctionSlot(
                FunctionIdentity.coroutine(MODULE_NAME, "child"),
                new CaptureLayout(List.of("kind"), List.of(), List.of()),
                childTarget);
        var owningStarter = new CoroutineStarter(runtime.scheduler(), ModuleIndex.NONE, true);
        var joinerTarget =
                lookUp("resumeWarmJoiner", MethodType.methodType(int.class, FunctionValue.class, CoroutineFrame.class));
        var joinerSlot = new FunctionSlot(
                FunctionIdentity.coroutine(MODULE_NAME, "joiner"),
                new CaptureLayout(List.of(), List.of("sum"), List.of("a", "b", "c", "d", "e")),
                joinerTarget);
        var starter = new CoroutineStarter(runtime.scheduler(), ModuleIndex.NONE, false);
        var joiner = starter.create(joinerSlot, 0, 0, 0, 0);
        for (var kind = 0; kind < JOINED_CHILDREN; kind++) {
            var scalars = kind < JOINED_CHILDREN - 1 ? 1 : 0;
            var child = owningStarter.create(childSlot, scalars, scalars, scalars, scalars);
            child.storeInt(0, kind);
            joiner.storeReference(kind, owningStarter.start(child));
        }
        results.add(starter.start(joiner).done());
    }

    /// Calls the exported function `functionName` of the module `moduleName` with `argument`, which must trap;
    /// returns the innermost frame of its trap.
    private static ScriptStackFrame callToTrap(
            VmRuntime runtime, String moduleName, String functionName, int argument) {
        try {
            runtime.call(moduleName, functionName, new Object[] {argument});
        } catch (ScriptTrap trap) {
            return trap.scriptStackTrace().getFirst();
        }
        throw new IllegalStateException("the warm-up function " + functionName + " did not trap");
    }

    /// Calls each member of the event bridge on `registry`, which holds a handler, as a dispatch does
    /// (milestone 6 design 9.5): enters and leaves the call of its last handler, subscribes that handler again
    /// and cancels it (design 9.3), as a module's code does, and ends the dispatch; then begins another, and
    /// applies the trap policy to a trap, which ends it.
    private static void warmUpEventRegistry(EventRegistry registry, List<Object> results) {
        var snapshot = registry.snapshot();
        var value = EventRegistry.activeValue(snapshot, EventRegistry.size(snapshot) - 1);
        if (value == null) {
            throw new IllegalStateException("the warm-up's handler is not active");
        }
        var depth = registry.enter(value);
        registry.leave(depth);
        new EventSubscriber(registry, MODULE_NAME, ModuleIndex.NONE, Long.MAX_VALUE)
                .subscribe(value)
                .cancel();
        registry.finish(null);
        var again = registry.snapshot();
        results.add(requireNonNull(EventRegistry.activeValue(again, EventRegistry.size(again) - 1)));
        try {
            results.add(IntegerArithmetic.divide(1, 0));
        } catch (ScriptTrap trap) {
            try {
                registry.finish(registry.trapped(trap, depth, null));
            } catch (ScriptTrap thrown) {
                results.add(thrown.kind());
            }
        }
    }

    /// Compiles and installs the module `text`, which must trap; returns the innermost frame of its trap.
    private static ScriptStackFrame installToTrap(VmRuntime runtime, String moduleName, String text) {
        try {
            runtime.install(compile(runtime, moduleName, text));
        } catch (ScriptTrap trap) {
            return trap.scriptStackTrace().getFirst();
        }
        throw new IllegalStateException("the warm-up module " + moduleName + " did not trap");
    }

    private static CompilationResult compile(VmRuntime runtime, String moduleName, String text) {
        var compiled = Compiler.compile(
                Source.of(moduleName + ".script", text),
                moduleName,
                runtime.globals().scope());
        if (compiled.hasErrors()) {
            throw new IllegalStateException("the warm-up module does not compile: " + compiled.diagnostics());
        }
        return compiled;
    }

    /// Compiles [#ENTRIES_MODULE] and [#IMPORTER_MODULE] together, listed importer first, as a host's batch is
    /// (milestone 6 design 6.4); installs the first, calls each of its exported functions through a typed entry
    /// point and through a boxed call, as a host function deep in a script's recursion may (design 5.3), then
    /// installs [#IMPORTER_MODULE], whose interface fingerprints are checked.
    private static void warmUpHostCalls(VmRuntime runtime, List<Object> results) {
        var moduleName = MODULE_NAME + "Entries";
        var importerName = MODULE_NAME + "Importer";
        var modules = BatchCompiler.compileAll(
                        List.of(
                                new BatchSource(Source.of(importerName + ".script", IMPORTER_MODULE), importerName),
                                new BatchSource(Source.of(moduleName + ".script", ENTRIES_MODULE), moduleName)),
                        runtime.globals().scope(),
                        CompilerSettings.PRODUCTION)
                .stream()
                .map(ModuleCompilation::result)
                .toList();
        for (var compiled : modules) {
            if (compiled.hasErrors()) {
                throw new IllegalStateException("the warm-up module does not compile: " + compiled.diagnostics());
            }
        }
        runtime.install(modules.getFirst());
        results.add(
                runtime.function(moduleName, "identity", IntUnaryOperator.class).applyAsInt(1));
        results.add(String.valueOf(runtime.call(moduleName, "identity", new Object[] {1})));
        var spot = new WarmUpTarget.Spot(1, 2);
        // warm-up: bridge-function
        var flipped = runtime.function(moduleName, "flipped", SpotFunction.class, spotFunctionMethod());
        results.add(flipped.apply(spot));
        // warm-up: bridge-call
        results.add(String.valueOf(runtime.call(moduleName, "flipped", new Object[] {spot})));
        runtime.install(modules.getLast());
    }

    /// Calls a snippet handle of each result shape, and evaluates a snippet of each, through the proxies and the
    /// adapters a host's handles and evaluations use (plan amendment 25). Then invalidates the redefinition switch
    /// point with a redefinition no snippet uses, so that the next call of each handle relinks it to the same
    /// snippet, and redefines the constant every snippet uses, so that the next call compiles it again
    /// (design 6.4).
    private static void warmUpSnippets(VmRuntime runtime, List<Object> results) {
        var snippets = runtime.snippets();
        var handles = new SnippetHandles(
                snippets.handle(I32_SNIPPET, ExpectedResult.of(BuiltinType.I32), IntSupplier.class),
                snippets.handle(F32_SNIPPET, ExpectedResult.of(BuiltinType.F32), FloatSnippet.class),
                snippets.handle(BOOL_SNIPPET, ExpectedResult.of(BuiltinType.BOOL), BooleanSupplier.class),
                snippets.handle(STRING_SNIPPET, ExpectedResult.of(BuiltinType.STRING), StringSnippet.class),
                snippets.handle(VOID_SNIPPET, ExpectedResult.of(BuiltinType.UNIT), Runnable.class),
                // warm-up: record-snippet
                snippets.handle(SPOT_SNIPPET, spotResult(runtime), SpotSnippet.class));
        handles.callEach(results);
        evaluateEach(snippets, results);
        runtime.globals().defineConstant("warm.unused", BuiltinType.I32, 2);
        handles.callEach(results);
        evaluateEach(snippets, results);
        runtime.globals().defineConstant("warm.bonus", BuiltinType.I32, 2);
        handles.callEach(results);
        evaluateEach(snippets, results);
    }

    /// Defines the global variable `warm.place` of the struct of [WarmUpTarget.Spot], which compiles its bridge
    /// unit and writes its initial value through it (milestone 4 design 8.3), and which [#JAVA_MODULE] reads and
    /// writes.
    private static GlobalEntry defineStructGlobal(VmRuntime runtime) {
        var token = ScriptType.of(WarmUpTarget.Spot.class);
        var type = HostTypes.toType(token, runtime.engineState().javaClasses());
        var signature = new VariableSignature(type, false, WarmUpTarget.Spot.class);
        return runtime.defineVariable("warm.place", signature, new WarmUpTarget.Spot(1, 2));
    }

    /// Reads and writes the struct global `entry` through the proxies of its bridge, as a host's handle does
    /// (milestone 4 design 8.3, 10.4): the proxies' classes and adaptations are the same for every record.
    private static void warmUpStructGlobal(GlobalEntry entry, List<Object> results) {
        var bridge = entry.structBridge();
        if (bridge == null) {
            throw new IllegalStateException("the warm-up's struct global has no bridge");
        }
        results.add(bridge.getter().get());
        bridge.setter().set(new WarmUpTarget.Spot(2, 1));
        results.add(bridge.getter().get());
    }

    /// Evaluates the snippet of each result shape twice: the second evaluation finds it in the VM's cache.
    private static void evaluateEach(VmSnippets snippets, List<Object> results) {
        for (var text : List.of(I32_SNIPPET, F32_SNIPPET, BOOL_SNIPPET, STRING_SNIPPET, VOID_SNIPPET, SPOT_SNIPPET)) {
            for (var evaluation = 0; evaluation < 2; evaluation++) {
                // A snippet without a value evaluates to null, which the results must not contain.
                results.add(String.valueOf(snippets.evaluate(text)));
            }
        }
    }

    /// Returns the result a typed handle of [#SPOT_SNIPPET] expects: the struct `Spot`, as [WarmUpTarget.Spot].
    private static ExpectedResult spotResult(VmRuntime runtime) {
        return HostTypes.expectedResultOf(
                ScriptType.of(WarmUpTarget.Spot.class), runtime.engineState().javaClasses());
    }

    private static void defineHostFunction(VmRuntime runtime, String path, MethodHandle implementation) {
        var signature = HostFunctions.signatureOf(
                path, implementation.type(), runtime.engineState().javaClasses());
        runtime.defineFunction(path, signature, implementation);
    }

    /// Returns the method of [SpotFunction], which is not a host interface: its package is not exported.
    private static Method spotFunctionMethod() {
        try {
            return SpotFunction.class.getMethod("apply", WarmUpTarget.Spot.class);
        } catch (NoSuchMethodException exception) {
            throw new IllegalStateException("the warm-up's interface has no method apply", exception);
        }
    }

    private static MethodHandle lookUp(String methodName, MethodType type) {
        try {
            return MethodHandles.lookup().findStatic(RuntimeWarmUp.class, methodName, type);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("a warm-up host function is missing: " + methodName, exception);
        }
    }

    // The host functions below are package-private, not private, because only their method handles use them.

    /// The host function `warm.twice`, until [#retarget(VmRuntime)] redefines it as [#negated(int)].
    static int twice(int value) {
        return value * 2;
    }

    static int negated(int value) {
        return -value;
    }

    /// The target of the function values of [#warmUpFunctionValues(ColumnShape, List)]: their `int` capture
    /// plus `argument`.
    static int capturedSum(FunctionValue value, int argument) {
        return value.intCapture(0) + argument;
    }

    /// The host function `warm.retarget`: redefines `warm.twice` with the same signature, which retargets its call
    /// site while the module that calls it runs.
    static void retarget(VmRuntime runtime) {
        defineHostFunction(runtime, "warm.twice", lookUp("negated", MethodType.methodType(int.class, int.class)));
    }

    /// The host function `warm.fail`.
    static void fail() {
        throw new IllegalStateException("the warm-up's failing host function");
    }

    /// The host function `warm.overflow`, which throws the error a script's too deep recursion raises for a
    /// natural `depth`, and returns a negative one.
    static int overflow(int depth) {
        if (depth >= 0) {
            throw new StackOverflowError("the warm-up's overflowing host function");
        }
        return depth;
    }

    /// The host function `warm.spot`, which returns a record the warm-up's engine declares as a struct.
    static WarmUpTarget.Spot spot() {
        return new WarmUpTarget.Spot(1, 2);
    }

    /// The host function `warm.spotSum`, which takes a record the warm-up's engine declares as a struct.
    static float spotSum(WarmUpTarget.Spot spot) {
        return spot.x() + spot.y();
    }

    /// The host function `warm.nothing`.
    static @Nullable String nothing() {
        return null;
    }

    /// The resume method of the warm-up's Java coroutine: suspends until the next tick, with `wait next` or, its
    /// first variable not positive, a wait of no ticks, then reads its frame variables and waits for half a second,
    /// then finishes.
    static int resumeWarm(@Nullable FunctionValue value, CoroutineFrame frame) {
        return switch (frame.state()) {
            case 0 -> frame.intSlot(0) > 0 ? frame.suspendNext(1) : frame.suspendTicks(1, 0);
            case 1 ->
                frame.intSlot(0) + frame.floatSlot(0) + frame.longSlot(0) > 0 && frame.referenceSlot(0) != null
                        ? frame.suspendFor(2, HALF_SECOND)
                        : CoroutineFrame.FINISHED;
            default -> CoroutineFrame.FINISHED;
        };
    }

    /// The resume method of the warm-up's Java children: finishes at once, with a result whose first scalar is of
    /// the kind its frame variable selects, an `int`, a `float`, a reference or a `long`, or without one.
    static int resumeWarmChild(@Nullable FunctionValue value, CoroutineFrame frame) {
        switch (frame.intSlot(0)) {
            case 0 -> frame.finishInt(1);
            case 1 -> frame.finishFloat(HALF_SECOND);
            case 2 -> frame.finishReference(MODULE_NAME);
            case LONG_RESULT_CHILD -> frame.finishLong(1);
            default -> {
                // The last child has no result: the join after it only ends.
            }
        }
        return CoroutineFrame.FINISHED;
    }

    /// The resume method of the warm-up's Java joiner: joins each child its reference frame variables hold, which
    /// has finished, takes its result, and finishes.
    static int resumeWarmJoiner(@Nullable FunctionValue value, CoroutineFrame frame) {
        var sum = 0f;
        for (var index = 0; index < JOINED_CHILDREN; index++) {
            var child = (CoroutineHandle) requireNonNull(frame.referenceSlot(index));
            if (!frame.join(index + 1, child, true)) {
                return CoroutineFrame.SUSPENDED;
            }
            switch (index) {
                case 0 -> sum += frame.takeResultInt();
                case 1 -> sum += frame.takeResultFloat();
                case 2 -> sum += frame.takeResultReference() == null ? 0 : 1;
                case LONG_RESULT_CHILD -> sum += frame.takeResultLong();
                default -> frame.endJoin();
            }
        }
        frame.storeFloat(0, sum);
        return CoroutineFrame.FINISHED;
    }

    /// Calls the accessors of each cell class.
    private static void warmUpCells(List<Object> results) {
        var i32Cell = new I32Cell();
        i32Cell.set(1);
        results.add(i32Cell.get());
        var f32Cell = new F32Cell();
        f32Cell.set(1f / 2);
        results.add(f32Cell.get());
        var i64Cell = new I64Cell();
        i64Cell.set(1);
        results.add(i64Cell.get());
        var boolCell = new BoolCell();
        boolCell.set(true);
        results.add(boolCell.get());
        var stringCell = new StringCell();
        stringCell.set("a");
        results.add(stringCell.get());
        var referenceCell = new ReferenceCell();
        referenceCell.set("a");
        results.add(String.valueOf(referenceCell.get()));
        referenceCell.set(null);
        results.add(referenceCell.get() == null);
    }

    /// Calls each method of the storages on every path (milestone 5 design 8.7), on a shape with a column of every
    /// kind whose collection column holds storages of `i32`: the fill of `filled` with and without elements, index
    /// checks and creations passing and trapping, growth from a small
    /// capacity and by doubling, publication at the end and by insertion, every removal passing and trapping, a
    /// detach retaining nested storages, a clear and a release reaching 0 holders that release nested ones, and the
    /// retains and releases of `null`, of an immortal storage and of one that a retain makes immortal. Then the pin
    /// stack, the borrow checker and the recount.
    private static void warmUpStorages(List<Object> results) {
        var shape = new ColumnShape(STORAGE_DESCRIPTOR);
        var elementShape = new ColumnShape(ELEMENT_DESCRIPTOR);
        var storage = ColumnStorage.create(shape, 1);
        var nested = ColumnStorage.create(elementShape, 1);
        storage.referenceColumn(1)[0] = nested;
        storage.fill();
        ColumnStorage.release(nested);
        ColumnStorage.create(elementShape, 0).fill();
        storage.tagColumn(0)[storage.checkIndex(0)] = 1;
        storage.boolColumn(0)[0] = true;
        storage.intColumn(0)[0] = 1;
        storage.longColumn(0)[0] = 1;
        storage.floatColumn(0)[0] = 1;
        storage.referenceColumn(0)[0] = "a";
        results.add(storage.isShared());
        results.add(ColumnStorage.retain(storage) == storage);
        results.add(storage.isShared());
        var copy = storage.detach();
        ColumnStorage.release(storage);
        for (var index = 0; index < GROWN_LENGTH; index++) {
            copy.reserveSlot();
            copy.referenceColumn(1)[copy.length()] = ColumnStorage.retain(ColumnStorage.createEmpty(elementShape));
            copy.appendSlot();
        }
        copy.reserveSlot();
        copy.insertSlot(copy.checkInsertIndex(1));
        copy.removeAt(1);
        copy.swapRemove(0);
        copy.swapRemove(copy.length() - 1);
        copy.removeLast();
        warmUpStorageTraps(copy, results);
        copy.clear();
        results.add(copy.length());
        results.add(ColumnStorage.release(copy) == null);
        warmUpCounting(shape, elementShape, results);
        warmUpPinStack(elementShape, results);
        warmUpPins(shape, elementShape, results);
        warmUpBorrowChecks(elementShape, results);
        warmUpMaps(elementShape, results);
        warmUpFunctionValues(elementShape, results);
        warmUpFunctionMembers(shape, results);
    }

    /// Calls the members of `removeWhere` and the sorts on every path (milestone 6 design 4.2), on storages of
    /// `shape`, which has a column of every kind: the marks made, then reused, every mark set and cleared, a
    /// compaction that keeps, moves and removes elements holding storages; each kind of key made, then reused, and
    /// sorted both ways, the string keys cleared; the sort of each kind of element; and the sorts of nothing.
    private static void warmUpFunctionMembers(ColumnShape shape, List<Object> results) {
        var storage = ColumnStorage.create(shape, WARM_SORT_LENGTH);
        for (var index = 0; index < WARM_SORT_LENGTH; index++) {
            storage.intColumn(0)[index] = WARM_SORT_LENGTH - index;
            storage.referenceColumn(1)[index] = ColumnStorage.create(new ColumnShape(ELEMENT_DESCRIPTOR), 0);
        }
        storage.checkUnpinned();
        for (var pass = 0; pass < 2; pass++) {
            for (var index = 0; index < WARM_SORT_LENGTH; index++) {
                storage.setIntKey(index, storage.intColumn(0)[index]);
                storage.setLongKey(index, -index);
                storage.setFloatKey(index, index);
                storage.setReferenceKey(index, String.valueOf(index));
            }
            storage.setIntKey(0, 0);
            storage.sortByKeys(pass == 0);
        }
        storage.setFloatKey(0, Float.NaN);
        storage.sortByKeys(false);
        for (var pass = 0; pass < 2; pass++) {
            for (var index = 0; index < WARM_SORT_LENGTH; index++) {
                storage.markForRemoval(index, index % 2 == pass);
            }
        }
        results.add(storage.removeMarked());
        results.add(ColumnStorage.create(shape, 0).removeMarked());
        results.add(ColumnStorage.create(shape, 1).removeMarked());
        storage.sortByKeys(true);
        ColumnStorage.create(shape, 0).sortByKeys(false);
        for (var descriptor : SORTED_ELEMENT_DESCRIPTORS) {
            var sorted = ColumnStorage.create(new ColumnShape(descriptor), WARM_SORT_LENGTH);
            if (sorted.shape().referenceColumns() > 0) {
                Arrays.fill(sorted.referenceColumn(0), "s");
            }
            sorted.sortElements(false);
            sorted.sortElements(true);
            ColumnStorage.create(sorted.shape(), 0).sortElements(false);
        }
        results.add(storage.length());
        ColumnStorage.release(storage);
    }

    /// Adds to `results` what `call` returns, or the kind of the trap it raises.
    private static void addOrTrapKind(List<Object> results, Supplier<Object> call) {
        try {
            results.add(call.get());
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
    }

    /// Runs `call`, and adds to `results` the kind of the trap it raises.
    private static void runOrTrapKind(List<Object> results, Runnable call) {
        try {
            call.run();
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
    }

    /// Calls each check of a storage that traps, so that it traps.
    private static void warmUpStorageTraps(ColumnStorage storage, List<Object> results) {
        var empty = ColumnStorage.createEmpty(storage.shape());
        addOrTrapKind(results, () -> storage.checkIndex(-1));
        addOrTrapKind(results, () -> storage.checkInsertIndex(storage.length() + 1));
        runOrTrapKind(results, () -> storage.removeAt(storage.length()));
        runOrTrapKind(results, () -> storage.swapRemove(-1));
        runOrTrapKind(results, () -> empty.removeLast());
        addOrTrapKind(results, () -> ColumnStorage.create(storage.shape(), -1));
        addOrTrapKind(results, () -> ColumnStorage.create(storage.shape(), Integer.MAX_VALUE));
    }

    /// Retains and releases `null`, an immortal storage and one that a retain makes immortal; releases a list of
    /// lists to 0 holders, which releases its elements; and recounts storages reachable from roots, as a host entry
    /// does after a trap.
    private static void warmUpCounting(ColumnShape shape, ColumnShape elementShape, List<Object> results) {
        results.add(ColumnStorage.retain(null) == null);
        results.add(ColumnStorage.release(null) == null);
        var empty = ColumnStorage.createEmpty(elementShape);
        results.add(ColumnStorage.retain(empty) == empty);
        results.add(ColumnStorage.release(empty) == null);
        var saturated = ColumnStorage.create(elementShape, 0);
        saturated.resetCounts(Integer.MAX_VALUE - 1);
        ColumnStorage.retain(saturated);
        results.add(saturated.isImmortal());
        var nested = ColumnStorage.create(shape, 2);
        nested.referenceColumn(1)[0] = ColumnStorage.create(elementShape, 0);
        nested.referenceColumn(1)[1] = empty;
        var roots = List.of(new VmCounts.Root("warm.nested", nested), new VmCounts.Root("warm.text", "a"));
        nested.resetCounts(2);
        VmCounts.recount(roots);
        results.add(VmCounts.count(roots).getLast().path());
        results.add(ColumnStorage.release(nested) == null);
    }

    /// Protects `null` and more storages than the pin stack holds at first, so that it grows, then unwinds it twice
    /// to the same depth, the second time doing nothing.
    private static void warmUpPinStack(ColumnShape elementShape, List<Object> results) {
        var pinStack = new PinStack();
        var depth = pinStack.depth();
        pinStack.protect((ColumnStorage) null);
        for (var index = 0; index < PROTECTIONS; index++) {
            pinStack.protect(ColumnStorage.create(elementShape, 0));
        }
        pinStack.unwindTo(depth);
        pinStack.unwindTo(depth);
        results.add(pinStack.depth());
    }

    /// Pins a storage holding a nested one and lends it, as a `for var` loop and a call in its body do: a retain of
    /// it copies it, and the copy copies the pinned nested storage; a replacement check passes for `null` and an
    /// unpinned storage, and the check of a pinned storage not lent, which a place through a host array
    /// runs, passes; every check of a pinned storage and of a lent one traps, each length change, a
    /// replacement, the check not lent, a detach and a pin; then the pin stack unwinds each kind of entry.
    private static void warmUpPins(ColumnShape shape, ColumnShape elementShape, List<Object> results) {
        var storage = ColumnStorage.create(shape, 2);
        var nested = ColumnStorage.create(elementShape, 1);
        storage.reserveSlot();
        storage.referenceColumn(1)[0] = nested;
        storage.appendSlot();
        var pinStack = new PinStack();
        var depth = pinStack.depth();
        ColumnStorage.requireReplaceable(null);
        ColumnStorage.requireReplaceable(storage);
        pinStack.pin(storage);
        pinStack.pin(nested);
        storage.checkNotLent();
        var copy = requireNonNull(ColumnStorage.retain(storage));
        results.add(copy != storage && copy.referenceColumn(1)[0] != nested);
        ColumnStorage.release(copy);
        warmUpPinnedTraps(storage, results);
        pinStack.protect(storage);
        warmUpPinnedTraps(storage, results);
        runOrTrapKind(results, () -> storage.checkNotLent());
        runOrTrapKind(results, () -> storage.detach());
        runOrTrapKind(results, () -> pinStack.pin(storage));
        pinStack.unwindTo(depth);
        results.add(pinStack.depth());
        ColumnStorage.release(storage);
    }

    /// Calls each check that traps for `storage`, pinned or lent: each method that changes its length or its order,
    /// the check of `removeWhere` and `sortBy`, and the replacement check.
    private static void warmUpPinnedTraps(ColumnStorage storage, List<Object> results) {
        runOrTrapKind(results, () -> storage.reserveSlot());
        runOrTrapKind(results, () -> storage.insertSlot(0));
        runOrTrapKind(results, () -> storage.removeAt(0));
        runOrTrapKind(results, () -> storage.swapRemove(0));
        runOrTrapKind(results, () -> storage.removeLast());
        runOrTrapKind(results, () -> storage.checkUnpinned());
        addOrTrapKind(results, () -> storage.removeMarked());
        runOrTrapKind(results, () -> storage.sortByKeys(false));
        runOrTrapKind(results, () -> storage.sortElements(false));
        runOrTrapKind(results, () -> storage.clear());
        runOrTrapKind(results, () -> ColumnStorage.requireReplaceable(storage));
    }

    /// Runs each check of the borrow checker passing, then failing for a released storage and a changed one.
    private static void warmUpBorrowChecks(ColumnShape elementShape, List<Object> results) {
        var storage = ColumnStorage.create(elementShape, 0);
        var version = BorrowChecks.read(storage);
        results.add(BorrowChecks.read((ColumnStorage) null));
        BorrowChecks.check(storage, version, 1, 1);
        BorrowChecks.held(storage, 1);
        BorrowChecks.changed(storage);
        BorrowChecks.changed((ColumnStorage) null);
        BorrowChecks.check(storage, BorrowChecks.LIVE_VERSION, 1, 1);
        try {
            BorrowChecks.check(storage, version, 1, 1);
        } catch (AssertionError changed) {
            results.add(changed);
        }
        ColumnStorage.release(storage);
        try {
            BorrowChecks.check(storage, BorrowChecks.read(storage), 1, 1);
        } catch (AssertionError released) {
            results.add(released);
        }
        try {
            BorrowChecks.held(storage, 1);
        } catch (AssertionError released) {
            results.add(released);
        }
    }
    /// Calls each method of maps on every path (milestone 5 design 8.7), on a map keyed by `i32` whose value has a
    /// column of every kind, a list and a map among them: lookups probing the index, insertions growing the map
    /// from a small capacity and by doubling, removals of present and absent keys, an insertion that compacts, a
    /// detach retaining the nested collections, a clear and a release of a map of maps and lists reaching 0
    /// holders; then every check that traps, the pin stack, the borrow checker and a recount naming an entry by its
    /// key.
    private static void warmUpMaps(ColumnShape elementShape, List<Object> results) {
        var shape = new ColumnShape(MAP_DESCRIPTOR);
        var map = MapStorage.create(shape, 1);
        for (var key = 0; key <= GROWN_LENGTH; key++) {
            insertWarmEntry(map, key, elementShape);
        }
        results.add(findWarmEntry(map, GROWN_LENGTH));
        results.add(findWarmEntry(map, -1));
        results.add(Strings.hashNullable(null));
        results.add(map.removedColumn()[map.checkFound(0)]);
        for (var entry = 0; entry < GROWN_LENGTH; entry++) {
            map.removeEntry(entry);
        }
        map.removeEntry(-1);
        for (var key = 0; key <= GROWN_LENGTH; key++) {
            insertWarmEntry(map, key, elementShape);
        }
        results.add(map.length());
        results.add(map.isShared());
        results.add(MapStorage.retain(map) == map);
        var copy = map.detach();
        MapStorage.release(map);
        warmUpMapTraps(copy, results);
        copy.clear();
        results.add(copy.entryCount());
        var nested = MapStorage.create(shape, 1);
        insertWarmEntry(nested, 0, elementShape);
        copy.reserveEntry(Floats.keyBits(0) ^ Strings.hashNullable("a"));
        copy.referenceColumn(2)[copy.entryCount()] = nested;
        copy.appendEntry();
        var roots = List.of(new VmCounts.Root("warm.map", copy));
        VmCounts.recount(roots);
        results.add(VmCounts.count(roots).getLast().path());
        results.add(MapStorage.release(copy) == null);
        warmUpMapCounting(shape, results);
        warmUpMapPins(shape, elementShape, results);
    }

    /// Runs the runtime of function values (milestone 6 design 2, 3) on every path: values of a slot without
    /// captures (an installation's immortal value) and of one with every kind of capture, two of them counted;
    /// their capture accessors and target; retains, releases and protections of `null`, immortal and mortal
    /// values, and a retain that would saturate, which copies; a release to 0 holders releasing a captured list
    /// and function value; a list of function values copied, filled, recounted and cleared; the borrow
    /// checker's checks of values and captures, passing and failing; and the arena, reusing its objects and in
    /// checking mode.
    private static void warmUpFunctionValues(ColumnShape elementShape, List<Object> results) {
        var target = lookUp("capturedSum", MethodType.methodType(int.class, FunctionValue.class, int.class));
        var plain = new FunctionSlot(FunctionIdentity.function(MODULE_NAME, "plain"), CaptureLayout.none(), target);
        var layout =
                new CaptureLayout(List.of("i"), List.of("x"), List.of("l"), List.of("text", "list", "inner"), 1, 2);
        var enclosing = FunctionIdentity.function(MODULE_NAME, "enclosing");
        var slot = new FunctionSlot(FunctionIdentity.lambda(enclosing, 0, 0), layout, target);
        var constant = plain.immortalValue();
        results.add(FunctionValue.retain(constant) == constant);
        results.add(FunctionValue.release(constant) == null);
        results.add(FunctionValue.retain(null) == null);
        results.add(FunctionValue.release(null) == null);
        var inner = warmFunctionValue(slot, elementShape, null);
        var value = warmFunctionValue(slot, elementShape, inner);
        results.add(value.target());
        results.add(value.intCapture(0) + value.floatCapture(0) + value.longCapture(0));
        results.add(value.referenceCapture(0));
        results.add(FunctionValue.retain(value) == value);
        FunctionValue.release(value);
        value.resetHolders(Integer.MAX_VALUE - 1);
        var saturatedCopy = FunctionValue.retain(value);
        value.resetHolders(1);
        results.add(saturatedCopy != value);
        FunctionValue.release(saturatedCopy);
        warmUpFunctionProtections(constant, value, results);
        warmUpFunctionBorrowChecks(value, results);
        warmUpFunctionColumns(value, results);
        warmUpArena(slot, value, results);
        warmUpPoisonedArena(slot, value, results);
        warmUpJavaConversion(constant, value, results);
        results.add(FunctionValue.release(value) == null);
    }

    /// Converts the immortal `constant` and the mortal `value`, which captures a list and another value holding
    /// one, to Java as [IntUnaryOperator]s, then calls each proxy (milestone 6 design 5.2): the constant twice, the
    /// second time from its slot's cache, through an entry that ignores it, and the value through a frozen copy
    /// of it and of what it reaches, whose entry is its slot's target.
    private static void warmUpJavaConversion(FunctionValue constant, FunctionValue value, List<Object> results) {
        var ignoring = MethodHandles.dropArguments(
                lookUp("twice", MethodType.methodType(int.class, int.class)), 0, FunctionValue.class);
        var constantConverter = new JavaAdapter(IntUnaryOperator.class, ignoring);
        var cached = (IntUnaryOperator) constantConverter.toJava(constant);
        results.add(cached.applyAsInt(1));
        results.add(constantConverter.toJava(constant));
        var converter = new JavaAdapter(IntUnaryOperator.class, value.slot().target());
        var frozen = (IntUnaryOperator) converter.toJava(value);
        results.add(frozen.applyAsInt(2));
    }

    /// Returns a mortal value of `slot`, a slot of [#warmUpFunctionValues], with a new list of `elementShape`
    /// and `inner` as its counted captures.
    private static FunctionValue warmFunctionValue(
            FunctionSlot slot, ColumnShape elementShape, @Nullable FunctionValue inner) {
        var value = slot.newValue();
        value.initInt(0, 1);
        value.initFloat(0, 1);
        value.initLong(0, 1);
        value.initReference(0, "a");
        value.initReference(1, ColumnStorage.create(elementShape, 0));
        value.initReference(2, inner);
        return value;
    }

    /// Protects `null`, the immortal `constant` and the mortal `value`, then unwinds.
    private static void warmUpFunctionProtections(FunctionValue constant, FunctionValue value, List<Object> results) {
        var pinStack = new PinStack();
        pinStack.protect((FunctionValue) null);
        pinStack.protect(constant);
        pinStack.protect(value);
        results.add(pinStack.depth());
        pinStack.unwindTo(0);
    }

    /// Runs each check of the borrow checker on function values and their captures, passing, then failing for a
    /// released value and a changed capture.
    private static void warmUpFunctionBorrowChecks(FunctionValue value, List<Object> results) {
        results.add(BorrowChecks.read((FunctionValue) null));
        BorrowChecks.check(value, BorrowChecks.read(value), 1, 1);
        BorrowChecks.held(value, 1);
        BorrowChecks.recordCaptures(value);
        BorrowChecks.checkCapture(value, 1, 1);
        BorrowChecks.changed((ColumnStorage) value.referenceCapture(1));
        try {
            BorrowChecks.checkCapture(value, 1, 1);
        } catch (AssertionError changed) {
            results.add(changed);
        }
        var released = value.slot().newValue();
        released.initReference(2, null);
        FunctionValue.release(released);
        try {
            BorrowChecks.check(released, 0, 1, 1);
        } catch (AssertionError releasedError) {
            results.add(releasedError);
        }
        try {
            BorrowChecks.held(released, 1);
        } catch (AssertionError releasedError) {
            results.add(releasedError);
        }
    }

    /// Makes a list of function values filled with `value`, copies it, recounts it from a root, and clears and
    /// releases both, releasing their holders of `value`.
    private static void warmUpFunctionColumns(FunctionValue value, List<Object> results) {
        var list = ColumnStorage.create(new ColumnShape(FUNCTIONS_DESCRIPTOR), 2);
        list.referenceColumn(0)[0] = value;
        list.fill();
        var copy = list.detach();
        var roots = List.of(new VmCounts.Root("warm.functions", copy));
        results.add(VmCounts.count(roots).getLast().path());
        copy.clear();
        ColumnStorage.release(copy);
        ColumnStorage.release(list);
    }

    /// Pushes more scoped values than the arena holds at first, the last two of slots with more captures, so
    /// that the arena and an object's captures grow; retains the innermost, which captures the one below it,
    /// copying both
    /// to the heap; then pops them all, and pushes again, reusing an object.
    private static void warmUpArena(FunctionSlot slot, FunctionValue value, List<Object> results) {
        var pinStack = new PinStack();
        var plain = new FunctionSlot(slot.identity(), CaptureLayout.none(), slot.target());
        for (var index = 0; index < PROTECTIONS; index++) {
            pinStack.pushScoped(plain);
        }
        var outer = pinStack.pushScoped(slot);
        outer.initReference(1, value.referenceCapture(1));
        var inner = pinStack.pushScoped(slot);
        inner.initReference(1, value.referenceCapture(1));
        inner.initReference(2, outer);
        var copy = requireNonNull(FunctionValue.retain(inner));
        results.add(pinStack.arenaTop());
        pinStack.unwindTo(0);
        results.add(pinStack.pushScoped(plain));
        pinStack.unwindTo(0);
        results.add(FunctionValue.release(copy) == null);
    }

    /// Pushes a scoped value on an arena in checking mode, then pops it, which poisons it: a capture read, a
    /// retain, a protection, a release and a borrow check of it throw the poison error.
    private static void warmUpPoisonedArena(FunctionSlot slot, FunctionValue value, List<Object> results) {
        var pinStack = new PinStack(true);
        var scoped = pinStack.pushScoped(slot);
        scoped.initReference(1, value.referenceCapture(1));
        results.add(pinStack.isChecking());
        pinStack.unwindTo(0);
        results.add(scoped.target());
        try {
            results.add(scoped.intCapture(0));
        } catch (AssertionError poisoned) {
            results.add(poisoned);
        }
        try {
            results.add(requireNonNull(FunctionValue.retain(scoped)));
        } catch (AssertionError poisoned) {
            results.add(poisoned);
        }
        try {
            pinStack.protect(scoped);
        } catch (AssertionError poisoned) {
            results.add(poisoned);
        }
        try {
            FunctionValue.release(scoped);
        } catch (AssertionError poisoned) {
            results.add(poisoned);
        }
        try {
            BorrowChecks.check(scoped, 0, 1, 1);
        } catch (AssertionError poisoned) {
            results.add(poisoned);
        }
    }

    /// Inserts the key `key` into `map`, a map of [#MAP_DESCRIPTOR], as generated code does: reserves its entry,
    /// writes every column, then publishes it.
    private static void insertWarmEntry(MapStorage map, int key, ColumnShape elementShape) {
        map.reserveEntry(key);
        var entry = map.entryCount();
        map.intColumn(0)[entry] = key;
        map.tagColumn(0)[entry] = 1;
        map.boolColumn(0)[entry] = true;
        map.intColumn(1)[entry] = key;
        map.longColumn(0)[entry] = key;
        map.floatColumn(0)[entry] = 1;
        map.referenceColumn(0)[entry] = "a";
        map.referenceColumn(1)[entry] = ColumnStorage.retain(ColumnStorage.createEmpty(elementShape));
        map.appendEntry();
    }

    /// Returns the entry of the key `key` in `map`, a map of [#MAP_DESCRIPTOR], or -1, as a generated lookup finds
    /// it: probing the index from the first slot of the key's hash.
    private static int findWarmEntry(MapStorage map, int key) {
        var index = map.indexColumn();
        var hashes = map.hashColumn();
        var removed = map.removedColumn();
        var keys = map.intColumn(0);
        var slot = map.firstSlot(key);
        while (index[slot] >= 0) {
            var entry = index[slot];
            if (hashes[entry] == key && !removed[entry] && keys[entry] == key) {
                return entry;
            }
            slot = map.nextSlot(slot);
        }
        return -1;
    }

    /// Calls each check of a map that traps, so that it traps.
    private static void warmUpMapTraps(MapStorage map, List<Object> results) {
        addOrTrapKind(results, () -> map.checkFound(-1));
        addOrTrapKind(results, () -> MapStorage.create(map.shape(), -1));
        addOrTrapKind(results, () -> MapStorage.create(map.shape(), Integer.MAX_VALUE));
    }

    /// Retains and releases `null`, an immortal map and one that a retain makes immortal.
    private static void warmUpMapCounting(ColumnShape shape, List<Object> results) {
        results.add(MapStorage.retain(null) == null);
        results.add(MapStorage.release(null) == null);
        var empty = MapStorage.createEmpty(shape);
        results.add(MapStorage.retain(empty) == empty);
        results.add(MapStorage.release(empty) == null);
        var saturated = MapStorage.create(shape, 0);
        saturated.resetCounts(Integer.MAX_VALUE - 1);
        MapStorage.retain(saturated);
        results.add(saturated.isImmortal());
    }
    /// Pins a map holding a list and lends it, as a `for var` loop and a call in its body do: a retain copies it; a
    /// replacement check passes for `null` and an unpinned map; every check of a pinned map and of a lent one
    /// traps; then the pin stack unwinds each kind of entry, a counting protection of a map included; and each
    /// check of the borrow checker on maps runs, passing and failing.
    private static void warmUpMapPins(ColumnShape shape, ColumnShape elementShape, List<Object> results) {
        var map = MapStorage.create(shape, 1);
        insertWarmEntry(map, 0, elementShape);
        var pinStack = new PinStack();
        var depth = pinStack.depth();
        MapStorage.requireReplaceable(null);
        MapStorage.requireReplaceable(map);
        pinStack.protect((MapStorage) null);
        pinStack.protect(map);
        pinStack.unwindTo(depth);
        pinStack.pin(map);
        var copy = requireNonNull(MapStorage.retain(map));
        results.add(copy != map);
        MapStorage.release(copy);
        warmUpPinnedMapTraps(map, results);
        pinStack.protect(map);
        warmUpPinnedMapTraps(map, results);
        runOrTrapKind(results, () -> map.detach());
        runOrTrapKind(results, () -> pinStack.pin(map));
        pinStack.unwindTo(depth);
        results.add(pinStack.depth());
        warmUpMapBorrowChecks(map, results);
    }

    /// Calls each check that traps for `map`, pinned or lent: each method that changes its length, and the
    /// replacement check.
    private static void warmUpPinnedMapTraps(MapStorage map, List<Object> results) {
        runOrTrapKind(results, () -> map.reserveEntry(0));
        runOrTrapKind(results, () -> map.removeEntry(-1));
        runOrTrapKind(results, () -> map.clear());
        runOrTrapKind(results, () -> MapStorage.requireReplaceable(map));
    }

    /// Runs each check of the borrow checker on `map` passing, then failing for a changed map and a released one,
    /// which this releases.
    private static void warmUpMapBorrowChecks(MapStorage map, List<Object> results) {
        var version = BorrowChecks.read(map);
        results.add(BorrowChecks.read((MapStorage) null));
        BorrowChecks.check(map, version, 1, 1);
        BorrowChecks.held(map, 1);
        BorrowChecks.changed(map);
        BorrowChecks.changed((MapStorage) null);
        try {
            BorrowChecks.check(map, version, 1, 1);
        } catch (AssertionError changed) {
            results.add(changed);
        }
        MapStorage.release(map);
        try {
            BorrowChecks.check(map, BorrowChecks.read(map), 1, 1);
        } catch (AssertionError released) {
            results.add(released);
        }
        try {
            BorrowChecks.held(map, 1);
        } catch (AssertionError released) {
            results.add(released);
        }
    }

    /// Calls each accessor of the return registers, and clears their references as a host entry does on a trap; then
    /// the support methods that return through them.
    private static void warmUpRegisters(List<Object> results) {
        var registers = new ReturnRegisters();
        warmUpVectorMath(results, registers);
        warmUpNumbers(results, registers);
        registers.setInt(0, 1);
        results.add(registers.getInt(0));
        registers.setFloat(0, 1f / 2);
        results.add(registers.getFloat(0));
        registers.setLong(0, 1L);
        results.add(registers.getLong(0));
        registers.setReference(0, "a");
        results.add(String.valueOf(registers.takeReference(0)));
        registers.setReference(0, "a");
        registers.clearReferences();
        results.add(registers.takeReference(0) == null);
    }

    /// Calls each method of `VectorMath` on both of its paths: a vector of length zero, and any other.
    private static void warmUpVectorMath(List<Object> results, ReturnRegisters registers) {
        results.add(VectorMath.normalized2(registers, 0, 0));
        results.add(VectorMath.normalized2(registers, 1, 1));
        results.add(VectorMath.normalized3(registers, 0, 0, 0));
        results.add(VectorMath.normalized3(registers, 1, 1, 1));
        results.add(VectorMath.normalized4(registers, 0, 0, 0, 0));
        results.add(VectorMath.normalized4(registers, 1, 1, 1, 1));
    }

    /// Calls each method of `Numbers` on every path of its grammar, and of `Float.parseFloat`.
    private static void warmUpNumbers(List<Object> results, ReturnRegisters registers) {
        for (var text : NUMBER_TEXTS) {
            results.add(Numbers.parseI32(registers, text));
            results.add(Numbers.parseI64(registers, text));
            results.add(Numbers.parseF32(registers, text));
        }
    }

    /// Calls the methods of the boundary with Java classes on every path: a value checked, a `null` trapping, an
    /// exception turned into a `java exception` trap, a trap passing through, the error of a mapped exception with
    /// and without a message, and an exception mapping matching and not matching (milestone 3 design 6.2, 7.5).
    private static void warmUpJavaBoundary(List<Object> results) {
        JavaBoundary.checkReturned(results);
        runOrTrapKind(results, () -> JavaBoundary.checkReturned(null));
        var exception = new IllegalStateException("the warm-up's failing Java call");
        var trap = JavaBoundary.trap(exception);
        results.add(trap);
        results.add(JavaBoundary.trap(trap));
        results.add(Overflows.trap(new StackOverflowError()));
        results.add(JavaBoundary.messageOf(exception));
        results.add(JavaBoundary.messageOf(new IllegalArgumentException()));
        var mapping = new ExceptionMapping(List.of(IllegalStateException.class));
        results.add(mapping.matches(exception));
        results.add(mapping.matches(trap));
    }

    /// Calls each checked conversion with a value that fits and with one that does not, which traps.
    private static void warmUpJavaConversions(List<Object> results) {
        results.add(JavaConversions.toShort(results.size()));
        results.add(JavaConversions.toByte(1));
        results.add(JavaConversions.toChar(1));
        addOrTrapKind(results, () -> JavaConversions.toShort(Integer.MAX_VALUE));
        addOrTrapKind(results, () -> JavaConversions.toByte(Integer.MIN_VALUE));
        addOrTrapKind(results, () -> JavaConversions.toChar(-1));
    }

    /// Calls every method of the random generator on every path: seeding, bounded draws that take the rejection
    /// loop of Lemire's method, the full ranges of `i32` and `i64`, and each trap.
    private static void warmUpRandom(List<Object> results) {
        var random = new DeterministicRandom(RANDOM_SEED);
        // A draw over 2³¹ + 1 values is drawn again with a probability of almost 1/2, so some of these redraw.
        for (var draw = 0; draw < REDRAWING_DRAWS; draw++) {
            results.add(random.rangeI32(-1, Integer.MAX_VALUE));
        }
        // A draw over 2⁶³ + 1 values is drawn again with a probability of almost 1/2 too.
        for (var draw = 0; draw < REDRAWING_DRAWS; draw++) {
            results.add(random.rangeI64(-1, Long.MAX_VALUE));
        }
        random.seed(RANDOM_SEED);
        results.add(random.nextI32(Integer.MAX_VALUE));
        results.add(random.nextF32());
        results.add(random.rangeI32(Integer.MIN_VALUE, Integer.MAX_VALUE));
        results.add(random.nextI64(Long.MAX_VALUE));
        results.add(random.rangeI64(Long.MIN_VALUE, Long.MAX_VALUE));
        results.add(random.rangeF32(-1, 1));
        results.add(random.rangeF32(1, 1));
        addOrTrapKind(results, () -> random.nextI32(0));
        addOrTrapKind(results, () -> random.rangeI32(1, 0));
        addOrTrapKind(results, () -> random.nextI64(0));
        addOrTrapKind(results, () -> random.rangeI64(1, 0));
        addOrTrapKind(results, () -> random.rangeF32(Float.NaN, 1));
    }

    /// Calls the `f32` tests: whether a value is finite, and the identity rule on equal values, on `0.0` and `-0.0`,
    /// which it tells apart, and on two NaNs, which it does not.
    private static void warmUpFloats(List<Object> results) {
        results.add(DeterministicMath.isFinite(1f / 2));
        results.add(Floats.identical(0f, 0f));
        results.add(Floats.identical(0f, NEGATIVE_ZERO));
        results.add(Floats.identical(Float.NaN, Float.NaN));
    }

    /// Calls each `i32` operation that generated code calls, with operands that fit and with operands that trap.
    private static void warmUpIntegerMath(List<Object> results, int i) {
        results.add(IntegerArithmetic.add(i, i));
        results.add(IntegerArithmetic.subtract(i, i));
        results.add(IntegerArithmetic.multiply(i, i));
        results.add(IntegerArithmetic.negate(i));
        addOrTrapKind(results, () -> IntegerArithmetic.add(Integer.MAX_VALUE, i));
        addOrTrapKind(results, () -> IntegerArithmetic.subtract(Integer.MIN_VALUE, i));
        addOrTrapKind(results, () -> IntegerArithmetic.multiply(Integer.MAX_VALUE, i + 1));
        addOrTrapKind(results, () -> IntegerArithmetic.negate(Integer.MIN_VALUE));
        addOrTrapKind(results, () -> IntegerArithmetic.divide(Integer.MIN_VALUE, -1));
        results.add(IntegerArithmetic.remainder(Integer.MIN_VALUE, -1));
        addOrTrapKind(results, () -> DeterministicMath.abs(Integer.MIN_VALUE));
    }

    /// Calls each `i64` operation that generated code calls, with operands that fit and with operands that trap.
    private static void warmUpLongMath(List<Object> results, long l) {
        results.add(LongArithmetic.add(l, l));
        results.add(LongArithmetic.subtract(l, l));
        results.add(LongArithmetic.multiply(l, l));
        results.add(LongArithmetic.negate(l));
        results.add(LongArithmetic.divide(l, 1));
        results.add(LongArithmetic.remainder(l, 1));
        results.add(LongArithmetic.toI32(l));
        results.add(LongArithmetic.fromF32(1f / 2));
        addOrTrapKind(results, () -> LongArithmetic.add(Long.MAX_VALUE, l));
        addOrTrapKind(results, () -> LongArithmetic.subtract(Long.MIN_VALUE, l));
        addOrTrapKind(results, () -> LongArithmetic.multiply(Long.MAX_VALUE, l + 1));
        addOrTrapKind(results, () -> LongArithmetic.negate(Long.MIN_VALUE));
        addOrTrapKind(results, () -> LongArithmetic.divide(Long.MIN_VALUE, -1));
        addOrTrapKind(results, () -> LongArithmetic.divide(l, 0));
        addOrTrapKind(results, () -> LongArithmetic.remainder(l, 0));
        results.add(LongArithmetic.remainder(Long.MIN_VALUE, -1));
        addOrTrapKind(results, () -> LongArithmetic.toI32(Long.MAX_VALUE));
        addOrTrapKind(results, () -> LongArithmetic.fromF32(Float.NaN));
        results.add(DeterministicMath.abs(l));
        addOrTrapKind(results, () -> DeterministicMath.abs(Long.MIN_VALUE));
        results.add(DeterministicMath.min(l, l));
        results.add(DeterministicMath.max(l, l));
        results.add(DeterministicMath.clamp(l, l, l));
        results.add(DeterministicMath.sign(l));
        results.add(DeterministicMath.pow(l, 2));
        addOrTrapKind(results, () -> DeterministicMath.pow(l, -1));
        addOrTrapKind(results, () -> DeterministicMath.pow(Long.MAX_VALUE, 2));
        results.add(DeterministicMath.mulDiv(Long.MAX_VALUE, l, -l));
        results.add(DeterministicMath.mulDivRound(l, l, 2));
        results.add(DeterministicMath.mulDivRound(-l, l, 2));
        results.add(DeterministicMath.mulDivCeil(l, l, 2));
        addOrTrapKind(results, () -> DeterministicMath.mulDiv(l, l, 0));
        addOrTrapKind(results, () -> DeterministicMath.mulDiv(Long.MAX_VALUE, Long.MAX_VALUE, 1));
    }

    private static void warmUpMath(List<Object> results, int i, float x) {
        results.add(DeterministicMath.abs(i));
        results.add(DeterministicMath.abs(x));
        results.add(DeterministicMath.min(i, i));
        results.add(DeterministicMath.min(x, x));
        results.add(DeterministicMath.max(i, i));
        results.add(DeterministicMath.max(x, x));
        results.add(DeterministicMath.clamp(i, i, i));
        results.add(DeterministicMath.clamp(x, x, x));
        results.add(DeterministicMath.sign(i));
        results.add(DeterministicMath.sign(x));
        results.add(DeterministicMath.floor(x));
        results.add(DeterministicMath.ceil(x));
        results.add(DeterministicMath.trunc(x));
        results.add(DeterministicMath.trunc(-x));
        results.add(DeterministicMath.round(x));
        results.add(DeterministicMath.round(Float.MAX_VALUE));
        results.add(DeterministicMath.sqrt(x));
        results.add(DeterministicMath.pow(x, x));
        results.add(DeterministicMath.exp(x));
        results.add(DeterministicMath.log(x));
        results.add(DeterministicMath.sin(x));
        results.add(DeterministicMath.cos(x));
        results.add(DeterministicMath.tan(x));
        results.add(DeterministicMath.sin(LARGE_ANGLE));
        results.add(DeterministicMath.cos(LARGE_ANGLE));
        results.add(DeterministicMath.tan(LARGE_ANGLE));
        results.add(DeterministicMath.asin(x));
        results.add(DeterministicMath.acos(x));
        results.add(DeterministicMath.atan(x));
        results.add(DeterministicMath.atan2(x, x));
        results.add(DeterministicMath.hypot(x, x));
        results.add(DeterministicMath.lerp(x, x, x));
    }

    static void run() {
        var results = new ArrayList<Object>();
        results.add(TextForms.of(1));
        results.add(TextForms.of(1L));
        results.add(TextForms.of(1f / 2));
        results.add(TextForms.of(true));
        results.add(TextForms.quoted(null));
        results.add(TextForms.quoted("a\"\\\n\u0001\u007F"));
        results.add(TextForms.list(new String[] {"1", "2"}));
        results.add(TextForms.map(new String[] {"1"}, new String[] {"2"}));
        results.add(Strings.concat("a", "b"));
        results.add(Strings.equalsNullable(null, null));
        results.add(Strings.equalsNullable(null, "a"));
        results.add(Strings.equalsNullable("a", null));
        results.add(Strings.equalsNullable("a", "a"));
        results.add("a".equals(results.getLast()));
        results.add("a".compareTo("b"));
        // The empty string's hash code is zero, which `String.hashCode` records apart from the others.
        results.add("".hashCode());
        warmUpStrings(results);
        results.add(IntegerArithmetic.divide(2, 1));
        results.add(IntegerArithmetic.remainder(2, 1));
        warmUpIntegerMath(results, results.size());
        warmUpFloats(results);
        warmUpMath(results, results.size(), 1f / results.size());
        warmUpLongMath(results, results.size());
        new VmServices(_ -> {}).print("");
        warmUpCells(results);
        warmUpRegisters(results);
        warmUpRandom(results);
        warmUpStorages(results);
        results.add(runGeneratedCode(results));
        try {
            results.add(IntegerArithmetic.divide(1, 0));
        } catch (ScriptTrap trap) {
            results.add(trap.scriptStackTrace());
        }
        try {
            results.add(IntegerArithmetic.remainder(1, 0));
        } catch (ScriptTrap trap) {
            results.add(trap.moduleName());
        }
        addOrTrapKind(results, () -> Strings.substring("", 1, 0));
        results.add(CallDepth.trap(new StackOverflowError(), _ -> null).scriptStackTrace());
        warmUpJavaBoundary(results);
        warmUpJavaConversions(results);
        if (results.contains(null)) {
            throw new IllegalStateException("the runtime warm-up failed");
        }
    }

    /// Runs the metered paths once per process, before the first VM of a metered engine is created (milestone 8
    /// design 4.2): the meter's charges at an entry, a heavy branch and each kind of loop, the stores that change
    /// the VM size, and the trap of each limit it counts, which formats its message and names its owner.
    static void runMetered() {
        var runtime = ApiAccess.factory()
                .runtimeOf(Engine.builder().metering(true).build().newVm(_ -> {}));
        var compiled = Compiler.compile(
                Source.of(METERED_MODULE_NAME + ".script", METERED_MODULE),
                METERED_MODULE_NAME,
                runtime.globals().scope(),
                runtime.engineState().compilerSettings());
        if (compiled.hasErrors()) {
            throw new IllegalStateException("the metered warm-up module does not compile: " + compiled.diagnostics());
        }
        runtime.install(compiled);
        var results = new ArrayList<Object>();
        results.add(runtime.call(METERED_MODULE_NAME, "loops", new Object[] {2}));
        results.add(runtime.call(METERED_MODULE_NAME, "down", new Object[] {2}));
        // warm-up: budget-trap
        runtime.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(METERED_BUDGET));
        results.add(limitTrapOf(runtime, "spin", 0));
        // warm-up: depth-trap
        runtime.setLimits(ResourceLimits.DEFAULT.withCallDepth(METERED_CALL_DEPTH));
        results.add(limitTrapOf(runtime, "down", METERED_CALL_DEPTH));
        // warm-up: size-trap
        runtime.setLimits(ResourceLimits.DEFAULT.withMaxVmSize(METERED_VM_SIZE));
        results.add(limitTrapOf(runtime, "loops", 2));
        // warm-up: allocation-trap
        runtime.setLimits(ResourceLimits.DEFAULT.withAllocationBudget(1));
        results.add(limitTrapOf(runtime, "loops", 2));
        // warm-up: collection-cap-trap
        runtime.setLimits(ResourceLimits.DEFAULT.withMaxCollectionLength(1));
        results.add(limitTrapOf(runtime, "loops", 1));
        // warm-up: string-cap-trap
        runtime.setLimits(ResourceLimits.DEFAULT.withMaxStringLength(1));
        results.add(limitTrapOf(runtime, "loops", 1));
        if (results.contains(null)) {
            throw new IllegalStateException("the metered warm-up failed");
        }
    }

    /// Runs the timed paths once per process, before the first VM of a timed engine is created (milestone 9 design
    /// 4.3): the timing layer of a host entry, of an initialiser, of a trapping call, of a raise from the host, of
    /// a Java callback, of a snippet and of a transaction, a dispatch's switch to a handler's module, and the
    /// figures' reading and reset.
    static void runTimed() {
        var vm = Engine.builder()
                .timing(true)
                .declareClass(Runnable.class)
                .declareEvent(TIMED_EVENT, ScriptType.I32)
                .declareEvent(TIMED_NAMED_EVENT, ScriptType.STRING)
                .build()
                .newVm(_ -> {});
        vm.defineFunction("timed.run", RUN_CALLBACK);
        // warm-up: timed-entry
        vm.load(Source.of(TIMED_MODULE_NAME + ".script", TIMED_MODULE));
        var results = new ArrayList<Object>();
        results.add(vm.call(TIMED_MODULE_NAME, "fire", 1));
        // warm-up: timed-trap
        try {
            results.add(vm.call(TIMED_MODULE_NAME, "fail", 0));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
        // warm-up: timed-raise
        vm.raise(TIMED_EVENT, 2);
        vm.raise(TIMED_NAMED_EVENT, "a");
        results.add(vm.evaluate("1 + 1"));
        vm.transaction(() -> results.add(vm.call(TIMED_MODULE_NAME, "fire", 1)));
        results.addAll(vm.moduleTimings());
        results.addAll(vm.entryPointTimings());
        vm.resetTimings();
        if (results.contains(null)) {
            throw new IllegalStateException("the timed warm-up failed");
        }
    }

    private static MethodHandle runCallback() {
        try {
            return MethodHandles.lookup().findVirtual(Runnable.class, "run", MethodType.methodType(void.class));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Runnable.run cannot be found", exception);
        }
    }

    /// Calls `function` of the metered module with `argument`, which must trap on a limit; returns what the trap
    /// tells.
    private static Object limitTrapOf(VmRuntime runtime, String function, int argument) {
        try {
            runtime.call(METERED_MODULE_NAME, function, new Object[] {argument});
        } catch (ScriptTrap trap) {
            return List.of(trap.getMessage(), trap.limit(), trap.budgetOwner(), trap.scriptStackTrace());
        }
        throw new IllegalStateException("the metered warm-up function " + function + " did not trap");
    }

    /// Calls the methods of strings on Latin-1 and UTF-16 strings, which take different paths through the `String`
    /// methods; `indexOf` finds a string, misses one, and finds the empty one.
    private static void warmUpStrings(List<Object> results) {
        for (var receiver : List.of(" ab ", " \u00e9\u0101 ")) {
            results.add(receiver.length());
            results.add(receiver.hashCode());
            results.add(receiver.startsWith(receiver));
            results.add(receiver.endsWith(receiver));
            results.add(receiver.compareTo("a\u0101"));
            results.add(receiver.equals("a\u0101"));
            results.add(Strings.substring(receiver, 1, 2));
            results.add(Strings.contains(receiver, "a\u0101"));
            results.add(Strings.trim(receiver));
            results.add(Strings.concat(receiver, "a\u0101"));
            results.add(Strings.interpolate(receiver, "a"));
            results.add(Strings.interpolate(receiver, "a", "\u0101"));
            results.add(Strings.interpolate(receiver, "a", "\u0101", receiver));
            results.add(Strings.interpolate(new String[] {receiver, "a", "\u0101", receiver, "b"}));
            results.add(receiver.indexOf(receiver));
            results.add(receiver.indexOf("a\u0101"));
            results.add(receiver.indexOf("b"));
        }
        results.add("".indexOf(""));
    }

    /// A snippet handle's interface with an `f32` result, which no JDK functional interface has. Public, as every
    /// interface of a handle must be.
    public interface FloatSnippet {
        float get();
    }

    /// A typed entry point's interface taking and returning the primary record of the struct `Spot`, exactly as its
    /// host bridge does (milestone 4 design 8.3). Public, so that a proxy can implement it, though not a host
    /// interface: its package is not exported.
    public interface SpotFunction {
        WarmUpTarget.Spot apply(WarmUpTarget.Spot spot);
    }

    /// A snippet handle's interface with a `string` result: `Supplier<String>` returns an `Object` once erased.
    public interface StringSnippet {
        String get();
    }

    /// A snippet handle's interface returning the record of the struct `Spot`. Public, as every interface of a handle
    /// must be.
    public interface SpotSnippet {
        WarmUpTarget.Spot get();
    }

    /// A handle of each result shape.
    private record SnippetHandles(
            IntSupplier i32,
            FloatSnippet f32,
            BooleanSupplier bool,
            StringSnippet string,
            Runnable none,
            SpotSnippet spot) {

        void callEach(List<Object> results) {
            results.add(i32.getAsInt());
            results.add(f32.get());
            results.add(bool.getAsBoolean());
            results.add(string.get());
            none.run();
            results.add(spot.get());
        }
    }
}
