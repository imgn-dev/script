package be.imgn.script.testsuite;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.CompilationException;
import be.imgn.script.Diagnostic;
import be.imgn.script.Engine;
import be.imgn.script.ScriptType;
import be.imgn.script.Source;
import be.imgn.script.TypeInfo;
import be.imgn.script.VmDefinitions;
import be.imgn.script.VmDefinitions.ClassDefinition;
import be.imgn.script.VmDefinitions.FieldDefinition;
import be.imgn.script.testsuite.fixtures.Creature;
import be.imgn.script.testsuite.fixtures.Direction;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.function.IntBinaryOperator;
import java.util.function.IntUnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// What [VmDefinitions] lists is what scripts reach (design 5.15): for an engine declaring every fixture class,
/// record and enum of the suite, a script that uses a listed definition compiles, member by member, and on an engine
/// that shows only exposed members, a script that uses a member the other engine lists but this one does not, fails
/// with the diagnostic of a member the class does not have.
///
/// A member whose parameter types a script cannot write (a Java primitive that is no script type, an opaque class)
/// has no probe: a script passes it values it got from Java, which this test does not build. Two overloads whose
/// parameters are records of one struct are both listed, with the same script types, and a call cannot choose
/// between them (E0244): the listing shows what the declaration offers, the checker which call applies.
///
/// Like `ScriptSuiteTest`, it declares the fixture classes, so running it alone needs `FixtureClassesTest` too.
class ListingReachabilityTest {

    /// The functions that convert the Java primitive types that are no script types, as a script reads them.
    private static final Map<String, String> CONVERSIONS = Map.of(
            "double", "f32.fromDouble", "short", "i32.fromShort", "byte", "i32.fromByte", "char", "i32.fromChar");

    @Test
    void everyListedDefinitionCompilesFromAScript() {
        var engine = fixtureEngine(false);
        var definitions = engine.definitions();

        var failures = new TreeMap<String, List<String>>();
        var probes = probes(definitions);
        probes.forEach((member, probe) -> {
            var diagnostics = compile(engine, definitions, probe);
            if (!diagnostics.isEmpty()) {
                failures.put(
                        member, diagnostics.stream().map(Diagnostic::toString).toList());
            }
        });

        assertThat(probes).hasSizeGreaterThan(200);
        assertThat(failures).as("the listed members that do not compile").containsOnlyKeys("method Probe.locate(vec3)");
        assertThat(failures.get("method Probe.locate(vec3)"))
                .singleElement()
                .asString()
                .contains("E0244");
    }

    @Test
    void aMemberTheListingLeavesOutDoesNotCompile() {
        var listed = probes(fixtureEngine(false).definitions());
        var restricted = fixtureEngine(true);
        var definitions = restricted.definitions();
        var kept = probes(definitions);

        var leftOut = new TreeMap<>(listed);
        leftOut.keySet().removeAll(kept.keySet());
        var compiled = new ArrayList<String>();
        var otherwise = new TreeMap<String, List<String>>();
        leftOut.forEach((member, probe) -> {
            var codes = compile(restricted, definitions, probe).stream()
                    .map(Diagnostic::code)
                    .collect(Collectors.toSet());
            if (codes.isEmpty()) {
                compiled.add(member);
            } else if (!Set.of("E0230", "E0251").containsAll(codes)) {
                otherwise.put(member, List.copyOf(codes));
            }
        });

        assertThat(kept.keySet())
                .contains("method Counter.add(i32)", "constructor Counter(i32)", "field Counter.value")
                .noneMatch(member -> member.contains("Entity."));
        assertThat(leftOut).hasSizeGreaterThan(200).containsKey("method Entity.name()");
        assertThat(compiled).as("left-out members that compile").isEmpty();
        assertThat(otherwise).as("left-out members failing for another reason").isEmpty();
    }

    /// Returns an engine that declares every fixture class but those declared only on request, the suite's struct
    /// records and mapped enum, events, host arrays, functions and constants; one that shows only exposed members,
    /// if `exposedOnly`, exposing three members of `Counter` and nothing of the other classes.
    private static Engine fixtureEngine(boolean exposedOnly) {
        var builder = Engine.builder().exposedMembersOnly(exposedOnly);
        for (var fixture : FixtureClasses.classes().values()) {
            if (FixtureClasses.isOnRequest(fixture)) {
                continue;
            }
            if (exposedOnly && fixture.getSimpleName().equals("Counter")) {
                builder.declareClass(fixture, counter -> counter.expose("new", "add", "value"));
            } else {
                builder.declareClass(fixture);
            }
        }
        FixtureClasses.structs().forEach(struct -> struct.declare(builder));
        return builder.mapEnum(Direction.class, "compass.Direction")
                .declareEvent("entityHit", ScriptType.of(Creature.class), ScriptType.I32)
                .declareEvent("world.tick", ScriptType.F32)
                .declareHostArray("weights", ScriptType.F32)
                .defineFunction("dice.roll", IntUnaryOperator.class, sides -> sides)
                .defineFunction("add", IntBinaryOperator.class, Integer::sum)
                .defineConstant("rules.maxLevel", ScriptType.I32, 50)
                .defineConstant("rules.name", ScriptType.STRING, "classic")
                .build();
    }

    /// Returns the errors of compiling `probe` with the modules of the mapped enums.
    private static List<Diagnostic> compile(Engine engine, VmDefinitions definitions, Probe probe) {
        var sources = new ArrayList<Source>();
        for (var mapped : definitions.enums()) {
            var dot = mapped.name().lastIndexOf('.');
            sources.add(Source.of(
                    mapped.name().substring(0, dot) + ".script",
                    "export enum " + mapped.name().substring(dot + 1) + " { " + String.join(", ", mapped.variants())
                            + " }"));
        }
        var text = new StringBuilder();
        probe.imports().forEach(module -> text.append("import ").append(module).append(";\n"));
        text.append(probe.text());
        sources.add(Source.of("probe.script", text.toString()));
        try {
            var _ = engine.compileAll(sources, definitions);
            return List.of();
        } catch (CompilationException failure) {
            return failure.diagnostics().stream()
                    .filter(diagnostic -> diagnostic.severity() == Diagnostic.Severity.ERROR)
                    .toList();
        }
    }

    /// Returns a probe for each definition of `definitions` whose types a script can write, by a name that tells
    /// its kind and, for a member, its class and parameter types.
    private static Map<String, Probe> probes(VmDefinitions definitions) {
        var probes = new TreeMap<String, Probe>();
        for (var function : definitions.functions()) {
            call(probes, "function " + function.name(), function.name(), function.parameterTypes(), null);
        }
        for (var constant : definitions.constants()) {
            probes.put(
                    "constant " + constant.name(),
                    new Probe("fn probe() { let value = " + constant.name() + "; }", Set.of()));
        }
        for (var event : definitions.events()) {
            var parameters = IntStream.range(0, event.parameterTypes().size())
                    .mapToObj(index -> "a" + index)
                    .collect(Collectors.joining(", "));
            probes.put("event " + event.name(), new Probe("on " + event.name() + "(" + parameters + ") { }", Set.of()));
        }
        for (var array : definitions.hostArrays()) {
            probes.put(
                    "host array " + array.name(),
                    new Probe("fn probe() { let element = " + array.name() + "[0]; }", Set.of()));
        }
        for (var struct : definitions.structs()) {
            var text = new StringBuilder("fn probe(value: " + struct.name() + ") {");
            struct.fields()
                    .forEach(field -> text.append(" let ")
                            .append(field.name())
                            .append(" = value.")
                            .append(field.name())
                            .append(";"));
            probes.put("struct " + struct.name(), new Probe(text + " }", Set.of()));
        }
        for (var type : definitions.classes()) {
            classProbes(probes, type);
        }
        return probes;
    }

    private static void classProbes(Map<String, Probe> probes, ClassDefinition type) {
        for (var constructor : type.constructors()) {
            call(probes, "constructor " + type.name(), "new " + type.name(), constructor.parameterTypes(), null);
        }
        for (var method : type.methods()) {
            var name = "method " + type.name() + "." + method.name();
            if (method.isStatic()) {
                call(probes, name, type.name() + "." + method.name(), method.parameterTypes(), null);
            } else {
                call(probes, name, "receiver." + method.name(), method.parameterTypes(), type.name());
            }
        }
        for (var field : type.fields()) {
            fieldProbe(probes, type, field);
        }
    }

    private static void fieldProbe(Map<String, Probe> probes, ClassDefinition type, FieldDefinition field) {
        var receiver = field.isStatic() ? type.name() : "receiver";
        var parameters = new StringJoiner(", ", "(", ")");
        if (!field.isStatic()) {
            parameters.add("receiver: " + type.name());
        }
        var imports = new LinkedHashSet<String>();
        var writeType = field.writeType();
        var fieldType = writeType.isPresent() ? scriptType(writeType.get(), imports) : null;
        var read = receiver + "." + field.name();
        if (field.type() instanceof TypeInfo.Other(var javaType) && CONVERSIONS.containsKey(javaType)) {
            read = CONVERSIONS.get(javaType) + "(" + read + ")";
        }
        var body = new StringBuilder(" let read = " + read + ";");
        if (fieldType != null) {
            parameters.add("written: " + fieldType);
            body.append(" ").append(receiver).append(".").append(field.name()).append(" = written;");
        }
        probes.put(
                "field " + type.name() + "." + field.name(),
                new Probe("fn probe" + parameters + " {" + body + " }", imports));
    }

    /// Adds a probe that calls `callee` with arguments of `parameterTypes`, through a parameter `receiver` of the
    /// class `receiverType` if it is not `null`, unless a script cannot write one of the types.
    private static void call(
            Map<String, Probe> probes,
            String name,
            String callee,
            List<TypeInfo> parameterTypes,
            @Nullable String receiverType) {
        var imports = new LinkedHashSet<String>();
        var parameters = new StringJoiner(", ", "(", ")");
        if (receiverType != null) {
            parameters.add("receiver: " + receiverType);
        }
        var arguments = new StringJoiner(", ", "(", ")");
        var signature = new StringJoiner(", ", "(", ")");
        for (var index = 0; index < parameterTypes.size(); index++) {
            var type = scriptType(parameterTypes.get(index), imports);
            if (type == null) {
                return;
            }
            parameters.add("a" + index + ": " + type);
            arguments.add("a" + index);
            signature.add(type);
        }
        probes.put(name + signature, new Probe("fn probe" + parameters + " { " + callee + arguments + "; }", imports));
    }

    /// Returns how a script writes `type`, adding the modules it imports to `imports`, or `null` if a script cannot
    /// write it.
    private static @Nullable String scriptType(TypeInfo type, Set<String> imports) {
        return switch (type) {
            case TypeInfo.Builtin builtin -> builtin.equals(TypeInfo.Builtin.UNIT) ? null : builtin.name();
            case TypeInfo.Struct(var name, var _) -> name;
            case TypeInfo.JavaClass(var name, var _) -> name;
            case TypeInfo.EnumType(var name, var module, var _, var _) -> {
                imports.add(module);
                yield module + "." + name;
            }
            case TypeInfo.NullableOf(var base) -> suffixed(scriptType(base, imports), "?");
            case TypeInfo.OptionOf(var value) -> wrapped("Option<", scriptType(value, imports));
            case TypeInfo.ListOf(var element) -> wrapped("List<", scriptType(element, imports));
            case TypeInfo.ArrayOf(var element) -> wrapped("Array<", scriptType(element, imports));
            case TypeInfo.MapOf _, TypeInfo.ResultOf _, TypeInfo.FunctionOf _ -> functionType(type, imports);
            case TypeInfo.Opaque _, TypeInfo.Other _ -> null;
        };
    }

    private static @Nullable String functionType(TypeInfo type, Set<String> imports) {
        var parts = new ArrayList<TypeInfo>();
        switch (type) {
            case TypeInfo.MapOf(var key, var value) -> parts.addAll(List.of(key, value));
            case TypeInfo.ResultOf(var ok, var error) -> parts.addAll(List.of(ok, error));
            case TypeInfo.FunctionOf(var parameters, var result) -> {
                parts.addAll(parameters);
                if (!result.equals(TypeInfo.Builtin.UNIT)) {
                    parts.add(result);
                }
            }
            default -> throw new IllegalArgumentException(type.toString());
        }
        for (var part : parts) {
            if (scriptType(part, imports) == null) {
                return null;
            }
        }
        return type.name();
    }

    private static @Nullable String suffixed(@Nullable String text, String suffix) {
        return text == null ? null : text + suffix;
    }

    private static @Nullable String wrapped(String prefix, @Nullable String text) {
        return text == null ? null : prefix + text + ">";
    }

    /// A script that uses one definition: its text, and the modules it imports.
    private record Probe(String text, Set<String> imports) {}
}
