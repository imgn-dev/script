package be.imgn.script;

import be.imgn.script.VmDefinitions.ClassDefinition;
import be.imgn.script.VmDefinitions.ConstantDefinition;
import be.imgn.script.VmDefinitions.EnumDefinition;
import be.imgn.script.VmDefinitions.EventDefinition;
import be.imgn.script.VmDefinitions.FieldDefinition;
import be.imgn.script.VmDefinitions.FunctionDefinition;
import be.imgn.script.VmDefinitions.HostArrayDefinition;
import be.imgn.script.VmDefinitions.MethodDefinition;
import be.imgn.script.VmDefinitions.StructDefinition;
import be.imgn.script.VmDefinitions.VariableDefinition;
import be.imgn.script.internal.host.Exports;
import be.imgn.script.internal.java.ClassModel;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.java.JavaClasses;
import be.imgn.script.internal.java.JavaMember;
import be.imgn.script.internal.java.JavaMethod;
import be.imgn.script.internal.java.StructRecord;
import be.imgn.script.internal.semantics.JavaTypes;
import be.imgn.script.internal.semantics.PredeclaredNames;
import be.imgn.script.internal.semantics.StructSymbol;
import be.imgn.script.internal.semantics.Type;
import be.imgn.script.internal.syntax.Lexer;
import be.imgn.script.internal.vm.GlobalScope;
import be.imgn.script.internal.vm.Signature.ConstantSignature;
import be.imgn.script.internal.vm.Signature.FunctionSignature;
import be.imgn.script.internal.vm.Signature.HostArraySignature;
import be.imgn.script.internal.vm.Signature.VariableSignature;
import java.lang.reflect.Executable;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.StringJoiner;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;

/// Lists what a [VmDefinitions] offers scripts (design 5.15), from the definitions, the events and the Java classes
/// the compiler resolves names against, with the types each member has for the checker and the host's
/// descriptions.
final class DefinitionListing {

    private DefinitionListing() {}

    static List<FunctionDefinition> functions(VmDefinitions definitions) {
        var scope = definitions.scope();
        var classes = scope.javaClasses();
        var functions = new ArrayList<FunctionDefinition>();
        for (var record : scope.definitions()) {
            if (record.signature() instanceof FunctionSignature(var parameters, var result, var _)) {
                var description = scope.description(record.path());
                functions.add(new FunctionDefinition(
                        record.path(),
                        typeInfos(parameters, classes),
                        description == null ? null : description.parameterNames(),
                        Exports.typeInfo(result, classes),
                        description == null ? null : description.text()));
            }
        }
        functions.sort(Comparator.comparing(FunctionDefinition::name));
        return List.copyOf(functions);
    }

    static List<ConstantDefinition> constants(VmDefinitions definitions) {
        var scope = definitions.scope();
        var constants = new ArrayList<ConstantDefinition>();
        for (var record : scope.definitions()) {
            if (record.signature() instanceof ConstantSignature(var type, var value)) {
                constants.add(new ConstantDefinition(
                        record.path(), Exports.typeInfo(type, scope.javaClasses()), value, text(scope, record.path())));
            }
        }
        constants.sort(Comparator.comparing(ConstantDefinition::name));
        return List.copyOf(constants);
    }

    static List<VariableDefinition> variables(VmDefinitions definitions) {
        var scope = definitions.scope();
        var variables = new ArrayList<VariableDefinition>();
        for (var record : scope.definitions()) {
            if (record.signature() instanceof VariableSignature(var type, var readOnly, var _)) {
                variables.add(new VariableDefinition(
                        record.path(),
                        Exports.typeInfo(type, scope.javaClasses()),
                        readOnly,
                        text(scope, record.path())));
            }
        }
        variables.sort(Comparator.comparing(VariableDefinition::name));
        return List.copyOf(variables);
    }

    static List<EventDefinition> events(VmDefinitions definitions) {
        var scope = definitions.scope();
        var descriptions = definitions.engine().descriptions();
        var events = new ArrayList<EventDefinition>();
        for (var event : scope.events().all()) {
            events.add(new EventDefinition(
                    event.path(),
                    typeInfos(event.parameterTypes(), scope.javaClasses()),
                    descriptions.event(event.path())));
        }
        events.sort(Comparator.comparing(EventDefinition::name));
        return List.copyOf(events);
    }

    static List<HostArrayDefinition> hostArrays(VmDefinitions definitions) {
        var scope = definitions.scope();
        var hostArrays = new ArrayList<HostArrayDefinition>();
        for (var record : scope.definitions()) {
            if (record.signature() instanceof HostArraySignature hostArray) {
                hostArrays.add(new HostArrayDefinition(
                        record.path(),
                        Exports.typeInfo(hostArray.elementType(), scope.javaClasses()),
                        text(scope, record.path())));
            }
        }
        hostArrays.sort(Comparator.comparing(HostArrayDefinition::name));
        return List.copyOf(hostArrays);
    }

    static List<ClassDefinition> classes(VmDefinitions definitions) {
        var classes = definitions.scope().javaClasses();
        var descriptions = definitions.engine().descriptions();
        var listed = new ArrayList<ClassDefinition>();
        for (var declaredClass : classes.declaredClasses()) {
            listed.add(classDefinition(classes.model(declaredClass), classes, descriptions));
        }
        listed.sort(Comparator.comparing(ClassDefinition::name));
        return List.copyOf(listed);
    }

    private static ClassDefinition classDefinition(
            ClassModel model, JavaClasses classes, EngineDescriptions descriptions) {
        var through = model.declaredClass().javaClass();
        var constructors = new ArrayList<MethodDefinition>();
        for (var constructor : model.constructors()) {
            constructors.add(methodDefinition("new", constructor, through, classes, descriptions));
        }
        var methods = new ArrayList<MethodDefinition>();
        model.methods().forEach((name, overloads) -> {
            for (var method : nameable(name) ? overloads : List.<JavaMethod>of()) {
                methods.add(methodDefinition(name, method, through, classes, descriptions));
            }
        });
        var fields = new ArrayList<FieldDefinition>();
        model.fields().forEach((name, field) -> {
            if (nameable(name)) {
                fields.add(new FieldDefinition(
                        name,
                        field.isStatic(),
                        Exports.typeInfo(JavaTypes.resultType(field.type()), classes),
                        field.writable() ? Exports.typeInfo(JavaTypes.parameterType(field.type()), classes) : null,
                        memberDescription(descriptions, through, field, name)));
            }
        });
        var supertypes = model.declaredSupertypes().stream()
                .map(DeclaredClass::scriptName)
                .toList();
        return new ClassDefinition(
                model.declaredClass().scriptName(),
                through,
                supertypes,
                constructors,
                methods,
                fields,
                descriptions.javaClass(through));
    }

    private static MethodDefinition methodDefinition(
            String name, JavaMethod method, Class<?> through, JavaClasses classes, EngineDescriptions descriptions) {
        var parameters = new ArrayList<TypeInfo>();
        for (var parameter : method.parameters()) {
            parameters.add(Exports.typeInfo(JavaTypes.parameterType(parameter), classes));
        }
        return new MethodDefinition(
                name,
                method.isStatic(),
                parameters,
                parameterNamesOf(method.member()),
                Exports.typeInfo(JavaTypes.callType(method), classes),
                memberDescription(descriptions, through, method, name));
    }

    /// Returns whether a script can write `name`, the name of a member, after a dot: a Java name that is no script
    /// identifier, such as an enum constant `HELD$DOWN`, or that is a keyword, names a member that scripts never
    /// reach.
    private static boolean nameable(String name) {
        return Lexer.isIdentifier(name) && !Lexer.isKeyword(name);
    }

    /// Returns the description of `member`, named `name`, of the class `through`: the one the declaration of
    /// `through` gives, else the one the declaration of the class that declares it gives, each giving the member
    /// exactly, else its name.
    private static @Nullable String memberDescription(
            EngineDescriptions descriptions, Class<?> through, JavaMember member, String name) {
        var own = descriptions.member(through, through, name, member.member());
        return own != null
                ? own
                : descriptions.member(member.declaringClass().javaClass(), through, name, member.member());
    }

    /// Returns the names of the parameters of `executable` if its class was compiled with `-parameters`, else
    /// `null`.
    static @Nullable List<String> parameterNamesOf(Executable executable) {
        var parameters = executable.getParameters();
        return Arrays.stream(parameters).allMatch(Parameter::isNamePresent)
                ? Arrays.stream(parameters).map(Parameter::getName).toList()
                : null;
    }

    /// Returns the host's description text of the definition at `path` of `scope`, or `null`.
    private static @Nullable String text(GlobalScope scope, String path) {
        var description = scope.description(path);
        return description == null ? null : description.text();
    }

    static List<StructDefinition> structs(VmDefinitions definitions) {
        var classes = definitions.scope().javaClasses();
        var descriptions = definitions.engine().descriptions();
        var structs = new IdentityHashMap<StructSymbol, List<StructRecord>>();
        for (var record : classes.structRecords().byClass().values()) {
            structs.computeIfAbsent(record.struct(), classes.structRecords()::recordsOf);
        }
        var listed = new ArrayList<StructDefinition>();
        structs.forEach((struct, records) -> {
            var fields = new ArrayList<StructDefinition.Field>();
            for (var field : struct.fields()) {
                fields.add(new StructDefinition.Field(field.name(), Exports.typeInfo(field.type(), classes)));
            }
            var recordClasses = records.stream()
                    .<Class<? extends Record>>map(StructRecord::record)
                    .toList();
            listed.add(new StructDefinition(struct.name(), fields, recordClasses, descriptions.struct(struct.name())));
        });
        listed.sort(Comparator.comparing(StructDefinition::name));
        return List.copyOf(listed);
    }

    static List<EnumDefinition> enums(VmDefinitions definitions) {
        var descriptions = definitions.engine().descriptions();
        var listed = new ArrayList<EnumDefinition>();
        definitions.scope().javaClasses().enumMappings().forEach((name, enumClass) -> {
            var variants = new ArrayList<String>();
            for (var constant : enumClass.getEnumConstants()) {
                variants.add(((Enum<?>) constant).name());
            }
            listed.add(new EnumDefinition(name, enumClass, variants, descriptions.mappedEnum(name)));
        });
        listed.sort(Comparator.comparing(EnumDefinition::name));
        return List.copyOf(listed);
    }

    static List<String> builtInNamespaces(VmDefinitions definitions) {
        return PredeclaredNames.namespaces(definitions.scope().builtInRandom());
    }

    /// Returns `types` as a parameter list, `(i32, string)`, each named by `names` if it is not `null`:
    /// `(range: f32, label: string)`.
    static String parameterText(List<TypeInfo> types, @Nullable List<String> names) {
        var text = new StringJoiner(", ", "(", ")");
        for (var index = 0; index < types.size(); index++) {
            text.add((names == null ? "" : names.get(index) + ": ")
                    + types.get(index).name());
        }
        return text.toString();
    }

    /// Returns the names of `count` parameters: `names` if it is not `null`, else `arg0`, `arg1`...
    static List<String> parameterNames(@Nullable List<String> names, int count) {
        return names != null
                ? List.copyOf(names)
                : IntStream.range(0, count).mapToObj(index -> "arg" + index).toList();
    }

    /// Returns the signature `name(range: f32) -> i32` of a function or method, its parameters named by `names` if
    /// it is not `null`, without a result type for a result of type `()`, as a function type leaves it out
    /// ([TypeInfo.FunctionOf#name()]).
    static String signatureText(String name, List<TypeInfo> types, @Nullable List<String> names, TypeInfo resultType) {
        var parameters = name + parameterText(types, names);
        return resultType.equals(TypeInfo.Builtin.UNIT) ? parameters : parameters + " -> " + resultType.name();
    }

    private static List<TypeInfo> typeInfos(List<Type> types, JavaClasses classes) {
        return types.stream().map(type -> Exports.typeInfo(type, classes)).toList();
    }
}
