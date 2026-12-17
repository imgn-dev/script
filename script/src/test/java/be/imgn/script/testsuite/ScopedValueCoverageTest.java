package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.CallbackFixtures;
import be.imgn.script.Engine;
import be.imgn.script.ScriptTrap;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.internal.ApiAccess;
import be.imgn.script.internal.runtime.VmInvariants;
import be.imgn.script.testsuite.fixtures.Callbacks;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/// Scoped function values (milestone 6 design F11) with the borrow checker on, whose arena never reuses an
/// object and poisons a popped one, and off, whose arena really reuses its objects, the outputs compared (F11
/// rule 8):
///
/// - table 5 of design 13: a scoped value × every retain site of F11 rule 6 that steps 4 and 5 reach, each checked
///   to keep a heap copy that outlives a reuse of the arena object by a different lambda with more captures of
///   each kind, a conversion to Java among them, whose freezing copies it, and a subscription, whose registry
///   entry holds a copy;
/// - the same table's member-argument row: a scoped predicate and key passed to the members that take a function;
/// - every file of the suite's `functions/scoped/` directory, which [ScriptSuiteTest] runs checked.
///
/// The suite's standard engine declares the fixture classes, so run this test with `FixtureClassesTest`, as the
/// suite.
class ScopedValueCoverageTest {

    /// The program of each row: `@DECLARATIONS@` declares the site's holders, `keep` writes its scoped argument into
    /// the site with `@KEEP@`, then another scoped call, of a lambda with more captures of each kind, reuses the
    /// arena object, then `@SHOW@` calls the kept value.
    private static final String PROGRAM = """
            struct Box { f: fn() -> string }
            enum Holder { One(fn() -> string), Empty }
            var kept: fn() -> string = fn() => "none";
            var list: List<fn() -> string> = [];
            var map: Map<string, fn() -> string> = [:];
            @DECLARATIONS@
            fn store(f: fn() -> string) {
                kept = f;
            }
            fn keep(f: fn() -> string) {
                @KEEP@
            }
            fn call(f: fn() -> string) -> string {
                return f();
            }
            {
                let items = [1, 2];
                let name = "a";
                keep(fn() => "${name}:${items.length}:${items[0]}");
                let other = [7, 8, 9];
                let n = 5;
                let ratio = 0.5;
                let flag = true;
                let word = "w";
                let inner = fn() => "x";
                let lambdas = [inner];
                print(call(fn() => "${other.length}:${n}:${ratio}:${flag}:${word}:${inner()}:${lambdas.length}"));
                @SHOW@
            }
            """;

    /// The program of the member-argument test: a scoped predicate and a scoped key, passed to a helper that hands
    /// them to each member that takes a function, directly and through an inlined lambda's capture; before the
    /// members, a scoped call of a lambda with other captures reuses the arena objects the checker off.
    private static final String MEMBER_PROGRAM = """
            fn call(f: fn() -> string) -> string {
                return f();
            }
            fn members(p: fn(i32) -> bool, key: fn(i32) -> i32) -> string {
                var xs = [5, 1, 4, 2, 3];
                let other = [7, 8, 9];
                let n = 5;
                let reuse = call(fn() => "${other.length}:${n}");
                let first = match xs.find(p) { Some(x) => x, None => 0 };
                let at = match xs.indexWhere(p) { Some(i) => i, None => -1 };
                let some = xs.any(fn(x) => p(x) && key(x) > 0);
                xs.sortBy(key);
                let sorted = "${xs[0]}${xs[1]}${xs[2]}${xs[3]}${xs[4]}";
                xs.sortByDescending(fn(x) => key(x));
                let removed = xs.removeWhere(p);
                let none = xs.removeWhere(fn(x) => p(x + 10) && x > 9);
                return "${reuse} ${first} ${at} ${some} ${sorted} ${xs[0]} ${removed} ${none} ${xs.length}";
            }
            {
                let limit = [3];
                let weights = [0, 10, 40, 20, 30, 50];
                print(members(fn(x) => x > limit[0], fn(x) => weights[x]));
            }
            """;

    /// The line the reusing call prints.
    private static final String REUSE = "3:5:0.5:true:w:x:1";

    /// What the kept value prints.
    private static final String KEPT = "a:2:1";

    /// Each retain site of F11 rule 6 that step 4 reaches: a name, the site's declarations, the body of `keep`, the
    /// code that calls the kept value, and whether `keep` itself prints the kept value (a site that ends with the
    /// call, so whose copy cannot meet a reuse: a missed retain there would release a scoped value, which fails).
    private static final List<Site> SITES = List.of(
            new Site("let local", "", "let g = f;\nprint(g());", "", true),
            new Site("var local", "", "var g = kept;\ng = f;\nprint(g());", "", true),
            new Site("block result", "", "let g = { f };\nprint(g());", "", true),
            new Site("if result", "", "let g = if one() > 0 { f } else { kept };\nprint(g());", "", true),
            new Site("match result", "", "let g = match one() {\n0 => kept,\n_ => f,\n};\nprint(g());", "", true),
            new Site("loop variable", "", "for g in [f, f] {\nkept = g;\n}", "print(kept());", false),
            new Site(
                    "return",
                    "fn same(f: fn() -> string) -> fn() -> string {\nreturn f;\n}",
                    "kept = same(f);",
                    "print(kept());",
                    false),
            new Site("module variable", "", "kept = f;", "print(kept());", false),
            new Site("module variable through a second helper", "", "store(f);", "print(kept());", false),
            new Site("struct field", "var box = Box { f: kept };", "box = Box { f: f };", "print(box.f());", false),
            new Site(
                    "variant field",
                    "var holder = Holder.Empty;",
                    "holder = Holder.One(f);",
                    "match holder {\nHolder.One(g) => print(g()),\nHolder.Empty => print(\"empty\"),\n}",
                    false),
            new Site(
                    "Some",
                    "var maybe: Option<fn() -> string> = None;",
                    "maybe = Some(f);",
                    "if let Some(g) = maybe {\nprint(g());\n}",
                    false),
            new Site(
                    "Ok",
                    "var result: Result<fn() -> string, string> = Err(\"no\");",
                    "result = Ok(f);",
                    "if let Ok(g) = result {\nprint(g());\n}",
                    false),
            new Site(
                    "Err",
                    "var result: Result<i32, fn() -> string> = Ok(0);",
                    "result = Err(f);",
                    "if let Err(g) = result {\nprint(g());\n}",
                    false),
            new Site("element store", "", "list = [kept];\nlist[0] = f;", "print(list[0]());", false),
            new Site("add", "", "list.add(f);", "print(list[0]());", false),
            new Site("insert", "", "list.insert(0, f);", "print(list[0]());", false),
            new Site("list literal", "", "list = [kept, f];", "print(list[1]());", false),
            new Site("filled", "", "list = List.filled(2, f);", "print(list[1]());", false),
            new Site("map store", "", "map[\"k\"] = f;", "if let Some(g) = map.get(\"k\") {\nprint(g());\n}", false),
            new Site(
                    "map literal", "", "map = [\"k\": f];", "if let Some(g) = map.get(\"k\") {\nprint(g());\n}", false),
            new Site("capture of an allocating lambda", "", "kept = fn() => f();", "print(kept());", false),
            new Site("capture of a direct lambda", "", "let h = fn() => f();\nprint(h());", "", true),
            new Site(
                    "parameter of a coroutine",
                    "coroutine fn hold(g: fn() -> string) {\nkept = g;\nwait next;\nprint(g());\n}",
                    "start hold(f);",
                    "print(kept());",
                    false),
            new Site("capture of a scoped lambda", "", "print(call(fn() => f()));", "", true),
            new Site(
                    "capture of an inlined lambda",
                    "",
                    "let seen = [0].any(fn(z) => {\nprint(f());\nz == 0\n});",
                    "",
                    true),
            new Site("argument of a further call", "", "print(call(f));", "", true),
            new Site(
                    "registry entry of a subscription",
                    "fn subscribe(h: fn()) {\nevents.ping.subscribe(h);\n}",
                    "subscribe(fn() => print(f()));",
                    "events.ping.raise();",
                    false),
            new Site(
                    "conversion to Java of a capturing scoped lambda",
                    "fn inner(g: fn()) {\nhost.callbacks.store(g);\n}",
                    "inner(fn() => print(f()));",
                    "host.callbacks.runStored();",
                    false));

    static Stream<Arguments> sites() {
        var cases = new ArrayList<Arguments>();
        for (var site : SITES) {
            for (var checked : List.of(true, false)) {
                cases.add(Arguments.of(site.name() + (checked ? ", checker on" : ", checker off"), site, checked));
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("sites")
    void aScopedValueWrittenIntoEachRetainSiteIsAHeapCopyThatOutlivesTheArenaObjectsReuse(
            String name, Site site, boolean checked) {
        var lines = new ArrayList<String>();
        var builder = Engine.builder();
        if (checked) {
            ApiAccess.factory().enableBorrowChecks(builder);
        }
        var vm = builder.declareClass(CallbackFixtures.Callback.class)
                .declareClass(Callbacks.class)
                .declareEvent("ping")
                .build()
                .newVm(lines::add);
        vm.defineReadOnlyVariable("host.callbacks", ScriptType.of(Callbacks.class), new Callbacks());
        vm.load(Source.of("scoped.script", programOf(site)));
        VmInvariants.check(vm);

        var expected = site.keepPrints() ? List.of(KEPT, REUSE) : List.of(REUSE, KEPT);
        assertThat(lines).as(name).containsExactlyElementsOf(expected);
    }

    /// A scoped predicate or key passed on to the members that take a function (design 4.2) works with the
    /// checker on and off, and both print the same.
    @ParameterizedTest(name = "checker on: {0}")
    @ValueSource(booleans = {true, false})
    void aScopedFunctionPassedToTheMembersThatTakeAFunctionWorks(boolean checked) {
        var lines = new ArrayList<String>();
        var builder = Engine.builder();
        if (checked) {
            ApiAccess.factory().enableBorrowChecks(builder);
        }
        var vm = builder.build().newVm(lines::add);
        vm.load(Source.of("scoped.script", MEMBER_PROGRAM));
        VmInvariants.check(vm);

        assertThat(lines).containsExactly("3:5 5 0 true 13425 2 2 0 3");
    }

    static Stream<Path> scopedFiles() {
        var directory = SuiteFiles.suiteRoot().resolve("functions").resolve("scoped");
        return SuiteFiles.childrenOf(directory).stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scopedFiles")
    void eachScopedFileGivesTheSameOutcomeWithTheCheckerOnAndOff(Path file) {
        var script = TestScriptParser.parse(SuiteFiles.sourceNameOf(file), SuiteFiles.read(file));

        var checked = StandardTestHost.run(script);
        var unchecked = StandardTestHost.runUnchecked(script);

        assertThat(OutcomeComparison.mismatches(script, checked)).isEmpty();
        assertThat(OutcomeComparison.mismatches(script, unchecked)).isEmpty();
        assertThat(unchecked.output()).isEqualTo(checked.output());
        assertThat(describe(unchecked.trap())).isEqualTo(describe(checked.trap()));
    }

    private static String programOf(Site site) {
        return PROGRAM.replace("@DECLARATIONS@", site.declarations() + "\nfn one() -> i32 {\nreturn 1;\n}")
                .replace("@KEEP@", site.keep())
                .replace("@SHOW@", site.show());
    }

    private static String describe(@Nullable ScriptTrap trap) {
        return trap == null ? "no trap" : String.valueOf(trap.getMessage());
    }

    /// A retain site: its name, its declarations, the body of `keep` writing `f` into it, the code that calls the
    /// kept value, and whether `keep` prints it itself.
    record Site(String name, String declarations, String keep, String show, boolean keepPrints) {}
}
