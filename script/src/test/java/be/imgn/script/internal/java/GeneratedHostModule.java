package be.imgn.script.internal.java;

import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.ModuleAttribute;
import java.lang.classfile.attribute.ModulePackagesAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.constant.ModuleDesc;
import java.lang.constant.PackageDesc;
import java.lang.module.ModuleFinder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/// A named module generated for the tests and defined in a module layer of its own, as a modular host's classes
/// would be: `generated.hosts`, annotated `@NullMarked`, which exports the package `generated.hosts.api` and not
/// the package `generated.hosts.internal`.
///
/// - `generated.hosts.api.Base`: a public class with a public constructor;
/// - `generated.hosts.internal.Hidden`: a public class extending `Base`, which script code cannot access, since
///   its package is not exported;
/// - `generated.hosts.api.Api`: a public class with the static methods `String name()`, `Hidden hidden()` and
///   `void accept(Hidden)`, and no constructor.
final class GeneratedHostModule {

    static final String MODULE = "generated.hosts";
    static final String API_PACKAGE = MODULE + ".api";
    static final String INTERNAL_PACKAGE = MODULE + ".internal";
    static final String API = API_PACKAGE + ".Api";
    static final String BASE = API_PACKAGE + ".Base";
    static final String HIDDEN = INTERNAL_PACKAGE + ".Hidden";

    private static final int PUBLIC_STATIC = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;

    private GeneratedHostModule() {}

    /// Writes the module to `directory`, defines it in a new layer and returns its class `Api`.
    static Class<?> define(Path directory) throws IOException, ClassNotFoundException {
        var classFile = ClassFile.of();
        Files.write(directory.resolve("module-info.class"), moduleInfo(classFile));
        write(directory, BASE, publicClass(classFile, BASE, ConstantDescs.CD_Object));
        write(directory, HIDDEN, publicClass(classFile, HIDDEN, ClassDesc.of(BASE)));
        write(directory, API, api(classFile));
        var boot = ModuleLayer.boot();
        var configuration = boot.configuration().resolve(ModuleFinder.of(directory), ModuleFinder.of(), Set.of(MODULE));
        var layer = boot.defineModulesWithOneLoader(configuration, ClassLoader.getSystemClassLoader());
        return Class.forName(API, false, layer.findLoader(MODULE));
    }

    private static byte[] moduleInfo(ClassFile classFile) {
        var nullMarked = Annotation.of(ClassDesc.of("org.jspecify.annotations.NullMarked"));
        return classFile.buildModule(
                ModuleAttribute.of(
                        ModuleDesc.of(MODULE),
                        module -> module.requires(ModuleDesc.of("java.base"), ClassFile.ACC_MANDATED, null)
                                .requires(ModuleDesc.of("org.jspecify"), 0, null)
                                .exports(PackageDesc.of(API_PACKAGE), 0)),
                module -> module.with(ModulePackagesAttribute.ofNames(
                                PackageDesc.of(API_PACKAGE), PackageDesc.of(INTERNAL_PACKAGE)))
                        .with(RuntimeVisibleAnnotationsAttribute.of(nullMarked)));
    }

    /// Returns a public class `name` extending `superclass`, with a public constructor without parameters.
    private static byte[] publicClass(ClassFile classFile, String name, ClassDesc superclass) {
        return classFile.build(
                ClassDesc.of(name),
                type -> type.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_SUPER)
                        .withSuperclass(superclass)
                        .withMethodBody(
                                ConstantDescs.INIT_NAME,
                                ConstantDescs.MTD_void,
                                ClassFile.ACC_PUBLIC,
                                code -> code.aload(0)
                                        .invokespecial(superclass, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                                        .return_()));
    }

    private static byte[] api(ClassFile classFile) {
        var hidden = ClassDesc.of(HIDDEN);
        return classFile.build(
                ClassDesc.of(API),
                type -> type.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                        .withSuperclass(ConstantDescs.CD_Object)
                        .withMethodBody(
                                "name",
                                MethodTypeDesc.of(ConstantDescs.CD_String),
                                PUBLIC_STATIC,
                                code -> code.ldc("api").areturn())
                        .withMethodBody(
                                "hidden",
                                MethodTypeDesc.of(hidden),
                                PUBLIC_STATIC,
                                code -> code.aconst_null().areturn())
                        .withMethodBody(
                                "accept",
                                MethodTypeDesc.of(ConstantDescs.CD_void, hidden),
                                PUBLIC_STATIC,
                                code -> code.return_()));
    }

    private static void write(Path directory, String className, byte[] bytes) throws IOException {
        var file = directory.resolve(className.replace('.', '/') + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, bytes);
    }
}
