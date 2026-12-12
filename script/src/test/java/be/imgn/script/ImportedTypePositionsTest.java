package be.imgn.script;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.VmInvariants;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/// A type of another module, named through its module (`a.P`) or imported by name (`P`), written inside every type
/// shape (type arguments of every generic type, parameter and result types of function types, nested combinations)
/// in every position a module writes a type: a struct's field, a variant's payload, a module variable, a local, a
/// parameter, a result, a lambda's parameter and result, a method's parameter. Each case builds a value of the type
/// there and reads the imported struct or sum type back out of it, so that code generation reaches both the
/// construction and the use.
///
/// Events take no type a module declares (their parameters are host types), so they are not a position here.
class ImportedTypePositionsTest {

    /// The module every case imports: a struct, a sum type and a struct of recursive data.
    private static final String EXPORTER = """
            export struct P { x: i32 }
            export enum S { One(i32), Two }
            export struct N { x: i32, kids: List<N> }
            """;

    private static final List<Shape> SHAPES = List.of(
            new Shape("%P", "%P { x: 7 }", "v.x"),
            new Shape("List<%P>", "[%P { x: 7 }]", "v[0].x"),
            new Shape("Array<%P>", "[%P { x: 7 }]", "v[0].x"),
            new Shape("Map<i32, %P>", "[1: %P { x: 7 }]", "v[1].x"),
            new Shape("Map<%P, i32>", "[%P { x: 1 }: 7]", "v[%P { x: 1 }]"),
            new Shape("Option<%P>", "Some(%P { x: 7 })", "match v { Some(p) => p.x, None => 0 }"),
            new Shape("Result<%P, i32>", "Ok(%P { x: 7 })", "match v { Ok(p) => p.x, Err(e) => e }"),
            new Shape("Result<i32, %P>", "Err(%P { x: 7 })", "match v { Ok(n) => n, Err(p) => p.x }"),
            new Shape("fn(%P) -> i32", "fn(p: %P) -> i32 => p.x", "v(%P { x: 7 })"),
            new Shape("fn() -> %P", "fn() -> %P => %P { x: 7 }", "v().x"),
            new Shape("fn(%P) -> %P", "fn(p: %P) -> %P => p", "v(%P { x: 7 }).x"),
            new Shape("List<List<%P>>", "[[%P { x: 7 }]]", "v[0][0].x"),
            new Shape("Option<List<%P>>", "Some([%P { x: 7 }])", "match v { Some(l) => l[0].x, None => 0 }"),
            new Shape("List<fn(%P) -> %P>", "[fn(p: %P) -> %P => p]", "v[0](%P { x: 7 }).x"),
            new Shape(
                    "fn(List<%P>) -> Option<%P>",
                    "fn(l: List<%P>) -> Option<%P> => l.get(0)",
                    "match v([%P { x: 7 }]) { Some(p) => p.x, None => 0 }"),
            new Shape("Map<string, List<%P>>", "[\"k\": [%P { x: 7 }]]", "v[\"k\"][0].x"),
            new Shape(
                    "Option<fn() -> %P>", "Some(fn() -> %P => %P { x: 7 })", "match v { Some(f) => f().x, None => 0 }"),
            new Shape("%S", "%S.One(7)", "match v { %S.One(n) => n, %S.Two => 0 }"),
            new Shape("List<%S>", "[%S.One(7)]", "match v[0] { %S.One(n) => n, %S.Two => 0 }"),
            new Shape("Option<%S>", "Some(%S.One(7))", "match v { Some(%S.One(n)) => n, _ => 0 }"),
            new Shape("fn(%S) -> %S", "fn(s: %S) -> %S => s", "match v(%S.One(7)) { %S.One(n) => n, %S.Two => 0 }"),
            new Shape("Map<%S, i32>", "[%S.One(1): 7]", "v[%S.One(1)]"),
            new Shape("%N", "%N { x: 7, kids: [] }", "v.x"),
            new Shape("List<%N>", "[%N { x: 0, kids: [%N { x: 7, kids: [] }] }]", "v[0].kids[0].x"),
            new Shape("fn(%N) -> %N", "fn(n: %N) -> %N => n", "v(%N { x: 7, kids: [] }).x"));

    private static final List<Position> POSITIONS = List.of(
            new Position("struct field", """
                    struct H { f: {T} }
                    export fn run() -> i32 {
                        let h = H { f: {V} };
                        let v = h.f;
                        return {PROBE};
                    }
                    """),
            new Position("variant payload", """
                    enum E { A({T}), B }
                    export fn run() -> i32 {
                        let e = E.A({V});
                        if let E.A(v) = e { return {PROBE}; }
                        return 0;
                    }
                    """),
            new Position("module var", """
                    var v: {T} = {V};
                    export fn run() -> i32 { return {PROBE}; }
                    """),
            new Position("module let", """
                    let v: {T} = {V};
                    export fn run() -> i32 { return {PROBE}; }
                    """),
            new Position("local", """
                    export fn run() -> i32 {
                        var v: {T} = {V};
                        v = {V};
                        return {PROBE};
                    }
                    """),
            new Position("parameter", """
                    fn use(v: {T}) -> i32 { return {PROBE}; }
                    export fn run() -> i32 { return use({V}); }
                    """),
            new Position("result", """
                    fn make() -> {T} { return {V}; }
                    export fn run() -> i32 {
                        let v = make();
                        return {PROBE};
                    }
                    """),
            new Position("lambda parameter", """
                    export fn run() -> i32 {
                        let f = fn(v: {T}) -> i32 { return {PROBE}; };
                        return f({V});
                    }
                    """),
            new Position("lambda result", """
                    export fn run() -> i32 {
                        let f = fn() -> {T} { return {V}; };
                        let v = f();
                        return {PROBE};
                    }
                    """),
            new Position("method parameter", """
                    struct M {
                        n: i32
                        fn use(self, v: {T}) -> i32 { return {PROBE}; }
                    }
                    export fn run() -> i32 { return M { n: 0 }.use({V}); }
                    """));

    private static final List<Naming> NAMINGS = List.of(
            new Naming("through the module", "import a;", "a."),
            new Naming("imported by name", "from a import P, S, N;", ""));

    static Stream<Arguments> cases() {
        var cases = new ArrayList<Arguments>();
        for (var naming : NAMINGS) {
            for (var position : POSITIONS) {
                for (var shape : SHAPES) {
                    cases.add(Arguments.of(
                            position.name(), shape.type(), naming.name(), importer(naming, position, shape)));
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}, {1}, {2}")
    @MethodSource("cases")
    void aValueOfTheTypeIsBuiltAndRead(String position, String type, String naming, String importer) {
        var vm = Engine.create().newVm(_ -> {});
        vm.load(Source.of("a.script", EXPORTER));

        vm.load(Source.of("b.script", importer));

        assertThat(vm.call("b", "run")).as(importer).isEqualTo(7);
        VmInvariants.check(vm);
    }

    private static String importer(Naming naming, Position position, Shape shape) {
        var struct = naming.prefix() + "P";
        var sum = naming.prefix() + "S";
        var recursive = naming.prefix() + "N";
        var code = position.template()
                .replace("{T}", named(shape.type(), struct, sum, recursive))
                .replace("{V}", named(shape.value(), struct, sum, recursive))
                .replace("{PROBE}", named(shape.probe(), struct, sum, recursive));
        return naming.imports() + "\n" + code;
    }

    private static String named(String text, String struct, String sum, String recursive) {
        return text.replace("%P", struct).replace("%S", sum).replace("%N", recursive);
    }
    /// A type shape: the type as written, a value of it and an `i32` expression reading 7 back from `v`, a value of
    /// it, each with `%P` for the imported struct, `%S` for the imported sum type and `%N` for the imported
    /// recursive struct.
    private record Shape(String type, String value, String probe) {}

    /// A position: a module's text with `{T}` for the type, `{V}` for a value of it, `{PROBE}` for the expression that
    /// reads 7 from `v`, whose exported `run` returns that expression's value.
    private record Position(String name, String template) {}

    /// How the importer names the exported types: the qualifier it puts before each, and the imports it writes.
    private record Naming(String name, String imports, String prefix) {}
}
