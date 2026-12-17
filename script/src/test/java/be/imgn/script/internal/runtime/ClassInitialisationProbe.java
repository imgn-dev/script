package be.imgn.script.internal.runtime;

import static java.util.Objects.requireNonNull;
import static java.util.Objects.requireNonNullElse;

import be.imgn.script.Engine;
import be.imgn.script.EventTrapListener;
import be.imgn.script.GlobalVariable;
import be.imgn.script.HostArray;
import be.imgn.script.ResourceLimits;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TrapKind;
import be.imgn.script.Vm;
import be.imgn.script.internal.runtime.support.BorrowChecks;
import be.imgn.script.internal.runtime.support.CaptureLayout;
import be.imgn.script.internal.runtime.support.ColumnShape;
import be.imgn.script.internal.runtime.support.ColumnStorage;
import be.imgn.script.internal.runtime.support.DeterministicMath;
import be.imgn.script.internal.runtime.support.DeterministicRandom;
import be.imgn.script.internal.runtime.support.Floats;
import be.imgn.script.internal.runtime.support.FunctionSlot;
import be.imgn.script.internal.runtime.support.FunctionValue;
import be.imgn.script.internal.runtime.support.IntegerArithmetic;
import be.imgn.script.internal.runtime.support.Numbers;
import be.imgn.script.internal.runtime.support.PinStack;
import be.imgn.script.internal.runtime.support.ReturnRegisters;
import be.imgn.script.internal.runtime.support.Strings;
import be.imgn.script.internal.runtime.support.TextForms;
import be.imgn.script.internal.runtime.support.VectorMath;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntBinaryOperator;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;
import java.util.function.IntUnaryOperator;
import org.jspecify.annotations.Nullable;

/// Runs in a JVM of its own, started by [WarmUpCoverageTest] with class initialisation logged: it runs the
/// warm-up, defines globals and host functions, compiles and installs a module, creates snippet handles,
/// initialises [Start], calls every support method with extreme arguments and runs the module's generated code
/// (prints, calls, module variables, a `string?` one among them, and global variables, host functions, `random`,
/// traps, a stack overflow), deep in a recursion the paths by which the host and scripts call each other (host
/// functions of the warm-up's shapes and of new ones, calls back into the module, snippet handles of each result
/// shape across an invalidation, evaluations, and calls of a declared Java class with both exception paths, null
/// checks, conversions and matches of its nested types), then initialises [End]. A class initialised between the
/// two markers is one the warm-up missed, which a script could initialise first at the edge of the stack (design
/// 4, milestone 2 design 10.2, milestone 3 design 10).
///
/// It exits with a failure if a path did not end as it should, so that the check cannot pass by skipping one.
public final class ClassInitialisationProbe {

    /// Mode 0 of `run`, and path 0 of `deep`, return at once. They run before [Start], so that the host's first
    /// call of each typed entry point, which links the handle and the proxy on the host's side, stays out of the
    /// check. Other modes and paths run generated code.
    ///
    /// The paths of `deep` run at the bottom of a recursion: path 1 uses a global variable, the host functions
    /// of the shapes the warm-up uses, a VM's and an engine's host function of shapes it does not use (so
    /// linked when they were defined), host functions that call back into the module (through the typed entry
    /// points and boxed calls of a function of scalars and of a function taking and returning a struct, called
    /// through its host bridge, milestone 4 design 8.3) and run snippets, the struct global `probe.spot` (a
    /// field and the whole value written, then read), and a function and a method returning a struct of every
    /// register kind, an operator definition returning one, and a struct module variable updated field by field
    /// (milestone 4 design 5, 10.4), then matches the warm-up runs: on a sum type's tags, on sparse `i32`
    /// literals and ranges with a shared guard, with a struct value, an `if let` with a struct pattern, and on
    /// `f32` and `string` values (design 7.7), and runs the operations of the built-in structs and prints their
    /// text form (design 7.9), and matches the `Option`s of `indexOf` and `parse` on both paths (design 3.6),
    /// then makes, reads, changes, copies, passes and iterates collections of each kind, with `for var` loops,
    /// a live loop, a loan and the store of a pinned list, and compares and prints them (milestone 5 design
    /// 8.7); paths 2 to 5 end with the traps of host functions (path 2 in a function holding counted locals and
    /// a protection), from the warm-up's shapes and from the new ones. Path 6 calls the declared class
    /// [ProbeGadget] (construction, methods, fields, conversion forms, a `ReferenceCell` variable, the `Ok` and
    /// the `Err` of mapped calls with a `string` error and an error of a declared class, and matches of its
    /// nested types by type and by enum constant, design 7.7, records it returns, a nullable one as an `Option`
    /// on both paths, and records passed to it and to and from an engine's host functions, design 8.2); paths 7
    /// to 10 end with its traps: an exception no mapping covers, a `null` result, a conversion out of range,
    /// and an exception a mapped call does not match. Path 11 traps inside a `for var` loop, whose cleanup
    /// handler and host entry unwind its pin, path 12 inside a lambda capturing a list, and path 13 inside a
    /// scoped lambda, whose arena entry the unwind pops. Path 15 passes lambdas to Java as host functional
    /// interfaces, which converts them and calls their proxies, records crossing both ways, path 16 has Java
    /// call the function of a failed installation, which traps (milestone 6 design 2.5, 5), and path 17 calls
    /// the functions of the module [#LIBRARY_MODULE], takes one as a value, and reads its variables and its
    /// constant holding a function (milestone 6 design 6.6), calls the function it publishes through its path
    /// and the path's value, and the host function it replaced (design 7.2, 7.3). Path 18 raises an event of an
    /// `i32` and one of a struct to the module's declared handlers, then has the host raise them, through an
    /// interface and boxed (design 9.4); path 19 raises the first so that two of its handlers trap, the second
    /// trap suppressed by the first, and path 20 raises it under a listener that returns, then under one that
    /// throws, which leaves the raise as a `java exception` trap (design 9.5).
    private static final String MODULE = """
            import library;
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
            var sample = Sample { count: 0, ratio: 0.5, name: "s", ready: false };
            var total = 0;
            var ratio = 0.5;
            var ready = false;
            var label = "x";
            var maybe: string? = null;
            var held: ProbeGadget? = null;
            var probeVictim: Option<Subscription> = None;
            // warm-up: collection-module-variable
            var cells = [1, 2, 3];
            var words = ["probe", "x"];
            var samples = [sample];
            var shapes = [Shape.Point, Shape.Circle(1.0)];
            var grid = [[1], [2, 3]];
            var fixed: Array<i32> = [4, 5];
            fn grown() -> i32 {
                cells.add(4);
                return 0;
            }
            fn counted(values: List<i32>, n: i32) -> i32 { return values.length + n; }
            fn nested() -> List<List<i32>> { return [[1], [2]]; }
            struct Bag { items: List<i32>, n: i32 }
            var bags = [Bag { items: cells, n: 1 }];
            struct Key { x: i32, name: string }
            var counts = [1: 10, 2: 20];
            var names = ["a": [1], "b": []];
            var keyed = [Key { x: 1, name: "k" }: 0.5];
            var weights: Map<f32, string?> = [0.5: null];
            var nestedMaps = [["x": [1]], [:]];
            // warm-up: map-iteration
            fn mapped() -> i32 {
                var sum = 0;
                for key, value in counts { sum += key + value; }
                for name, var list in names { list.add(name.length); sum += list.length; }
                for key, var value in keyed { value += f32(key.x); }
                return sum;
            }
            // warm-up: host-array
            fn hostArrayPaths() -> i32 {
                var sum = 0;
                for var spot in probe.spots { spot.x += spot.y; sum += i32(spot.x); host.respot(); }
                for spot in probe.spots { sum += i32(spot.y) + i32(shared.spotSum(spot)); }
                probe.spots[0].y = 1.0;
                let kept = probe.spots;
                sum += kept.length;
                host.respot();
                return sum;
            }
            fn mapPaths() -> i32 {
                // warm-up: map-lookup
                // warm-up: map-insertion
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
                print(mapped());
                // warm-up: map-nesting
                var copiedMaps = nestedMaps;
                copiedMaps[0]["x"].add(2);
                copiedMaps[1]["y"] = [];
                print(copiedMaps[0]["x"].length + nestedMaps[0]["x"].length);
                return copiedMaps.length;
            }
            struct Shelf { bags: List<Bag>, label: string }
            enum Held { Ints(List<i32>), Words(List<string?>), Empty }
            struct Shown {
                n: i32,
                fn toString(self) -> string { return "#${self.n}"; }
            }
            fn collectionForms() -> i32 {
                // warm-up: collection-equality
                print(counts == [1: 11, 3: 21] && [[0.5], []] != [[f32.nan]] && names != [:] && grid == [[1], [2, 3]]);
                let shelf = Shelf { bags: bags, label: "s" };
                print(shelf == Shelf { bags: [], label: "s" } || [Key { x: 1, name: "k" }] == []);
                print(Held.Words(["a", null]) == Held.Words(["a", null]) || Held.Ints([1]) != Held.Empty);
                // warm-up: collection-text
                let texts: List<string?> = ["a\\\"\\n", null, "\\u{1}"];
                print(texts);
                print("${[Shown { n: 1 }]} ${counts} ${[1: [true]]} ${string([vec2(1.0, 2.0)])} ${fixed} ${words}");
                return texts.length;
            }
            fn failed() -> i32 {
                host.fail();
                return 0;
            }
            // warm-up: trap-with-counted-locals
            fn holding(rows: List<List<i32>>) -> i32 {
                var local = rows;
                local[0].add(1);
                return counted(cells, failed());
            }
            fn twice(n: i32) -> i32 { return n * 2; }
            // warm-up: struct-return
            fn sampled(n: i32) -> Sample { return Sample { count: n, ratio: 0.25, name: "n", ready: true }; }
            fn forever(n: i32) -> i32 { return forever(n + 1) + 1; }
            // warm-up: match-java-type
            fn sides(figure: Figure) -> i32 { return match figure { Round round => 1, Flat flat => 2 }; }
            // warm-up: match-java-enum
            fn power(mode: Mode) -> i32 { return match mode { Mode.ON => 1, Mode.OFF => 0 }; }
            // warm-up: record-from-java
            fn spots(gadget: ProbeGadget) -> string {
                let spot = gadget.spot();
                // warm-up: nullable-record
                let some = match gadget.maybeSpot(true) { Some(s) => s.y, None => 0.0 };
                let none = match gadget.maybeSpot(false) { Some(s) => s.y, None => -1.0 };
                return "${spot.x} ${spot.y} ${some} ${none}";
            }
            // warm-up: record-to-java
            fn passedSpots(gadget: ProbeGadget) -> f32 {
                let spot = gadget.spot();
                let aimed = gadget.aim(None) + gadget.aim(Some(spot)) + gadget.aim(gadget.maybeSpot(true));
                return gadget.move(spot) + aimed;
            }
            // warm-up: record-host-function
            fn sharedSpots() -> f32 {
                return shared.spotSum(shared.spot());
            }
            enum Shape { Circle(f32), Square(i32), Point }
            // warm-up: match-tag
            fn area(shape: Shape) -> f32 {
                return match shape { Shape.Circle(r) => r * 2.0, Shape.Square(s) => f32(s * s), Shape.Point => 0.0 };
            }
            // warm-up: match-int
            fn bucket(n: i32) -> i32 {
                return match n {
                    0 | 1000 | 100000 => 0,
                    2..=9 | 20..=99 if n > total => 1,
                    i32.min..=-1 => 2,
                    _ => 3,
                };
            }
            // warm-up: match-float
            fn sign(x: f32) -> i32 {
                return match x { 0.0 => 0, -0.0 => 1, f32.nan => 2, 0.5..=1.0 => 3, 2.5 => 4, 3.0..4.0 => 5, _ => 6 };
            }
            // warm-up: match-string
            fn word(s: string) -> i32 {
                return match s { "north" => 0, "south" => 1, "Aa" | "BB" => 2, "a".."n" => 3, _ => 4 };
            }
            export fn run(mode: i32) -> i32 {
                if mode == 0 { return 0; }
                print(twice(mode));
                total += mode;
                ratio *= 2.0;
                ready = !ready;
                label += "y";
                print(maybe == null || maybe != label);
                maybe = label;
                print("${total} ${ratio} ${ready} ${label}");
                print(0.5 * f32(mode));
                print(mode > 1);
                print("a${mode}b${0.25}c");
                print("abc".substring(1, 2));
                print(random.nextI32(mode) + random.range(-mode, mode) + random.range(i32.min, i32.max));
                print(random.nextF32() + random.range(-1.0, f32(mode)));
                print("${random.nextI64(i64(mode))} ${random.range(-i64(mode), i64(mode))}");
                print(random.range(i64.min, i64.max));
                if mode == 2 { return 1 / (mode - 2); }
                if mode == 3 { print("abc".substring(mode, 1)); }
                if mode == 4 { return forever(mode); }
                if mode == 5 { return random.nextI32(mode - 5); }
                return mode;
            }
            export fn identity(n: i32) -> i32 { return n; }
            export fn flipped(spot: ProbeSpot) -> ProbeSpot { return ProbeSpot { x: spot.y, y: spot.x }; }
            // warm-up: list-removal
            fn removals() -> i32 {
                cells.insert(0, 7);
                cells.insert(cells.length, 8);
                let removed = cells.removeAt(0) + cells.swapRemove(cells.length - 1);
                var refilled = List.filled(2, [removed]);
                let moved = refilled.removeAt(1);
                refilled.insert(0, moved);
                let refilledLength = refilled.toArray().length;
                print(refilled.swapRemove(0).length + Array.filled(1, 0.5).toList().length + refilledLength);
                refilled.clear();
                return refilled.length;
            }
            // warm-up: function-constant
            // warm-up: function-value-call
            // warm-up: function-value-store
            fn probeScale(x: f32, label: string, n: i32) -> vec2 { return vec2(x * f32(n), f32(label.length)); }
            fn probeCount(n: i32) -> i32 { return n + 1; }
            const probeScaler: fn(f32, string, i32) -> vec2 = probeScale;
            var probeCounters: List<fn(i32) -> i32> = [probeCount];
            var probeCurrent: fn(i32) -> i32 = probeCount;
            var probeKept: fn(i32) -> f32 = fn(n) => f32(n);
            fn probeApply(f: fn(i32) -> f32, n: i32) -> f32 { return f(n); }
            fn probeKeep(f: fn(i32) -> f32) -> f32 {
                probeKept = f;
                return f(1);
            }
            fn functionPaths() -> f32 {
                probeCounters.add(probeCurrent);
                probeCurrent = probeCounters[0];
                let scaled = probeScaler(0.5, "ab", probeCurrent(1));
                // warm-up: lambda-create
                // warm-up: capture-read
                // warm-up: lambda-release
                let held = [3, 4, 5];
                let factor = 1.5;
                var shown: fn(i32) -> f32 = fn(n) => f32(n + held.length) * factor;
                let doubled = fn(n: i32) => f32(n) * 2.0;
                let first = shown(1);
                shown = doubled;
                // warm-up: direct-lambda
                // warm-up: scoped-call
                // warm-up: scoped-copy
                let direct = fn(n: i32) => f32(n + held.length) + factor;
                let applied = probeApply(fn(n) => f32(n + held.length) * factor, 2);
                let kept = probeKeep(fn(n) => f32(n) + factor);
                let others = direct(1) + applied + kept + probeKept(2);
                return scaled.x + scaled.y + f32(probeCounters[1](2)) + first + shown(1) + others + memberPaths();
            }
            fn probeOdd(n: i32) -> bool { return n % 2 == 1; }
            fn memberPaths() -> f32 {
                // warm-up: search-called
                // warm-up: remove-where
                // warm-up: sort-elements
                // warm-up: sort-by
                var pool = [5, 2, 7, 4];
                var labels = ["b", "c", "a"];
                var weights = [0.5, -1.0];
                let firstOdd = match pool.find(probeOdd) { Some(n) => n, None => 0 };
                let at = match pool.indexWhere(fn(n) => n > firstOdd) { Some(i) => i, None => 0 };
                let some = pool.any(probeOdd) && labels.any(fn(s) => s == "a");
                pool.removeWhere(probeOdd);
                labels.removeWhere(fn(s) => s == "c");
                pool.sort();
                labels.sortDescending();
                weights.sort();
                pool.sortBy(fn(n) => 0 - n);
                labels.sortByDescending(fn(s) => s);
                weights.sortBy(fn(w) => w);
                return f32(at + pool[0] + labels.length) + weights[0] + (if some { 1.0 } else { 0.0 });
            }
            // warm-up: event-handler
            on probe.hit(n) { print(n); }
            on probe.hit(n) { print(10 / (n - 1)); }
            on probe.hit(n) { print(n / (n - 1)); }
            on probe.spotted(spot) { print(spot.x + spot.y); }
            export fn deep(depth: i32, path: i32) -> i32 {
                if depth > 0 { return deep(depth - 1, path) + 1; }
                if path == 1 {
                    game.level += 1;
                    print(game.level);
                    print(host.twice(3));
                    host.retarget();
                    print(host.twice(3));
                    print(host.describe(0.5, 2.0, " m", true));
                    print(shared.scale("ab", 2.0, 0.5, true));
                    print(host.reenter(5));
                    print(host.same(host.token) == host.token);
                    // warm-up: struct-global
                    probe.spot.x += 1.0;
                    probe.spot = ProbeSpot { x: probe.spot.y, y: probe.spot.x };
                    print(probe.spot.x + probe.spot.y);
                    host.snippets();
                    let made = sampled(3);
                    print("${made.count} ${made.ratio} ${made.name} ${made.ready}");
                    // warm-up: struct-module-variable
                    sample.count += made.count;
                    sample.name = made.name;
                    print("${sample.count} ${sample.name}");
                    let doubled = made.doubled();
                    print("${doubled.count} ${doubled.ready}");
                    print((made + doubled).count);
                    print("${area(Shape.Circle(1.5))} ${area(Shape.Square(2))} ${bucket(1000)} ${bucket(-4)}");
                    let picked = match bucket(100000) { 0 => made, _ => doubled };
                    if let Sample { count: 3, name, .. } = picked {
                        print(name);
                    }
                    let zeros = "${sign(0.0)} ${sign(-0.0)} ${sign(f32.nan)}";
                    print("${zeros} ${sign(0.75)} ${sign(2.5)} ${sign(3.5)} ${sign(9.0)}");
                    let early = word("south") + word("BB") * 10 + word("cat") * 100;
                    print(early + word("zebra") * 1000 + word("Ab") * 10000);
                    // warm-up: vector-math
                    let product = vec3(1.0, 2.0, 3.0) * vec3(2.0, 2.0, 2.0) / vec3(1.0, 1.0, 4.0);
                    let scaled = 0.5 * (product - vec3(1.0, 1.0, 1.0));
                    print("${scaled / 0.5} ${-quat(0.0, 0.0, 0.0, 1.0)}");
                    let turn = quat.fromAxisAngle(vec3(0.0, 0.0, 1.0), 1.0);
                    let near = quat(0.0, 0.0, 0.01, 0.99995);
                    let still = quat(0.0, 0.0, 0.0, 1.0);
                    print("${still.slerp(turn, 0.5)} ${still.slerp(-turn, 0.5)}");
                    print("${still.slerp(near, 0.5)} ${still.slerp(-near, 0.5)}");
                    let unit = vec4(1.0, 2.0, 2.0, 4.0).normalized();
                    print("${product.normalized()} ${vec2(0.0, 0.0).normalized()} ${unit}");
                    let turned = (turn * near).conjugate().rotate(product);
                    print("${product.dot(product)} ${product.cross(vec3(0.0, 0.0, 1.0))} ${turned}");
                    // warm-up: index-of
                    let at = match "probe".indexOf("ob") { Some(i) => i, None => -1 };
                    let missing = match "probe".indexOf("x") { Some(i) => i, None => -1 };
                    // warm-up: parse
                    let number = match i32.parse("-34") { Some(n) => n, None => 0 };
                    let notNumber = match i32.parse("3x") { Some(n) => n, None => 0 };
                    let real = match f32.parse("1.5e1") { Some(x) => x, None => 0.0 };
                    let notReal = match f32.parse("1.") { Some(x) => x, None => -1.0 };
                    print("${at} ${missing} ${number} ${notNumber} ${real} ${notReal}");
                    // warm-up: collection-literal
                    var none: List<i32> = [];
                    let listed = [made.count, 2];
                    // warm-up: element-access
                    cells[0] += fixed[1];
                    words[1] = words[0];
                    samples[0].ready = !samples[0].ready;
                    shapes[0] = Shape.Square(2);
                    print("${cells[0]} ${words[1]} ${samples[0].ready} ${area(shapes[0])} ${grid[1][1]} ${listed[0]}");
                    // warm-up: collection-change
                    words.add("ed");
                    none.add(1);
                    let last = match cells.removeLast() { Some(n) => n, None => 0 };
                    let gotten = match cells.get(9) { Some(n) => n, None => -1 };
                    print(last + gotten + match none.get(0) { Some(n) => n, None => 0 });
                    print(removals());
                    // warm-up: copy-on-write
                    var copied = grid;
                    copied[0].add(4);
                    print(copied[0].length + grid[0].length);
                    // warm-up: protected-argument
                    print(counted(cells, grown()));
                    // warm-up: nested-release
                    print(nested()[1][0] + { let t = nested(); t }[0].length);
                    // warm-up: collection-in-compound
                    print(bags[0].items.length + Bag { items: [1], n: 2 }.items[0]);
                    // warm-up: collection-option
                    print(match grid.get(0) { Some(row) if row.length > 5 => 0, Some(row) => row.length, None => 0 });
                    print(if let Some(bag) = bags.removeLast() { bag.n } else { 0 });
                    // warm-up: snapshot-loop
                    var looped = 0;
                    for i, row in copied { looped += row.length + i; }
                    for cell in cells { looped += cell + grown(); }
                    for value in nested()[1] { looped += value; }
                    print(looped);
                    // warm-up: for-var
                    for var cell in cells { cell += 1; looped += cell; }
                    for i, var bag in bags { bag.n += i; }
                    for var value in grid[1] { value *= 2; }
                    for var word in words { word = "${word}!"; }
                    // warm-up: live-loop
                    for var row in grid { for other in grid { row.add(other.length); looped += other.length; } }
                    // warm-up: loan
                    // warm-up: pinned-store-copy
                    for var cell in cells { looped += counted(cells, cell); let kept = cells; looped += kept.length; }
                    looped += hostArrayPaths();
                    print(looped > 0);
                    print(mapPaths());
                    print(collectionForms());
                    print(functionPaths());
                }
                if path == 2 { print(holding(grid)); }
                // warm-up: trap-in-for-var
                if path == 11 { for var cell in cells { cell += 10 / (cell - cell); } }
                // warm-up: trap-in-lambda
                if path == 12 {
                    let zero = cells.length - cells.length;
                    var divide = fn(n: i32) => n / zero + cells.length;
                    print(divide(1));
                }
                // warm-up: trap-in-scoped-lambda
                if path == 13 {
                    let zero = cells.length - cells.length;
                    print(probeApply(fn(n) => f32(n / zero + cells.length), 1));
                }
                // warm-up: trap-in-remove-where
                if path == 14 {
                    var doomed = [1, 0];
                    print(doomed.removeWhere(fn(n) => 10 / n > 1));
                }
                // warm-up: java-conversion
                // warm-up: proxy-call
                // warm-up: timed-callback
                if path == 15 {
                    let tags = [1, 2, 3];
                    let passed = ProbeGadget.test(fn(n) => n > tags.length, 5);
                    let moved = ProbeGadget.shifted(fn(s) => ProbeSpot { x: s.y + f32(tags.length), y: s.x });
                    print("${passed} ${moved.x} ${moved.y}");
                    return 0;
                }
                // warm-up: function-unavailable
                if path == 16 { host.keeper.runAction(); }
                // warm-up: event-raise
                // warm-up: event-record-raise
                // warm-up: host-raise
                // warm-up: timed-entry
                // warm-up: timed-raise
                // warm-up: timed-switch
                if path == 18 {
                    events.probe.hit.raise(2);
                    events.probe.spotted.raise(ProbeSpot { x: 1.0, y: 2.0 });
                    host.raiseEvents();
                    return 0;
                }
                // warm-up: handler-trap
                if path == 19 { events.probe.hit.raise(1); }
                // warm-up: trap-listener
                // warm-up: listener-throw
                if path == 20 {
                    host.listen(false);
                    events.probe.hit.raise(1);
                    host.listen(true);
                    events.probe.hit.raise(1);
                }
                // warm-up: subscribe
                // warm-up: cancel
                // warm-up: dispatch-skips-cancelled
                if path == 21 {
                    let items = [path];
                    let canceller = events.probe.hit.subscribe(fn(n) {
                        if let Some(s) = probeVictim { s.cancel(); }
                    });
                    probeVictim = Some(events.probe.hit.subscribe(fn(n) => print(n + items[0])));
                    events.probe.hit.raise(2);
                    canceller.cancel();
                }
                // warm-up: cross-module-call
                // warm-up: imported-variable
                // warm-up: imported-function-value
                if path == 17 {
                    let taken = library.twice;
                    let moved = library.scaled(library.factor, ProbeSpot { x: 1.0, y: 2.0 });
                    print("${taken(1) + library.picked(2) + library.names.length} ${moved.x} ${moved.y}");
                    // warm-up: path-value-call
                    let spreading = spread;
                    // warm-up: replaced-host-function
                    print(spreading(1) + spread(2) + probeRoll(3));
                    return 0;
                }
                if path == 3 { print(host.nothing()); }
                if path == 4 { print(host.describe(0.5, 2.0, "", false)); }
                if path == 5 { print(shared.scale("", -1.0, 0.0, false)); }
                if path == 6 {
                    let gadget = new ProbeGadget(2);
                    let step = gadget.next();
                    gadget.count += step;
                    ProbeGadget.total += ProbeGadget.twice(gadget.count);
                    gadget.label = "${gadget.label}!";
                    held = gadget;
                    if let kept = held {
                        print("${kept.count} ${ProbeGadget.total} ${kept.label}");
                    }
                    let wrapped = i32.wrap(ProbeGadget.successor(i32.max));
                    print(i32(ProbeGadget.widen(gadget.count)) + wrapped);
                    print(f32.fromDouble(ProbeGadget.halve(3)));
                    let fromShort = i32.fromShort(ProbeGadget.echoShort(i32.toShort(-3)));
                    let fromByte = i32.fromByte(ProbeGadget.echoByte(i32.toByte(4)));
                    print(fromShort + fromByte + i32.fromChar(ProbeGadget.echoChar(i32.toChar(5))));
                    if let Ok(number) = gadget.parse("12") { print(number); }
                    if let Err(message) = gadget.parse("twelve") { print(message); }
                    if let Ok(code) = gadget.refuse(0) { print(code); }
                    if let Err(refusal) = gadget.refuse(7) { print(refusal.code()); }
                    // warm-up: mapped-call-result
                    print(match gadget.parse("13") { Ok(n) => "${n}", Err(e) => e });
                    print(match gadget.parse("thirteen") { Ok(n) => "${n}", Err(e) => e });
                    let figures = sides(ProbeGadget.figure(0)) * 10 + sides(ProbeGadget.figure(1));
                    print("${figures} ${power(ProbeGadget.mode(0))} ${power(ProbeGadget.mode(1))}");
                    print(spots(gadget));
                    print(passedSpots(gadget));
                    print(sharedSpots());
                }
                if path == 7 {
                    let gadget = new ProbeGadget(0);
                    gadget.fail();
                }
                if path == 8 {
                    let gadget = new ProbeGadget(0);
                    print(gadget.nothing());
                }
                if path == 9 { print(i32(ProbeGadget.successor(i32.max))); }
                if path == 10 {
                    let gadget = new ProbeGadget(0);
                    if let Ok(code) = gadget.refuse(-1) { print(code); }
                }
                return 0;
            }
            """;

    /// A module that [#MODULE] imports, whose functions, variables and constant holding a function path 17 uses
    /// (milestone 6 design 6.6), with the function it publishes and the one that replaces `probeRoll` (design
    /// 7.2, 7.3).
    private static final String LIBRARY_MODULE = """
            export var factor = 2;
            export global fn spread(n: i32) -> i32 { return n; }
            export global fn probeRoll(sides: i32) -> i32 { return sides; }
            export var names = ["a", "b"];
            export fn twice(x: i32) -> i32 { return x * 2; }
            export const picked: fn(i32) -> i32 = twice;
            export fn scaled(by: i32, spot: ProbeSpot) -> ProbeSpot {
                return ProbeSpot { x: spot.x * f32(by), y: spot.y };
            }
            """;

    /// A module that gives `host.keeper` a function to keep, then traps.
    /// The module of the metered paths (milestone 8 plan, step 1), the counterpart of the metered warm-up's.
    private static final String METERED_MODULE = """
            var total = 0;
            var held: string? = null;
            struct Person { first: string, last: string }
            var person = Person { first: "c", last: "d" };
            var people = [Person { first: "c", last: "d" }];
            var peopleById: Map<i32, Person> = [2: Person { first: "c", last: "d" }];
            var texts: List<string> = [];
            var labels: Map<string, string> = [:];
            var makers: List<fn() -> string> = [];
            fn grow(k: i32) -> i32 {
                held = "g${k}";
                texts.add("e");
                texts.insert(0, "f");
                texts[0] = "g";
                texts.removeAt(0);
                texts.add("h");
                texts.swapRemove(0);
                texts.removeLast();
                labels["j${k}"] = "w";
                labels.remove("j${k}");
                let tag = "n${k}";
                makers.add(fn() => tag);
                makers.clear();
                texts = List.filled(k, "y");
                // warm-up: metered-whole-store
                person = Person { first: tag, last: "" };
                people[0] = person;
                peopleById[2] = person;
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
                if k > 1 {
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
                let numbers = [k, k + 2];
                for n in numbers {
                    sum += n;
                }
                // warm-up: metered-map-loop
                let named = [3: "c", 4: "d"];
                for key, name in named {
                    sum += key;
                }
                // warm-up: metered-helper-loop
                if numbers == [k, k + 2] && named[4] == "d" {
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

    private static final String FAILING_MODULE = """
            host.keeper.keepAction(fn() => print("never"));
            print(1 / (host.bonus - 1));
            """;

    private static final int LAST_MODE = 5;

    private static final int LAST_PATH = 21;

    /// The refusal of `host.respot` while a `for var` loop iterates `probe.spots`.
    private static final String SPOTS_REFUSAL =
            "host array 'probe.spots' cannot be bound or resized while a script loop iterates it";

    /// How deep `deep` recurses before it runs a path.
    private static final int DEPTH = 256;

    /// The snippets of the handles, one of each result shape, and of the evaluations.
    private static final String I32_SNIPPET = "host.bonus + game.level";

    private static final String F32_SNIPPET = "f32(host.bonus) * 0.5";
    private static final String BOOL_SNIPPET = "host.bonus > 0";
    private static final String STRING_SNIPPET = "\"${host.bonus}\"";
    private static final String VOID_SNIPPET = "game.level += host.bonus;";

    /// A snippet of a struct, which a handle returns as the record [ProbeSpot], and an evaluation too, as its
    /// primary record (milestone 4 design 8.3).
    private static final String SPOT_SNIPPET = "ProbeSpot { x: f32(host.bonus), y: 0.5 }";

    private static final List<String> SNIPPETS =
            List.of(I32_SNIPPET, F32_SNIPPET, BOOL_SNIPPET, STRING_SNIPPET, VOID_SNIPPET, SPOT_SNIPPET);

    /// What the handles return at each round of calls: one result per handle, but none from the `void` one.
    private static final int HANDLE_RESULTS = 5;

    /// What the snippets return, from the handles and from the evaluations, before and after the invalidation.
    private static final int SNIPPET_RESULTS = HANDLE_RESULTS + HANDLE_RESULTS + SNIPPETS.size();

    /// What path 1 prints, in order, before the snippets run: the global variable (defined as 1, which the first
    /// evaluation of the `void` snippet and path 1 each increment), `host.twice` before and after its redefinition,
    /// the two new shapes, the calls back into the module, the host function of a declared class, and the sum of
    /// the coordinates of the struct global `probe.spot` after the module wrote it (1 + 2, plus the 1 it adds; the
    /// host only swaps them).
    private static final List<String> PATH_1_OUTPUT = List.of("3", "6", "-3", "1.0 m", "9.0", "10", "true", "4.0");

    /// What path 1 prints last, in order: the struct a function returns, the struct module variable it updates,
    /// the struct a method returns, the count of the struct an operator definition returns, then the results of the
    /// matches and the binding of the `if let`, then those of the `f32` and `string` matches, then the text
    /// forms of the results of vector operations: component-wise ones, `slerp` on its four paths, `normalized` of
    /// each size, a zero vector's included, and the other methods; then the `Option`s of `indexOf`, `i32.parse` and
    /// `f32.parse`, read by `match`es.
    private static final List<String> PATH_1_STRUCT_OUTPUT = List.of(
            "3 0.25 n true",
            "3 n",
            "6 false",
            "9",
            "3.0 4.0 0 2",
            "n",
            "0 1 2 3 4 5 6",
            "44321",
            "vec3(1.0, 3.0, 0.5) quat(-0.0, -0.0, -0.0, -1.0)",
            "quat(0.0, 0.0, 0.24740398, 0.9689125) quat(0.0, 0.0, 0.24740398, 0.9689125)",
            "quat(0.0, 0.0, 0.0050000628, 0.99998754) quat(0.0, 0.0, 0.0050000628, 0.99998754)",
            "vec3(0.42399916, 0.8479983, 0.31799936) vec2(0.0, 0.0) vec4(0.2, 0.4, 0.4, 0.8)",
            "22.25 vec3(4.0, -2.0, 0.0) vec3(4.455164, 0.389246, 1.5)",
            "2 -1 -34 0 15.0 -1.0");

    /// The trap of each of the paths 2 to 5.
    private static final List<TrapKind> PATH_TRAPS = List.of(
            TrapKind.JAVA_EXCEPTION, TrapKind.JAVA_RETURNED_NULL, TrapKind.JAVA_RETURNED_NULL, TrapKind.JAVA_EXCEPTION);

    /// What path 6 prints, in order: the fields after their writes, the conversions, the `Ok` and the `Err` of
    /// the mapped calls, the `string` error first, the arms of a `match` over a mapped call, the results of the
    /// type and enum matches, then the records read from Java: a result and both outcomes of a nullable one; then
    /// the sum of what the methods taking records return, and what the engine's host functions taking and
    /// returning a record give.
    private static final List<String> PATH_6_OUTPUT = List.of(
            "6 12 gadget!",
            "-2147483642",
            "1.5",
            "6",
            "12",
            "For input string: \"twelve\"",
            "0",
            "7",
            "13",
            "For input string: \"thirteen\"",
            "12 1 0",
            "1.0 2.0 4.0 -1.0",
            "6.0",
            "7.0");

    /// What path 15 prints: what the function passed as a `Check` said, and the record the `Shift` gave.
    private static final String PATH_15_OUTPUT = "true 5.0 1.0";

    /// The trap of each of the paths 7 to 10: an exception no mapping covers, a `null` result under a non-null
    /// type, a conversion out of range, and an exception that the call's mapping does not match.
    private static final List<TrapKind> JAVA_PATH_TRAPS = List.of(
            TrapKind.JAVA_EXCEPTION,
            TrapKind.JAVA_RETURNED_NULL,
            TrapKind.CONVERSION_OUT_OF_RANGE,
            TrapKind.JAVA_EXCEPTION);

    private static final float[] FLOATS = {
        Float.NaN,
        Float.POSITIVE_INFINITY,
        Float.NEGATIVE_INFINITY,
        0f,
        -0f,
        Float.MIN_VALUE,
        Float.MIN_NORMAL,
        -Float.MIN_VALUE,
        0.5f,
        -1.5f,
        3f,
        1e8f,
        -1e8f,
        0x1p30f,
        Float.MAX_VALUE,
        -Float.MAX_VALUE
    };

    /// More scoped values than the arena holds at first, so that it grows.
    private static final int ARENA_PUSHES = 17;

    private static final int[] INTEGERS = {Integer.MIN_VALUE, -7, -1, 0, 1, 7, Integer.MAX_VALUE};

    private static final List<String> STRINGS = List.of("", " ", "a", " ab ", " éā ", "😀", "\u0000");

    private ClassInitialisationProbe() {}

    public static void main(String[] arguments) {
        var metered = isMetered(arguments);
        var timed = isTimed(arguments);
        var printed = new ArrayList<String>();
        // A metered engine counts no call depth here: `deep` runs every path 256 frames deep, more units than the
        // default allows; the metered paths set their own limits, and trap on the call depth there.
        var engine = Engine.builder()
                .metering(metered)
                .timing(timed)
                .limits(metered ? ResourceLimits.DEFAULT.withCallDepth(Integer.MAX_VALUE) : ResourceLimits.NONE)
                .defineFunction("shared.scale", Scale.class, ClassInitialisationProbe::scale)
                .declareClass(Token.class)
                .declareClass(ProbeGadget.Refusal.class)
                .declareClass(ProbeGadget.Figure.class)
                .declareClass(ProbeGadget.Round.class)
                .declareClass(ProbeGadget.Flat.class)
                .declareClass(ProbeGadget.Mode.class)
                .declareClass(ProbeGadget.Check.class)
                .declareClass(ProbeGadget.Shift.class)
                .declareClass(Runnable.class)
                .declareStruct(ProbeSpot.class)
                .declareHostArray("probe.spots", ScriptType.of(ProbeSpot.class))
                .declareEvent("probe.hit", ScriptType.I32)
                .declareEvent("probe.spotted", ScriptType.of(ProbeSpot.class))
                .defineFunction("shared.spot", SpotSource.class, ClassInitialisationProbe::spot)
                .defineFunction("shared.spotSum", SpotSum.class, ClassInitialisationProbe::spotSum)
                .declareClass(
                        ProbeGadget.class,
                        gadget -> gadget.nullMarked()
                                .nonNull("nothing")
                                .mapException("parse", NumberFormatException.class)
                                .mapException("refuse", ProbeGadget.Refusal.class))
                .build();
        var vm = engine.newVm(printed::add);
        var callbacks = new Callbacks(vm);
        defineGlobals(vm, callbacks);
        // A host function the library replaces (milestone 6 design 7.3), which path 17 calls.
        vm.defineFunction("probeRoll", IntUnaryOperator.class, ClassInitialisationProbe::twice);
        vm.permitReplacement("probeRoll", "library");
        vm.load(Source.of("library.script", LIBRARY_MODULE));
        vm.load(Source.of("probe.script", MODULE));
        failToInstall(vm);
        callbacks.identity = vm.function("probe", "identity", IntUnaryOperator.class);
        callbacks.flipped = vm.function("probe", "flipped", SpotFlip.class);
        callbacks.handles = new SnippetHandles(
                vm.snippet(I32_SNIPPET, IntSupplier.class),
                vm.snippet(F32_SNIPPET, FloatSnippet.class),
                vm.snippet(BOOL_SNIPPET, BooleanSupplier.class),
                vm.snippet(STRING_SNIPPET, StringSnippet.class),
                vm.snippet(VOID_SNIPPET, Runnable.class),
                // warm-up: record-snippet
                vm.snippet(SPOT_SNIPPET, SpotSnippet.class));
        // Evaluating a text for the first time compiles it; the evaluations deep in the recursion find it cached.
        for (var text : SNIPPETS) {
            var _ = vm.evaluate(text);
        }
        var module = vm.function("probe", "run", IntUnaryOperator.class);
        var deep = vm.function("probe", "deep", IntBinaryOperator.class);
        var results = new ArrayList<Object>();
        results.add(module.applyAsInt(0));
        results.add(deep.applyAsInt(0, 0));
        var meteredPaths = loadMetered(vm, metered);
        // Scripts cannot create a generator; they use the VM's, created with the VM.
        var random = new DeterministicRandom(0);
        var registers = new ReturnRegisters();
        var _ = Start.mark();
        // Mode 4 overflows the stack, whose `call depth exceeded` trap marks the counts dirty: the next call
        // recounts them first.
        // warm-up: recount
        // warm-up: timed-trap
        for (var mode = 1; mode <= LAST_MODE; mode++) {
            generatedCode(results, module, mode);
        }
        var outcomes = new ArrayList<Object>();
        for (var path = 1; path <= LAST_PATH; path++) {
            deepPath(results, outcomes, deep, path);
        }
        for (var x : FLOATS) {
            unaryFloats(results, x);
            for (var y : FLOATS) {
                binaryFloats(results, registers, x, y);
                randomFloats(results, random, x, y);
            }
        }
        for (var i : INTEGERS) {
            for (var j : INTEGERS) {
                integers(results, i, j);
                randomIntegers(results, random, i, j);
            }
        }
        numbers(results, registers);
        storages(results);
        functionValues(results);
        for (var s : STRINGS) {
            for (var t : STRINGS) {
                strings(results, s, t);
            }
        }
        meteredPaths.run(vm, results);
        var _ = End.mark(results.size() + printed.size());
        checkPaths(printed, outcomes, callbacks.snippetResults, callbacks.refusals);
    }

    /// Returns whether the probe runs a metered engine: its argument is `metered`.
    private static boolean isMetered(String[] arguments) {
        return arguments.length > 0 && arguments[0].equals("metered");
    }

    /// Returns whether the probe runs a timed engine (milestone 9 design 4.3), whose every path runs through the
    /// timing layer of its host entries and the timer's switch of its dispatches: its argument is `timed`.
    private static boolean isTimed(String[] arguments) {
        return arguments.length > 0 && arguments[0].equals("timed");
    }

    /// Loads the module of the metered paths into `vm` if `metered`, and returns its functions, none if not.
    private static MeteredPaths loadMetered(Vm vm, boolean metered) {
        if (!metered) {
            return new MeteredPaths(null, null, null);
        }
        vm.load(Source.of("metered.script", METERED_MODULE));
        return new MeteredPaths(
                vm.function("metered", "loops", IntUnaryOperator.class),
                vm.function("metered", "down", IntUnaryOperator.class),
                vm.function("metered", "spin", IntUnaryOperator.class));
    }

    private static void defineGlobals(Vm vm, Callbacks callbacks) {
        vm.defineVariable("game.level", ScriptType.I32, 1);
        vm.defineConstant("host.bonus", ScriptType.I32, 1);
        vm.defineConstant("host.unused", ScriptType.I32, 1);
        vm.defineFunction("host.twice", IntUnaryOperator.class, ClassInitialisationProbe::twice);
        vm.defineFunction("host.retarget", Runnable.class, callbacks::retarget);
        vm.defineFunction("host.describe", Describe.class, ClassInitialisationProbe::describe);
        vm.defineFunction("host.reenter", IntUnaryOperator.class, callbacks::reenter);
        vm.defineFunction("host.snippets", Runnable.class, callbacks::snippets);
        vm.defineFunction("host.fail", Runnable.class, ClassInitialisationProbe::fail);
        vm.defineFunction("host.nothing", MethodHandles.empty(MethodType.methodType(String.class)));
        // A function of a declared class's type, whose erased shape another function has linked already: so its
        // definition links nothing, and its first call at the bottom of the recursion must initialise nothing either
        // (milestone 3 plan, amendment 22).
        vm.defineFunction("host.echo", Echo.class, ClassInitialisationProbe::echo);
        vm.defineFunction("host.same", Same.class, ClassInitialisationProbe::same);
        vm.defineReadOnlyVariable("host.token", ScriptType.of(Token.class), new Token());
        callbacks.spotGlobal = vm.defineVariable("probe.spot", ScriptType.of(ProbeSpot.class), new ProbeSpot(1, 2));
        // warm-up: host-array
        callbacks.spots = vm.hostArray("probe.spots");
        callbacks.spots.bind(2, callbacks.spotXs, callbacks.spotYs);
        vm.defineFunction("host.respot", Runnable.class, callbacks::respot);
        vm.defineReadOnlyVariable("host.keeper", ScriptType.of(ProbeGadget.class), new ProbeGadget(0));
        vm.defineFunction("host.raiseEvents", Runnable.class, callbacks::raiseEvents);
        vm.defineFunction("host.listen", Listen.class, callbacks::listen);
        callbacks.hit = vm.event("probe.hit", IntConsumer.class);
    }

    /// Loads [#FAILING_MODULE], whose installation fails after it gave `host.keeper` a function to keep: the slot
    /// of that function is retired, so that path 16 traps with `function unavailable` (milestone 6 design 2.5).
    private static void failToInstall(Vm vm) {
        try {
            vm.load(Source.of("failing.script", FAILING_MODULE));
        } catch (ScriptTrap _) {
            return;
        }
        throw new IllegalStateException("the failing module installed");
    }

    /// Runs the path `path` of `deep` at the bottom of the recursion; adds its result or its trap's kind to
    /// `outcomes`.
    private static void deepPath(List<Object> results, List<Object> outcomes, IntBinaryOperator deep, int path) {
        try {
            outcomes.add(deep.applyAsInt(DEPTH, path));
        } catch (ScriptTrap trap) {
            outcomes.add(trap.kind());
            results.add(trap.moduleName());
            results.add(trap.scriptStackTrace());
        }
    }

    /// Checks, once [End] is initialised, that each path of `deep` ended as it should.
    private static void checkPaths(
            List<String> printed, List<Object> outcomes, List<Object> snippetResults, List<String> refusals) {
        var expectedOutcomes = new ArrayList<Object>();
        // Path 1 returns, and each level of the recursion adds one.
        expectedOutcomes.add(DEPTH);
        expectedOutcomes.addAll(PATH_TRAPS);
        // So does path 6.
        expectedOutcomes.add(DEPTH);
        expectedOutcomes.addAll(JAVA_PATH_TRAPS);
        // Path 11 traps inside a `for var` loop, path 12 inside a lambda, path 13 inside a scoped one, and path 14
        // inside the predicate of a `removeWhere`.
        expectedOutcomes.add(TrapKind.INTEGER_DIVISION_BY_ZERO);
        expectedOutcomes.add(TrapKind.INTEGER_DIVISION_BY_ZERO);
        expectedOutcomes.add(TrapKind.INTEGER_DIVISION_BY_ZERO);
        expectedOutcomes.add(TrapKind.INTEGER_DIVISION_BY_ZERO);
        // Path 15 returns, and path 16 calls the function of a failed installation.
        expectedOutcomes.add(DEPTH);
        expectedOutcomes.add(TrapKind.FUNCTION_UNAVAILABLE);
        // Path 17 calls into another module and returns.
        expectedOutcomes.add(DEPTH);
        // Path 18 raises events and returns, path 19 raises one whose handlers trap, and path 20 raises it under
        // a listener that returns, then under one that throws.
        expectedOutcomes.add(DEPTH);
        expectedOutcomes.add(TrapKind.INTEGER_DIVISION_BY_ZERO);
        expectedOutcomes.add(TrapKind.JAVA_EXCEPTION);
        // Path 21 subscribes, raises an event whose dispatch cancels a later subscription, and returns.
        expectedOutcomes.add(DEPTH);
        if (!outcomes.equals(expectedOutcomes)) {
            throw new IllegalStateException("the paths ended with " + outcomes + ", not " + expectedOutcomes);
        }
        if (Collections.indexOfSubList(printed, PATH_1_OUTPUT) < 0) {
            throw new IllegalStateException("path 1 printed " + printed + ", without " + PATH_1_OUTPUT);
        }
        if (Collections.indexOfSubList(printed, PATH_1_STRUCT_OUTPUT) < 0) {
            throw new IllegalStateException("path 1 printed " + printed + ", without " + PATH_1_STRUCT_OUTPUT);
        }
        if (!printed.contains(PATH_15_OUTPUT)) {
            throw new IllegalStateException("path 15 printed " + printed + ", without " + PATH_15_OUTPUT);
        }
        if (Collections.indexOfSubList(printed, PATH_6_OUTPUT) < 0) {
            throw new IllegalStateException("path 6 printed " + printed + ", without " + PATH_6_OUTPUT);
        }
        if (snippetResults.size() != SNIPPET_RESULTS) {
            throw new IllegalStateException("the snippets returned " + snippetResults);
        }
        // `host.respot` is refused in the `for var` loop over `probe.spots`, and only there.
        if (refusals.isEmpty() || !refusals.stream().allMatch(SPOTS_REFUSAL::equals)) {
            throw new IllegalStateException("the host array refused " + refusals);
        }
    }

    // The host functions below are package-private, not private, because only their method references use them.

    /// The host function `host.twice`, until `host.retarget` redefines it as [#negated(int)].
    static int twice(int value) {
        return value * 2;
    }

    static int negated(int value) {
        return -value;
    }

    /// The host function `host.describe`, of a shape the warm-up does not use; returns `null` when `known` is
    /// `false`.
    static @Nullable String describe(float value, float factor, String unit, boolean known) {
        // String.concat, not +: a string concatenation links an invokedynamic at its first run.
        return known ? Float.toString(value * factor).concat(unit) : null;
    }

    /// The engine's host function `shared.scale`, of another such shape; throws for a negative factor.
    static float scale(String text, float factor, float offset, boolean twice) {
        if (factor < 0) {
            throw new IllegalArgumentException("the factor is negative");
        }
        var scaled = text.length() * factor + offset;
        return twice ? scaled * 2 : scaled;
    }

    /// The engine's host function `shared.spot`, which returns a record the engine declares as a struct.
    static ProbeSpot spot() {
        return new ProbeSpot(3, 4);
    }

    /// The engine's host function `shared.spotSum`, which takes a record the engine declares as a struct.
    static float spotSum(ProbeSpot spot) {
        return spot.x() + spot.y();
    }

    /// The host function `host.echo`, of the shape `(Object)Object` once erased, never called.
    static String echo(String text) {
        return text;
    }

    /// The host function `host.same`, of the same erased shape, taking and returning a declared class.
    static Token same(Token token) {
        return token;
    }

    /// The host function `host.fail`.
    static void fail() {
        throw new IllegalStateException("the probe's failing host function");
    }

    private static void generatedCode(List<Object> results, IntUnaryOperator module, int mode) {
        try {
            results.add(module.applyAsInt(mode));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
            results.add(trap.moduleName());
            results.add(trap.scriptStackTrace());
        }
    }

    private static void unaryFloats(List<Object> results, float x) {
        results.add(TextForms.of(x));
        results.add(DeterministicMath.isFinite(x));
        results.add(DeterministicMath.abs(x));
        results.add(DeterministicMath.sign(x));
        results.add(DeterministicMath.floor(x));
        results.add(DeterministicMath.ceil(x));
        results.add(DeterministicMath.trunc(x));
        results.add(DeterministicMath.round(x));
        results.add(DeterministicMath.sqrt(x));
        results.add(DeterministicMath.exp(x));
        results.add(DeterministicMath.log(x));
        results.add(DeterministicMath.sin(x));
        results.add(DeterministicMath.cos(x));
        results.add(DeterministicMath.tan(x));
        results.add(DeterministicMath.asin(x));
        results.add(DeterministicMath.acos(x));
        results.add(DeterministicMath.atan(x));
        results.add((int) x);
        results.add((float) (int) x);
    }

    private static void binaryFloats(List<Object> results, ReturnRegisters registers, float x, float y) {
        results.add(VectorMath.normalized2(registers, x, y));
        results.add(VectorMath.normalized3(registers, x, y, x));
        results.add(VectorMath.normalized4(registers, x, y, x, y));
        results.add(DeterministicMath.min(x, y));
        results.add(DeterministicMath.max(x, y));
        results.add(DeterministicMath.clamp(x, y, y));
        results.add(DeterministicMath.clamp(x, -Math.abs(y), Math.abs(y)));
        results.add(DeterministicMath.pow(x, y));
        results.add(DeterministicMath.atan2(x, y));
        results.add(DeterministicMath.hypot(x, y));
        results.add(DeterministicMath.lerp(x, y, x));
        results.add(DeterministicMath.lerp(x, y, 0.5f));
        results.add(Floats.identical(x, y));
    }

    private static void randomFloats(List<Object> results, DeterministicRandom random, float x, float y) {
        try {
            results.add(random.rangeF32(x, y));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
    }

    private static void randomIntegers(List<Object> results, DeterministicRandom random, int i, int j) {
        results.add(random.nextF32());
        try {
            results.add(random.nextI32(i));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
        try {
            results.add(random.rangeI32(i, j));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
        try {
            results.add(random.nextI64(i));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
        try {
            results.add(random.rangeI64(i, j));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
    }

    private static void integers(List<Object> results, int i, int j) {
        results.add(TextForms.of(i));
        results.add(TextForms.of(i < j));
        results.add(DeterministicMath.sign(i));
        results.add(DeterministicMath.min(i, j));
        results.add(DeterministicMath.max(i, j));
        results.add(DeterministicMath.clamp(i, Math.min(i, j), Math.max(i, j)));
        try {
            results.add(IntegerArithmetic.divide(i, j));
            results.add(IntegerArithmetic.remainder(i, j));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
        try {
            results.add(DeterministicMath.abs(i));
            results.add(IntegerArithmetic.negate(i));
            results.add(IntegerArithmetic.add(i, j));
            results.add(IntegerArithmetic.subtract(i, j));
            results.add(IntegerArithmetic.multiply(i, j));
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
    }

    /// Parses each of the strings as an `i32` and as an `f32`, and the text forms of the extreme `i32` and `f32`
    /// values.
    private static void numbers(List<Object> results, ReturnRegisters registers) {
        for (var s : STRINGS) {
            results.add(Numbers.parseI32(registers, s));
            results.add(Numbers.parseF32(registers, s));
        }
        for (var i : INTEGERS) {
            results.add(Numbers.parseI32(registers, TextForms.of(i)));
        }
        for (var x : FLOATS) {
            results.add(Numbers.parseF32(registers, TextForms.of(x)));
        }
    }

    /// Runs the storages' methods (milestone 5 design 8.7): index checks with the extreme `i32` values, a list of
    /// lists grown, detached, changed by each removal, cleared and released, protections on the pin stack, and the
    /// borrow checker's passing checks.
    private static void storages(List<Object> results) {
        var shape = new ColumnShape("TZIFRC/{}/Probe");
        var elementShape = new ColumnShape("I//i32");
        var storage = ColumnStorage.create(shape, 0);
        for (var i : INTEGERS) {
            try {
                results.add(storage.checkIndex(i) + storage.checkInsertIndex(i));
            } catch (ScriptTrap trap) {
                results.add(trap.kind());
            }
        }
        for (var index = 0; index < INTEGERS.length; index++) {
            storage.reserveSlot();
            storage.referenceColumn(1)[storage.length()] = ColumnStorage.create(elementShape, 1);
            storage.appendSlot();
        }
        ColumnStorage.retain(storage);
        var copy = storage.detach();
        ColumnStorage.release(storage);
        copy.reserveSlot();
        copy.insertSlot(0);
        copy.removeAt(1);
        copy.swapRemove(0);
        copy.removeLast();
        var pinStack = new PinStack();
        var depth = pinStack.depth();
        pinStack.protect(copy);
        var version = BorrowChecks.read(copy);
        BorrowChecks.check(copy, version, 1, 2);
        BorrowChecks.held(copy, 2);
        BorrowChecks.changed(copy);
        pinStack.unwindTo(depth);
        pins(copy, results);
        results.add(copy.tagColumn(0).length + copy.boolColumn(0).length + copy.intColumn(0).length);
        results.add(copy.floatColumn(0).length + copy.length());
        copy.clear();
        ColumnStorage.release(copy);
        ColumnStorage.release(storage);
    }

    /// Runs the function values' methods (milestone 6 design 3, F11): values created with each capture
    /// kind, a retain that saturates and copies, protections, scoped values past the arena's first capacity, a
    /// retain of one, which copies it, an unwinding, the borrow checker's checks of values and captures, and a
    /// popped value of an arena in checking mode, whose uses throw the poison error.
    private static void functionValues(List<Object> results) {
        MethodHandle target;
        try {
            target = MethodHandles.lookup()
                    .findStatic(
                            ClassInitialisationProbe.class,
                            "functionTarget",
                            MethodType.methodType(int.class, FunctionValue.class, int.class));
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
        var layout = new CaptureLayout(List.of("i"), List.of("x"), List.of("list", "inner"), 0, 1);
        var slot = new FunctionSlot(FunctionIdentity.function("probe", "f"), layout, target);
        var value = slot.newValue();
        value.initInt(0, Integer.MIN_VALUE);
        value.initFloat(0, Float.NaN);
        value.initReference(0, ColumnStorage.create(new ColumnShape("I//i32"), 0));
        value.initReference(1, null);
        results.add(value.intCapture(0) + value.floatCapture(0));
        value.resetHolders(Integer.MAX_VALUE - 1);
        var copy = FunctionValue.retain(value);
        value.resetHolders(1);
        var pinStack = new PinStack();
        pinStack.protect(value);
        for (var index = 0; index < ARENA_PUSHES; index++) {
            var scoped = pinStack.pushScoped(slot);
            scoped.initReference(1, value);
        }
        var scopedCopy = FunctionValue.retain(pinStack.pushScoped(slot));
        BorrowChecks.recordCaptures(value);
        BorrowChecks.checkCapture(value, 0, 1);
        BorrowChecks.check(value, BorrowChecks.read(value), 1, 2);
        BorrowChecks.held(value, 2);
        pinStack.unwindTo(0);
        results.add(FunctionValue.release(scopedCopy) == FunctionValue.release(copy));
        var checking = new PinStack(true);
        var popped = checking.pushScoped(slot);
        checking.unwindTo(0);
        try {
            results.add(popped.intCapture(0));
        } catch (AssertionError poisoned) {
            results.add(poisoned.getMessage());
        }
        FunctionValue.release(value);
    }

    /// Pins `storage` and lends it, then runs each check that traps, a retain that copies, and replacement checks.
    private static void pins(ColumnStorage storage, List<Object> results) {
        var pinStack = new PinStack();
        var depth = pinStack.depth();
        ColumnStorage.requireReplaceable(storage);
        pinStack.pin(storage);
        results.add(ColumnStorage.release(ColumnStorage.retain(storage)) == null);
        for (var lent = 0; lent < 2; lent++) {
            try {
                storage.removeLast();
            } catch (ScriptTrap trap) {
                results.add(trap.kind());
            }
            try {
                ColumnStorage.requireReplaceable(storage);
            } catch (ScriptTrap trap) {
                results.add(trap.kind());
            }
            pinStack.protect(storage);
        }
        try {
            pinStack.pin(storage);
        } catch (ScriptTrap trap) {
            results.add(trap.kind());
        }
        BorrowChecks.check(storage, BorrowChecks.LIVE_VERSION, 1, 2);
        pinStack.unwindTo(depth);
    }

    /// The target of [#functionValues(List)]'s slot: the value's `int` capture plus `argument`.
    static int functionTarget(FunctionValue value, int argument) {
        return value.intCapture(0) + argument;
    }

    private static void strings(List<Object> results, String s, String t) {
        results.add(s.length());
        results.add(s.hashCode());
        results.add(s.equals(t));
        results.add(s.compareTo(t));
        results.add(s.startsWith(t));
        results.add(s.endsWith(t));
        results.add(Strings.contains(s, t));
        results.add(s.indexOf(t));
        results.add(Strings.trim(s));
        results.add(Strings.concat(s, t));
        results.add(Strings.equalsNullable(s, t));
        results.add(Strings.equalsNullable(null, t));
        results.add(Strings.equalsNullable(s, null));
        results.add(Strings.interpolate(s, t));
        results.add(Strings.interpolate(s, t, s));
        results.add(Strings.interpolate(s, t, s, t));
        results.add(Strings.interpolate(new String[] {s, t, s, t, s}));
        for (var start = -1; start <= s.length() + 1; start++) {
            try {
                results.add(Strings.substring(s, start, s.length()));
            } catch (ScriptTrap trap) {
                results.add(trap.kind());
            }
        }
    }

    /// A host interface with `f32`, `f32`, `string` and `bool` parameters, and a `string` result.
    public interface Describe {
        @Nullable
        String describe(float value, float factor, String unit, boolean known);
    }

    /// A host interface with `string`, `f32`, `f32` and `bool` parameters, and an `f32` result.
    public interface Scale {
        float scale(String text, float factor, float offset, boolean twice);
    }

    /// A host interface with a result of the record [ProbeSpot], declared as a struct.
    public interface SpotSource {
        ProbeSpot spot();
    }

    /// A host interface with a parameter of the record [ProbeSpot], declared as a struct, and an `f32` result.
    public interface SpotSum {
        float spotSum(ProbeSpot spot);
    }

    /// A host interface with a parameter and a result of the record [ProbeSpot], declared as a struct, exactly as
    /// the host bridge of an exported function taking and returning it.
    public interface SpotFlip {
        ProbeSpot flip(ProbeSpot spot);
    }

    /// A host interface with a `string` parameter and result.
    public interface Echo {
        String echo(String text);
    }

    /// The host interface of `host.listen`, with a `bool` parameter.
    public interface Listen {
        void listen(boolean throwing);
    }

    /// A host interface with a parameter and a result of the declared class [Token].
    public interface Same {
        Token same(Token token);
    }

    /// The class the probe's engine declares.
    public static final class Token {}

    /// A snippet handle's interface with an `f32` result.
    public interface FloatSnippet {
        float get();
    }

    /// A snippet handle's interface with a `string` result.
    public interface StringSnippet {
        String get();
    }

    /// A snippet handle's interface with a result of the record [ProbeSpot], declared as a struct.
    public interface SpotSnippet {
        ProbeSpot get();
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

    /// The host functions that call back into the VM. They use the module's entry point and the snippet handles,
    /// which exist only once the module that calls them is installed. Every object they use is created before
    /// [Start], so that no lambda is linked while they run.
    private static final class Callbacks {

        private final Vm vm;
        private final IntUnaryOperator negated = ClassInitialisationProbe::negated;
        private final List<Object> snippetResults = new ArrayList<>();
        private final List<String> refusals = new ArrayList<>();
        private @Nullable IntUnaryOperator identity;
        private @Nullable SpotFlip flipped;
        private @Nullable GlobalVariable spotGlobal;
        private @Nullable SnippetHandles handles;
        private final float[] spotXs = {1, 2};
        private final float[] spotYs = {3, 4};
        private @Nullable HostArray spots;
        private @Nullable IntConsumer hit;
        private int listened;

        // The listeners are made with the callbacks, so that no lambda is linked deep in the recursion.
        private final EventTrapListener countingListener = (_, _) -> listened++;
        private final EventTrapListener throwingListener = this::throwTrapped;

        Callbacks(Vm vm) {
            this.vm = vm;
        }

        /// Removes the listener of handler traps, then throws: the listener `host.listen(true)` sets.
        private void throwTrapped(String path, ScriptTrap trap) {
            vm.setEventTrapListener(null);
            throw new IllegalStateException(path, trap);
        }

        /// The host function `host.respot`: binds the host array `probe.spots` to its arrays again, and sets its
        /// length, which a loop or a loan over it refuses (milestone 5 design 6.2).
        void respot() {
            var hostArray = requireNonNull(spots);
            try {
                hostArray.bind(2, spotXs, spotYs);
                hostArray.setLength(2);
            } catch (IllegalStateException refused) {
                refusals.add(refused.getMessage());
            }
        }

        /// The host function `host.raiseEvents`: raises `probe.hit` through its interface and `probe.spotted`
        /// boxed, each a nested host entry (milestone 6 design 9.4).
        void raiseEvents() {
            requireNonNull(hit).accept(3);
            vm.raise("probe.spotted", new ProbeSpot(1, 2));
        }

        /// The host function `host.listen`: sets a listener of handler traps that counts them and returns, or,
        /// if `throwing`, one that removes itself and throws, which ends the dispatch (milestone 6 design 9.5).
        void listen(boolean throwing) {
            vm.setEventTrapListener(throwing ? throwingListener : countingListener);
        }

        /// The host function `host.retarget`: redefines `host.twice` with the same signature, which retargets its
        /// call site while the module calls it.
        void retarget() {
            vm.defineFunction("host.twice", IntUnaryOperator.class, negated);
        }

        /// The host function `host.reenter`: calls the module's exported functions `identity` and `flipped`, the
        /// second through its host bridge, each through a typed entry point, then through a boxed call, each a
        /// nested host entry. Then reads and writes the struct global `probe.spot` through its handle, whose
        /// bridge swaps its coordinates (milestone 4 design 8.3).
        ///
        /// @throws IllegalStateException if `flipped` does not swap the coordinates of a spot, or the struct
        ///     global does not keep what was written
        int reenter(int value) {
            var boxed = (Integer) requireNonNull(vm.call("probe", "identity", value));
            var spot = new ProbeSpot(value, -value);
            // warm-up: bridge-function
            var flippedSpot = requireNonNull(flipped).flip(spot);
            // warm-up: bridge-call
            var boxedSpot = vm.call("probe", "flipped", spot);
            var expected = new ProbeSpot(-value, value);
            if (!flippedSpot.equals(expected) || !expected.equals(boxedSpot)) {
                throw new IllegalStateException("flipped " + spot + " into " + flippedSpot + " and " + boxedSpot);
            }
            var global = requireNonNull(spotGlobal);
            var stored = (ProbeSpot) requireNonNull(global.get());
            var swapped = new ProbeSpot(stored.y(), stored.x());
            global.set(swapped);
            if (!swapped.equals(global.get())) {
                throw new IllegalStateException("probe.spot holds " + global.get() + ", not " + swapped);
            }
            return requireNonNull(identity).applyAsInt(value) + boxed;
        }

        /// The host function `host.snippets`: calls a handle of each result shape, invalidates the redefinition
        /// switch point with a redefinition no snippet uses, calls each handle again, which relinks it to the
        /// same snippet, and evaluates each snippet, found in the VM's cache.
        void snippets() {
            var each = requireNonNull(handles);
            each.callEach(snippetResults);
            vm.defineConstant("host.unused", ScriptType.I32, 2);
            each.callEach(snippetResults);
            for (var text : SNIPPETS) {
                snippetResults.add(requireNonNullElse(vm.evaluate(text), "no value"));
            }
        }
    }

    /// Initialised when the calls with extreme arguments start.
    static final class Start {

        private static int marks;

        private Start() {}

        static int mark() {
            return ++marks;
        }
    }

    /// Initialised when they end.
    static final class End {

        private static int results;

        private End() {}

        static int mark(int count) {
            results += count;
            return results;
        }
    }

    /// The functions of the metered paths, `null` when the engine is not metered.
    private record MeteredPaths(
            @Nullable IntUnaryOperator loops,
            @Nullable IntUnaryOperator down,
            @Nullable IntUnaryOperator spin) {

        /// Runs each metered path, if any: the charges, then a trap of each limit the meter counts.
        void run(Vm vm, List<Object> results) {
            if (loops == null || down == null || spin == null) {
                return;
            }
            results.add(loops.applyAsInt(4));
            results.add(down.applyAsInt(4));
            // warm-up: budget-trap
            vm.setLimits(ResourceLimits.DEFAULT.withExecutionBudget(500));
            results.add(trapOf(spin, 1));
            // warm-up: depth-trap
            // Past a host entry's 12 units, so that the trap is raised in script code, at a recursive call.
            vm.setLimits(ResourceLimits.DEFAULT.withCallDepth(40));
            results.add(trapOf(down, 40));
            // warm-up: size-trap
            vm.setLimits(ResourceLimits.DEFAULT.withMaxVmSize(1));
            results.add(trapOf(loops, 3));
        }

        private static Object trapOf(IntUnaryOperator function, int argument) {
            try {
                return function.applyAsInt(argument);
            } catch (ScriptTrap trap) {
                return List.of(trap.getMessage(), trap.limit(), trap.budgetOwner(), trap.scriptStackTrace());
            }
        }
    }
}
