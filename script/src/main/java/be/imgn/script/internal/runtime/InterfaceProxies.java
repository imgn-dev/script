package be.imgn.script.internal.runtime;

import be.imgn.script.internal.java.HostLookups;
import java.lang.classfile.ClassFile;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleProxies;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// Makes the instances of interfaces over method handles (design 5.15): [MethodHandleProxies] for a public host
/// interface ([HostInterfaces#isPublic(Class)]) and for the engine's own, and for an interface opened through a
/// lookup, which [MethodHandleProxies] refuses, an instance of a hidden class the engine defines with that lookup, in
/// the lookup class's package.
///
/// The hidden class implements the interface. Its constructor takes the target handle and keeps it in a final
/// field per abstract method of the interface (each name and type once, so a covariant redeclaration too), adapted
/// to the method's type; each method calls its field's handle with `invokeExact`, as a proxy of
/// [MethodHandleProxies] does. `equals`, `hashCode` and `toString` are those of [Object]. One class is defined per
/// interface, when its first instance is made, and its constructor is called through a proxy of [Factory].
public final class InterfaceProxies {

    private static final ClassDesc METHOD_HANDLE = ConstantDescs.CD_MethodHandle;

    private static final MethodTypeDesc AS_TYPE = MethodTypeDesc.of(METHOD_HANDLE, ConstantDescs.CD_MethodType);

    private static final ClassValue<Factory> FACTORIES = new ClassValue<>() {
        @Override
        protected Factory computeValue(Class<?> functionalInterface) {
            return define(functionalInterface);
        }
    };

    private InterfaceProxies() {}

    /// Returns an instance of the host interface `functionalInterface` whose abstract methods call `target`, a handle
    /// of the type of its method or one it can be adapted to.
    public static <F> F of(Class<F> functionalInterface, MethodHandle target) {
        if (HostInterfaces.isPublic(functionalInterface) || HostLookups.lookupOf(functionalInterface) == null) {
            return MethodHandleProxies.asInterfaceInstance(functionalInterface, target);
        }
        return functionalInterface.cast(FACTORIES.get(functionalInterface).make(target));
    }

    /// Defines the hidden class of the proxies of `functionalInterface` with the lookup that opened it, and returns
    /// the factory of its instances.
    private static Factory define(Class<?> functionalInterface) {
        var lookup = Objects.requireNonNull(
                HostLookups.lookupOf(functionalInterface),
                () -> "no lookup opened " + functionalInterface.getName() + " to scripts");
        var methods = abstractMethodsOf(functionalInterface);
        var packageName = lookup.lookupClass().getPackageName();
        var proxyClass = ClassDesc.of(packageName.isEmpty() ? "ScriptProxy" : packageName + ".ScriptProxy");
        var bytes = ClassFile.of().build(proxyClass, classBuilder -> {
            classBuilder
                    .withVersion(ClassFile.JAVA_25_VERSION, 0)
                    .withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SUPER | ClassFile.ACC_SYNTHETIC)
                    .withInterfaceSymbols(
                            functionalInterface.describeConstable().orElseThrow());
            for (var index = 0; index < methods.size(); index++) {
                classBuilder.withField(fieldName(index), METHOD_HANDLE, ClassFile.ACC_PRIVATE | ClassFile.ACC_FINAL);
            }
            var constructorType = MethodTypeDesc.of(ConstantDescs.CD_void, METHOD_HANDLE);
            classBuilder.withMethodBody(ConstantDescs.INIT_NAME, constructorType, ClassFile.ACC_PUBLIC, code -> {
                code.aload(0).invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void);
                for (var index = 0; index < methods.size(); index++) {
                    code.aload(0).aload(1).ldc(typeOf(methods.get(index)));
                    code.invokevirtual(METHOD_HANDLE, "asType", AS_TYPE);
                    code.putfield(proxyClass, fieldName(index), METHOD_HANDLE);
                }
                code.return_();
            });
            for (var index = 0; index < methods.size(); index++) {
                var type = typeOf(methods.get(index));
                var field = fieldName(index);
                classBuilder.withMethodBody(methods.get(index).getName(), type, ClassFile.ACC_PUBLIC, code -> {
                    code.aload(0).getfield(proxyClass, field, METHOD_HANDLE);
                    for (var parameter = 0; parameter < type.parameterCount(); parameter++) {
                        code.loadLocal(TypeKind.from(type.parameterType(parameter)), code.parameterSlot(parameter));
                    }
                    code.invokevirtual(METHOD_HANDLE, "invokeExact", type);
                    code.return_(TypeKind.from(type.returnType()));
                });
            }
        });
        try {
            var hidden = lookup.defineHiddenClass(bytes, true);
            var constructor =
                    hidden.findConstructor(hidden.lookupClass(), MethodType.methodType(void.class, MethodHandle.class));
            return MethodHandleProxies.asInterfaceInstance(Factory.class, constructor);
        } catch (IllegalAccessException | NoSuchMethodException exception) {
            throw new IllegalStateException("cannot define the proxies of " + functionalInterface.getName(), exception);
        }
    }

    /// Returns the abstract methods of `functionalInterface` named as its method, each type once.
    private static List<Method> abstractMethodsOf(Class<?> functionalInterface) {
        var name =
                HostInterfaces.abstractMethodsOf(functionalInterface).getFirst().getName();
        var methods = new ArrayList<Method>();
        for (var method : functionalInterface.getMethods()) {
            var isNew = Modifier.isAbstract(method.getModifiers())
                    && method.getName().equals(name)
                    && methods.stream().noneMatch(other -> typeOf(other).equals(typeOf(method)));
            if (isNew) {
                methods.add(method);
            }
        }
        return methods;
    }

    private static MethodTypeDesc typeOf(Method method) {
        return MethodType.methodType(method.getReturnType(), method.getParameterTypes())
                .describeConstable()
                .orElseThrow();
    }

    private static String fieldName(int index) {
        return "target" + index;
    }

    /// Makes an instance of the hidden class of an interface's proxies over a target handle: a proxy of the class's
    /// constructor.
    @FunctionalInterface
    public interface Factory {

        /// Returns a new proxy whose methods call `target`.
        Object make(MethodHandle target);
    }
}
