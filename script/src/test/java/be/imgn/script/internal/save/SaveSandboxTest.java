package be.imgn.script.internal.save;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.SavedVm;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.AccessFlag;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/// A save names classes, enum constants and functions, and reading one must never turn a name into a class or a
/// member (milestone 7 design 16.5, R2-S1): the class files of the save packages call no method that loads,
/// defines or finds a class or member by name. The two exceptions are [CodecTable]'s handles on
/// `ValueCodec.write` and `Callable.call`, found by constant names when the class initialises, never from a save.
class SaveSandboxTest {

    /// The packages scanned, as paths under the class-file root; a package not built yet is skipped.
    private static final List<String> PACKAGES =
            List.of("be/imgn/script/internal/save", "be/imgn/script/internal/save/evolution");

    /// The methods no class of a save package may call, as `owner.name`.
    private static final Set<String> FORBIDDEN = Set.of(
            "java/lang/Class.forName",
            "java/lang/Class.getMethod",
            "java/lang/Class.getDeclaredMethod",
            "java/lang/Class.getField",
            "java/lang/Class.getDeclaredField",
            "java/lang/Class.getConstructor",
            "java/lang/Class.getDeclaredConstructor",
            "java/lang/ClassLoader.loadClass",
            "java/lang/ClassLoader.defineClass",
            "java/lang/ClassLoader.findClass",
            "java/lang/Enum.valueOf",
            "java/lang/invoke/MethodHandles$Lookup.findClass",
            "java/lang/invoke/MethodHandles$Lookup.defineClass",
            "java/lang/invoke/MethodHandles$Lookup.defineHiddenClass",
            "java/lang/invoke/MethodHandles$Lookup.findVirtual",
            "java/lang/invoke/MethodHandles$Lookup.findStatic",
            "java/lang/invoke/MethodHandles$Lookup.findSpecial",
            "java/lang/invoke/MethodHandles$Lookup.findConstructor",
            "java/lang/invoke/MethodHandles$Lookup.findGetter",
            "java/lang/invoke/MethodHandles$Lookup.findStaticGetter",
            "java/lang/invoke/MethodHandles$Lookup.findVarHandle",
            "java/lang/reflect/Method.invoke");

    private static final String VALUE_OF = "valueOf";

    /// The calls allowed, as `class.method -> owner.name`.
    private static final Set<String> ALLOWED = Set.of(
            "be/imgn/script/internal/save/CodecTable.guardedWrite"
                    + " -> java/lang/invoke/MethodHandles$Lookup.findVirtual",
            "be/imgn/script/internal/save/CodecTable.guardedCall"
                    + " -> java/lang/invoke/MethodHandles$Lookup.findVirtual");

    @Test
    void noClassOfTheSavePackagesFindsAClassOrMemberByName() throws IOException, URISyntaxException {
        var root = rootOf(SavedVm.class);
        var violations = new ArrayList<String>();
        var allowed = new ArrayList<String>();
        for (var name : PACKAGES) {
            var directory = root.resolve(name);
            if (Files.isDirectory(directory)) {
                scan(directory, violations, allowed);
            }
        }

        assertThat(violations).isEmpty();
        assertThat(allowed).containsExactlyInAnyOrderElementsOf(ALLOWED);
    }

    /// The scan sees what it looks for: this package's allocation meter, a test class, finds a class by name,
    /// and this test finds an enum constant by name.
    @Test
    void theScanFindsACallByName() throws IOException, URISyntaxException {
        assertThat(constantNamed("SECONDS")).isEqualTo(TimeUnit.SECONDS);
        var violations = new ArrayList<String>();
        var root = rootOf(AllocationMeter.class);

        scan(root.resolve("be/imgn/script/internal/save"), violations, new ArrayList<>());

        assertThat(violations)
                .contains(
                        "be/imgn/script/internal/save/AllocationMeter.counter -> java/lang/Class.forName",
                        "be/imgn/script/internal/save/AllocationMeter.counter -> java/lang/Class.getMethod",
                        "be/imgn/script/internal/save/SaveSandboxTest.constantNamed"
                                + " -> java/util/concurrent/TimeUnit.valueOf");
    }

    private static TimeUnit constantNamed(String name) {
        return TimeUnit.valueOf(name);
    }

    private static Path rootOf(Class<?> type) throws URISyntaxException {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    /// Adds to `violations` each forbidden call of the class files directly in `directory`, and to `allowed` each
    /// allowed one. An enum's own `valueOf(String)`, which the compiler writes, is no call; a call of any
    /// `valueOf(String)` returning its owner, the shape of an enum's, is forbidden.
    private static void scan(Path directory, List<String> violations, List<String> allowed) throws IOException {
        List<Path> files;
        try (var listing = Files.list(directory)) {
            files = listing.filter(path -> path.toString().endsWith(".class")).toList();
        }
        for (var file : files) {
            var model = ClassFile.of().parse(Files.readAllBytes(file));
            var className = model.thisClass().asInternalName();
            for (var method : model.methods()) {
                var code = method.code();
                if (code.isEmpty() || isEnumValueOf(model.flags().has(AccessFlag.ENUM), className, method)) {
                    continue;
                }
                for (var element : code.get()) {
                    if (element instanceof InvokeInstruction invoke) {
                        var owner = invoke.owner().asInternalName();
                        var target = owner + "." + invoke.name().stringValue();
                        var byName = invoke.name().equalsString(VALUE_OF)
                                && invoke.type().equalsString("(Ljava/lang/String;)L" + owner + ";");
                        if (FORBIDDEN.contains(target) || byName) {
                            var call = className + "." + method.methodName().stringValue() + " -> " + target;
                            (ALLOWED.contains(call) ? allowed : violations).add(call);
                        }
                    }
                }
            }
        }
    }

    private static boolean isEnumValueOf(boolean isEnum, String className, MethodModel method) {
        return isEnum
                && method.methodName().equalsString(VALUE_OF)
                && method.methodType().equalsString("(Ljava/lang/String;)L" + className + ";");
    }
}
