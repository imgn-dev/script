package be.imgn.script.internal.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.internal.runtime.CompilerRuntime.MemberKind;
import be.imgn.script.internal.runtime.CompilerRuntime.RuntimeMember;
import be.imgn.script.internal.runtime.support.Meter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/// Every member of the compiler runtime whose work or allocation grows with data is charged before it works, or
/// bounded by something charged or constant (milestone 8 design 4.3, 16.3). The members come from
/// [CompilerRuntime]'s own lists, never from a list kept here: a member is **proportional** when its code, or
/// the code of the support methods it calls, holds a loop (a jump back), an array of a size that is no
/// constant, or a call of a JDK method whose work grows with its operands ([#PROPORTIONAL_JDK_METHODS]). Each
/// proportional member must be in [#TREATMENTS], the table mirroring design 4.3: either charged, when the code
/// a metered compile calls (its metered twin, or the member itself) reaches a charge of the meter, or bounded,
/// with the reason it needs none. So a new member whose work grows, charged nowhere, fails here.
class RuntimeChargeAuditTest {

    /// The package whose methods the analysis follows: the runtime's support classes, which generated code calls.
    private static final String SUPPORT_PACKAGE = "be.imgn.script.internal.runtime.support";

    private static final ClassDesc METER = Meter.class.describeConstable().orElseThrow();

    /// The methods of the meter that charge the execution budget.
    private static final Set<String> CHARGES =
            Set.of("enter", "charge", "chunk", "chargeIterations", "chargeWork", "chargeString", "chargeBuiltString");

    /// The JDK methods, by class and name, whose work grows with their operands.
    private static final Map<String, Set<String>> PROPORTIONAL_JDK_METHODS = Map.of(
            "java/lang/String",
            Set.of(
                    "concat",
                    "substring",
                    "trim",
                    "contains",
                    "indexOf",
                    "equals",
                    "compareTo",
                    "startsWith",
                    "endsWith",
                    "hashCode"),
            "java/lang/System",
            Set.of("arraycopy"),
            "java/util/Arrays",
            Set.of("fill", "copyOf", "copyOfRange"),
            "java/lang/StringBuilder",
            Set.of("append", "toString"),
            "java/lang/Float",
            Set.of("parseFloat"));

    /// How design 4.3 treats each proportional member, by its [#keyOf(RuntimeMember)].
    private static final Map<String, Treatment> TREATMENTS = treatments();

    /// The methods of every support member, twins included, where the walk of another member stops.
    private static final Set<Method> MEMBER_METHODS = Stream.of(
                    CompilerRuntime.members(), CompilerRuntime.meterMembers(), CompilerRuntime.eventBridgeMembers())
            .flatMap(List::stream)
            .filter(member -> member.kind() != MemberKind.BOOTSTRAP_METHOD)
            .map(Method::of)
            .filter(method -> isSupport(method.owner()))
            .collect(Collectors.toUnmodifiableSet());

    private final Map<String, @Nullable ClassModel> models = new HashMap<>();

    private static Map<String, Treatment> treatments() {
        var treatments = new TreeMap<String, Treatment>();
        var strings = "length / 16 of the result, the shorter or the parsed string, or the search's worst case";
        for (var key : List.of(
                "Strings.concat(LString;LString;)LString;",
                "Strings.substring(LString;II)LString;",
                "Strings.contains(LString;LString;)Z",
                "Strings.trim(LString;)LString;",
                "Strings.equalsNullable(LString;LString;)Z",
                "Strings.interpolate(LString;LString;)LString;",
                "Strings.interpolate(LString;LString;LString;)LString;",
                "Strings.interpolate(LString;LString;LString;LString;)LString;",
                "Strings.interpolate([LString;)LString;",
                "String.equals(LObject;)Z",
                "String.compareTo(LString;)I",
                "String.startsWith(LString;)Z",
                "String.endsWith(LString;)Z",
                "String.indexOf(LString;)I",
                "TextForms.quoted(LString;)LString;",
                "TextForms.list([LString;)LString;",
                "TextForms.map([LString;[LString;)LString;",
                "Numbers.parseI32(LReturnRegisters;LString;)I",
                "Numbers.parseI64(LReturnRegisters;LString;)I",
                "Numbers.parseF32(LReturnRegisters;LString;)I")) {
            treatments.put(key, Treatment.charged(strings));
        }
        var hash = "a string caches its hash, computed once in its length, which its creation was charged for";
        treatments.put("String.hashCode()I", Treatment.bounded(hash));
        treatments.put("Strings.hashNullable(LString;)I", Treatment.bounded(hash));
        treatments.put(
                "ExceptionMapping.matches(LException;)Z",
                Treatment.bounded("loops over the exception types the host mapped, fixed for the VM"));
        var random = "Lemire's method draws again with a probability below 1/2: two draws expected";
        treatments.put("DeterministicRandom.nextI32(I)I", Treatment.bounded(random));
        treatments.put("DeterministicRandom.rangeI32(II)I", Treatment.bounded(random));
        treatments.put("DeterministicRandom.nextI64(J)J", Treatment.bounded(random));
        treatments.put("DeterministicRandom.rangeI64(JJ)J", Treatment.bounded(random));
        treatments.put(
                "DeterministicMath.pow(JI)J", Treatment.bounded("one step per bit of the `i32` exponent: at most 31"));
        var mulDiv = "the 128-by-64 division of two 32-bit digits, each corrected at most twice";
        for (var name : List.of("mulDiv(JJJ)J", "mulDivRound(JJJ)J", "mulDivCeil(JJJ)J")) {
            treatments.put("DeterministicMath." + name, Treatment.bounded(mulDiv));
        }

        var creation = "n × width / 16 before allocating";
        treatments.put("ColumnStorage.create(LColumnShape;I)LColumnStorage;", Treatment.charged(creation));
        treatments.put("MapStorage.create(LColumnShape;I)LMapStorage;", Treatment.charged(creation));
        treatments.put(
                "ColumnStorage.fill()V",
                Treatment.bounded("writes the elements of `filled`, whose creation charged them"));
        var copy = "a copy: length × width / 16 before allocating";
        for (var key : List.of(
                "ColumnStorage.detach()LColumnStorage;",
                "ColumnStorage.retain(LColumnStorage;)LColumnStorage;",
                "MapStorage.detach()LMapStorage;",
                "MapStorage.retain(LMapStorage;)LMapStorage;",
                "JavaAdapter.toJava(LFunctionValue;)LObject;")) {
            treatments.put(key, Treatment.charged(copy));
        }
        var amortised = "amortised growth, a constant per operation (AL1)";
        treatments.put("ColumnStorage.reserveSlot()V", Treatment.bounded(amortised));
        treatments.put("MapStorage.reserveEntry(I)V", Treatment.bounded(amortised));
        var shift = "the shift, moved × width / 16 before moving";
        treatments.put("ColumnStorage.insertSlot(I)V", Treatment.charged(shift));
        treatments.put("ColumnStorage.removeAt(I)V", Treatment.charged(shift));
        var oneElement = "neutralises the columns of one element, as many as its shape has";
        treatments.put("ColumnStorage.swapRemove(I)V", Treatment.bounded(oneElement));
        treatments.put("ColumnStorage.removeLast()V", Treatment.bounded(oneElement));
        treatments.put(
                "MapStorage.appendEntry()V",
                Treatment.charged("the index's rebuild, 3 × cap / 16; its walk to the entry's place and the shift"
                        + " after it end where the charged probe of the lookup before it ended"));
        treatments.put(
                "MapStorage.removeEntry(I)V",
                Treatment.charged("the entries its backward shift moves, or the index's rebuild, before changing it"));
        var prepaid = "neutralises elements each prepaid by the operation that added it";
        treatments.put("ColumnStorage.clear()V", Treatment.bounded(prepaid));
        treatments.put("MapStorage.clear()V", Treatment.bounded(prepaid));
        var marks = "allocated once during the first pass of `removeWhere` or `sortBy`, a chunked collection loop";
        treatments.put("ColumnStorage.markForRemoval(IZ)V", Treatment.bounded(marks));
        treatments.put("ColumnStorage.setIntKey(II)V", Treatment.bounded(marks));
        treatments.put("ColumnStorage.setFloatKey(IF)V", Treatment.bounded(marks));
        treatments.put("ColumnStorage.setLongKey(IJ)V", Treatment.bounded(marks));
        treatments.put("ColumnStorage.setReferenceKey(ILObject;)V", Treatment.bounded(marks));
        treatments.put(
                "ColumnStorage.removeMarked()I", Treatment.charged("the finishing pass, n × width / 16, before it"));
        var sort = "n × ceil(log2 n) comparisons and the permutation's n × width / 16, before sorting";
        treatments.put("ColumnStorage.sortByKeys(Z)V", Treatment.charged(sort));
        treatments.put("ColumnStorage.sortElements(Z)V", Treatment.charged(sort));
        var release = "a release walk: each object is released once, and its creation or copy was charged";
        treatments.put("ColumnStorage.release(LColumnStorage;)LColumnStorage;", Treatment.bounded(release));
        treatments.put("MapStorage.release(LMapStorage;)LMapStorage;", Treatment.bounded(release));
        treatments.put("FunctionValue.release(LFunctionValue;)LFunctionValue;", Treatment.bounded(release));
        treatments.put("PinStack.unwindTo(I)V", Treatment.bounded(release));

        var pins = "amortised growth of the pin stack, whose depth the call depth bounds";
        treatments.put("PinStack.pin(LColumnStorage;)V", Treatment.bounded(pins));
        treatments.put("PinStack.protect(LColumnStorage;)V", Treatment.bounded(pins));
        treatments.put("PinStack.pin(LMapStorage;)V", Treatment.bounded(pins));
        treatments.put("PinStack.protect(LMapStorage;)V", Treatment.bounded(pins));
        treatments.put("PinStack.protect(LFunctionValue;)V", Treatment.bounded(pins));
        var captures = "the captures of the value's layout, as many as its lambda's source declares";
        treatments.put("FunctionSlot.newValue()LFunctionValue;", Treatment.bounded(captures));
        treatments.put("FunctionValue.retain(LFunctionValue;)LFunctionValue;", Treatment.bounded(captures));
        treatments.put("PinStack.pushScoped(LFunctionSlot;)LFunctionValue;", Treatment.bounded(captures));
        treatments.put("BorrowChecks.recordCaptures(LFunctionValue;)V", Treatment.bounded(captures));

        var subscriptions = "entries / 16, the copy-on-write array, before copying";
        treatments.put("EventSubscriber.subscribe(LFunctionValue;)LSubscription;", Treatment.charged(subscriptions));
        treatments.put("Subscription.cancel()V", Treatment.charged(subscriptions));
        treatments.put(
                "EventRegistry.snapshot()[LSubscription;",
                Treatment.bounded("amortised growth of the dispatch records, whose depth the call depth bounds"));
        var perModule = "amortised growth of the per-module tables of shares and trap counts, by module index: at"
                + " most once per module the host installed (milestone 8 design ED1)";
        treatments.put("EventRegistry.activeValue([LSubscription;I)LFunctionValue;", Treatment.bounded(perModule));
        treatments.put(
                "EventRegistry.trapped(Lbe/imgn/script/ScriptTrap;ILbe/imgn/script/ScriptTrap;)"
                        + "Lbe/imgn/script/ScriptTrap;",
                Treatment.bounded(perModule));
        treatments.put(
                "EventRegistry.finish(Lbe/imgn/script/ScriptTrap;)V",
                Treatment.bounded("the live values of the entries, set again as a dispatch that blocked a module ends:"
                        + " in an unmetered VM only, once per dispatch that reached a module's eighth trap"));
        treatments.put(
                "CoroutineStarter.create(LFunctionSlot;IIII)LCoroutineFrame;",
                Treatment.bounded("the frame variables of the coroutine's function and the scalars of its result, as"
                        + " many as its source declares, and its handle"));
        treatments.put(
                "CoroutineFrame.join(ILCoroutineHandle;Z)Z",
                Treatment.bounded("amortised growth of the joined coroutine's waiters, purged of ended ones as they"
                        + " grow, and of the scheduler's list of waiters a tick sorts, charged by the tick (5.12)"));
        var resultScalars = "the scalars of the coroutine's result, as many as its source's result type has";
        for (var name : List.of("finishInt(I)V", "finishFloat(F)V", "finishLong(J)V", "finishReference(LObject;)V")) {
            treatments.put("CoroutineFrame." + name, Treatment.bounded(resultScalars));
        }
        for (var name : List.of(
                "takeResultInt()I", "takeResultFloat()F", "takeResultLong()J", "takeResultReference()LObject;")) {
            treatments.put("CoroutineFrame." + name, Treatment.bounded(resultScalars));
        }
        treatments.put("CoroutineFrame.endJoin()V", Treatment.bounded(resultScalars));
        treatments.put(
                "CoroutineHandle.cancel()V",
                Treatment.bounded(
                        "clears the frame variables of the coroutine's function, as many as its source declares"));
        treatments.put(
                "CoroutineStarter.start(LCoroutineFrame;)LCoroutineHandle;",
                Treatment.bounded("amortised growth of the scheduler's list of live coroutines (AL1)"));
        var journalled = "the journal's copy of the frame before its first change in a transaction (milestone 10"
                + " design 7.4): the frame variables of the coroutine's function, as many as its source declares";
        treatments.put("CoroutineFrame.suspendNext(I)I", Treatment.bounded(journalled));
        treatments.put("CoroutineFrame.suspendFor(IF)I", Treatment.bounded(journalled));
        treatments.put("CoroutineFrame.suspendTicks(IJ)I", Treatment.bounded(journalled));
        return treatments;
    }

    /// Every member generated code calls, once, as CompilerRuntime lists them: those of every compile, of a
    /// metered compile, and of the event bridge; a metered twin is checked through the member it stands for.
    private static List<RuntimeMember> allMembers() {
        var members = Stream.of(
                        CompilerRuntime.members(), CompilerRuntime.meterMembers(), CompilerRuntime.eventBridgeMembers())
                .flatMap(List::stream)
                .filter(member -> member.kind() != MemberKind.BOOTSTRAP_METHOD)
                .distinct()
                .toList();
        var twins = new HashSet<RuntimeMember>();
        for (var member : members) {
            var twin = CompilerRuntime.meteredTwin(member);
            if (!twin.equals(member)) {
                twins.add(twin);
            }
        }
        return members.stream().filter(member -> !twins.contains(member)).toList();
    }

    @Test
    void everyProportionalMemberIsChargedOrBounded() {
        var untreated = new ArrayList<String>();
        for (var member : allMembers()) {
            var witness = proportionalWork(member);
            if (witness != null && !TREATMENTS.containsKey(keyOf(member))) {
                untreated.add(keyOf(member) + " (" + witness + ")");
            }
        }

        assertThat(untreated)
                .as("members whose work grows with data that the table of design 4.3 does not treat")
                .isEmpty();
    }

    @Test
    void everyChargedMemberReachesAChargeInAMeteredCompile() {
        var uncharged = new ArrayList<String>();
        for (var member : allMembers()) {
            var treatment = TREATMENTS.get(keyOf(member));
            if (treatment != null
                    && treatment.charged()
                    && walk(CompilerRuntime.meteredTwin(member), RuntimeChargeAuditTest::isCharge) == null) {
                uncharged.add(keyOf(member));
            }
        }

        assertThat(uncharged)
                .as("charged members whose metered code charges nothing")
                .isEmpty();
    }

    @Test
    void theTableNamesOnlyProportionalMembers() {
        var proportional = new HashSet<String>();
        for (var member : allMembers()) {
            if (proportionalWork(member) != null) {
                proportional.add(keyOf(member));
            }
        }

        assertThat(proportional).containsAll(TREATMENTS.keySet());
    }

    /// Returns the key of `member` in [#TREATMENTS]: its class's simple name, its name and its descriptor, whose
    /// support and `java.lang` classes are named without their package.
    private static String keyOf(RuntimeMember member) {
        var descriptor = member.type()
                .descriptorString()
                .replace("L" + SUPPORT_PACKAGE.replace('.', '/') + "/", "L")
                .replace("Ljava/lang/", "L");
        return member.owner().displayName() + "." + member.name() + descriptor;
    }

    /// Returns where the work of `member` grows with data, or `null` if it does not.
    private @Nullable String proportionalWork(RuntimeMember member) {
        return walk(member, this::growsWithData);
    }

    /// Returns the first element of the code of `member`, or of a support method it reaches, for which `test`
    /// holds, as its method and its position, or `null` if there is none; a JDK method stands for itself. The walk
    /// does not enter the other support members, which are judged on their own: a member is charged by its own
    /// code, not by a copy another member it calls makes.
    private @Nullable String walk(RuntimeMember member, ElementTest test) {
        var start = Method.of(member);
        var seen = new HashSet<Method>(MEMBER_METHODS);
        seen.remove(start);
        var pending = new ArrayDeque<Method>();
        pending.push(start);
        while (!pending.isEmpty()) {
            var method = pending.pop();
            if (!seen.add(method)) {
                continue;
            }
            if (!isSupport(method.owner())) {
                if (test.holds(method, null, List.of(), -1)) {
                    return method.toString();
                }
                continue;
            }
            for (var code : codesOf(method)) {
                var elements = code.elementList();
                for (var index = 0; index < elements.size(); index++) {
                    if (onThrowPath(elements, index)) {
                        continue;
                    }
                    if (test.holds(method, elements.get(index), elements, index)) {
                        return method + " at " + index + ": " + elements.get(index);
                    }
                    if (elements.get(index) instanceof InvokeInstruction invoke
                            && !invoke.owner().asSymbol().equals(METER)) {
                        pending.push(new Method(
                                invoke.owner().asSymbol().descriptorString(),
                                invoke.name().stringValue(),
                                invoke.typeSymbol().descriptorString()));
                    }
                }
            }
        }
        return null;
    }

    /// Returns whether `element`, at `index` of `elements`, makes the work of `method` grow with data; for a JDK
    /// method, `element` is `null` and the method itself is judged.
    private boolean growsWithData(Method method, @Nullable CodeElement element, List<CodeElement> elements, int index) {
        if (element == null) {
            var internalName = method.owner().substring(1, method.owner().length() - 1);
            return PROPORTIONAL_JDK_METHODS.getOrDefault(internalName, Set.of()).contains(method.name());
        }
        return switch (element) {
            case BranchInstruction branch -> isBackward(branch, elements, index);
            case NewPrimitiveArrayInstruction _, NewReferenceArrayInstruction _ -> !pushesConstant(elements, index - 1);
            case NewMultiArrayInstruction _ -> true;
            default -> false;
        };
    }

    private static boolean isCharge(Method method, @Nullable CodeElement element, List<CodeElement> elements, int at) {
        return element instanceof InvokeInstruction invoke
                && invoke.owner().asSymbol().equals(METER)
                && CHARGES.contains(invoke.name().stringValue());
    }

    /// Returns whether the element at `index` is on a path that throws: the trap path, which builds and throws a
    /// trap and is charged as ED4 says, or a failed internal check. Its block, up to the next branch, return or
    /// label, ends in `athrow`.
    private static boolean onThrowPath(List<CodeElement> elements, int index) {
        for (var at = index; at < elements.size(); at++) {
            var element = elements.get(at);
            if (element instanceof LabelTarget && at > index) {
                return false;
            }
            if (element instanceof Instruction instruction) {
                if (instruction.opcode() == Opcode.ATHROW) {
                    return true;
                }
                if (instruction instanceof BranchInstruction
                        || instruction instanceof ReturnInstruction
                        || instruction instanceof LookupSwitchInstruction
                        || instruction instanceof TableSwitchInstruction) {
                    return false;
                }
            }
        }
        return false;
    }

    private static boolean isBackward(BranchInstruction branch, List<CodeElement> elements, int index) {
        for (var at = 0; at < index; at++) {
            if (elements.get(at) instanceof LabelTarget target && target.label().equals(branch.target())) {
                return true;
            }
        }
        return false;
    }

    private static boolean pushesConstant(List<CodeElement> elements, int index) {
        for (var at = index; at >= 0; at--) {
            if (elements.get(at) instanceof Instruction instruction) {
                return instruction instanceof ConstantInstruction
                        || instruction.opcode() == Opcode.BIPUSH
                        || instruction.opcode() == Opcode.SIPUSH;
            }
        }
        return false;
    }

    /// Returns the code of `method`: its own if its class declares it with code, else, for an abstract method, the
    /// implementation each support class of [CompilerRuntime#operandClasses()] that extends the owner declares or
    /// inherits below it; and the owner's superclasses' if none of these does.
    private List<CodeModel> codesOf(Method method) {
        var own = declared(method.owner(), method);
        if (own != null && own.code().isPresent()) {
            return List.of(own.code().orElseThrow());
        }
        var codes = new ArrayList<CodeModel>();
        for (var type : CompilerRuntime.operandClasses()) {
            var descriptor = type.describeConstable().orElseThrow().descriptorString();
            if (isSupport(descriptor) && isSubclass(type, method.owner())) {
                implementationBelow(type, method).ifPresent(codes::add);
            }
        }
        var superclass = superclassOf(method.owner());
        if (codes.isEmpty() && own == null && superclass != null && isSupport(superclass)) {
            return codesOf(new Method(superclass, method.name(), method.descriptor()));
        }
        return List.copyOf(codes);
    }

    /// Returns the code of the implementation of `method` that `type` declares or inherits from a class below the
    /// method's owner.
    private Optional<CodeModel> implementationBelow(Class<?> type, Method method) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            var descriptor = at.describeConstable().orElseThrow().descriptorString();
            if (descriptor.equals(method.owner())) {
                break;
            }
            var implementation = declared(descriptor, method);
            if (implementation != null) {
                return implementation.code();
            }
        }
        return Optional.empty();
    }

    private static boolean isSubclass(Class<?> type, String ownerDescriptor) {
        for (Class<?> at = type; at != null; at = at.getSuperclass()) {
            if (at.describeConstable().orElseThrow().descriptorString().equals(ownerDescriptor)) {
                return at != type;
            }
        }
        return false;
    }

    private @Nullable MethodModel declared(String owner, Method method) {
        var model = modelOf(owner);
        if (model == null) {
            return null;
        }
        for (var candidate : model.methods()) {
            if (candidate.methodName().equalsString(method.name())
                    && candidate.methodType().equalsString(method.descriptor())) {
                return candidate;
            }
        }
        return null;
    }

    private @Nullable String superclassOf(String owner) {
        var model = modelOf(owner);
        return model == null
                ? null
                : model.superclass()
                        .map(entry -> entry.asSymbol().descriptorString())
                        .orElse(null);
    }

    private @Nullable ClassModel modelOf(String owner) {
        return models.computeIfAbsent(owner, RuntimeChargeAuditTest::readModel);
    }

    private static @Nullable ClassModel readModel(String owner) {
        var binaryName = owner.substring(1, owner.length() - 1).replace('/', '.');
        Class<?> type;
        try {
            type = Class.forName(binaryName, false, RuntimeChargeAuditTest.class.getClassLoader());
        } catch (ClassNotFoundException missing) {
            return null;
        }
        var resource = binaryName.substring(binaryName.lastIndexOf('.') + 1) + ".class";
        try (var input = Objects.requireNonNull(type.getResourceAsStream(resource), resource)) {
            return ClassFile.of().parse(input.readAllBytes());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    private static boolean isSupport(String descriptor) {
        return descriptor.startsWith("L" + SUPPORT_PACKAGE.replace('.', '/') + "/");
    }

    /// A method by its class's descriptor, its name and its descriptor.
    private record Method(String owner, String name, String descriptor) {

        static Method of(RuntimeMember member) {
            return new Method(
                    member.owner().descriptorString(),
                    member.name(),
                    member.type().descriptorString());
        }
    }

    /// A test of one element of a method's code.
    @FunctionalInterface
    private interface ElementTest {
        boolean holds(Method method, @Nullable CodeElement element, List<CodeElement> elements, int index);
    }

    /// How design 4.3 treats a proportional member: charged before its work, by its metered twin or itself, or
    /// needing no charge of its own for `reason`.
    private record Treatment(boolean charged, String reason) {

        static Treatment charged(String reason) {
            return new Treatment(true, reason);
        }

        static Treatment bounded(String reason) {
            return new Treatment(false, reason);
        }
    }
}
