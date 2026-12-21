package be.imgn.script.internal.codegen;

import static java.lang.constant.ConstantDescs.CD_MethodHandle;
import static java.lang.constant.ConstantDescs.CD_void;

import be.imgn.script.internal.runtime.CompilerRuntime;
import be.imgn.script.internal.runtime.ScriptStacks;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.TypeKind;
import java.lang.classfile.constantpool.ConstantDynamicEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.constant.ClassDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/// The call sites of the class being generated, and what links them ahead of their first run
/// (`docs/design/05-20-allocation-and-preparation.md` 5.20.4).
///
/// The JVM links an `invokedynamic` at its first execution, each instruction on its own, and allocates as it does,
/// so nothing but running the instruction links it. Each call site of a generated class therefore stands in a
/// private static method of its own, `$site$<n>`, whose body passes its arguments to the one `invokedynamic`, and
/// every instruction of the same call site calls that method instead; the JIT inlines it. The public static method
/// `$link` then reaches, without running any script or host code, everything the class's code links as it first
/// runs: it calls each site method with default arguments, which links its `invokedynamic` while the runtime points
/// the call site at an empty handle (`ScriptClassLoader.link`), loads each dynamic constant, which resolves it, and
/// calls an empty handle through each `invokeExact` of the class, which links the call. The runtime resolves the
/// class and string constants itself. A large `$link` is split into parts, `$link$1` and on, which it calls.
public final class LinkSites {

    /// The bootstrap of the empty handle `$link` calls through an `invokeExact` of the class.
    private static final DirectMethodHandleDesc EMPTY_HANDLE_BOOTSTRAP = MethodHandleDesc.ofMethod(
            DirectMethodHandleDesc.Kind.STATIC,
            CompilerRuntime.LINKAGE_EMPTY_HANDLE.owner(),
            CompilerRuntime.LINKAGE_EMPTY_HANDLE.name(),
            CompilerRuntime.LINKAGE_EMPTY_HANDLE.type());

    private static final String EMPTY_HANDLE_NAME = "empty";

    private static final MethodTypeDesc LINK_TYPE = MethodTypeDesc.of(CD_void);

    /// The most bytes of code a part of `$link` takes, a margin below the JVM's 65,535.
    private static final int PART_BYTES = 60_000;

    /// The bytes of a step of `$link` besides its default arguments: a load or a call (at most five bytes for an
    /// `invokevirtual` after an `ldc_w`), and the `pop` or `pop2` of its result.
    private static final int STEP_BYTES = 8;

    private static final ScopedValue<LinkSites> CURRENT = ScopedValue.newInstance();

    private final ClassDesc owner;

    /// The site method of each call site, by the call site.
    private final Map<DynamicCallSiteDesc, String> sites = new LinkedHashMap<>();

    private LinkSites(ClassDesc owner) {
        this.owner = owner;
    }

    /// Builds the class `owner` with `classBody` through `classFile`: the call sites `classBody` emits through
    /// [#invoke(CodeBuilder, DynamicCallSiteDesc)] go to site methods, which follow, and `$link` last.
    static byte[] build(ClassFile classFile, ClassDesc owner, Consumer<ClassBuilder> classBody) {
        return classFile.build(owner, classBuilder -> {
            var linkSites = new LinkSites(owner);
            ScopedValue.where(CURRENT, linkSites).run(() -> classBody.accept(classBuilder));
            linkSites.emitSites(classBuilder);
            linkSites.emitLink(classBuilder);
        });
    }

    /// Emits the call of the call site `site`, with its arguments on the stack: the call of its site method in the
    /// class being built.
    ///
    /// @throws java.util.NoSuchElementException if no class is being built through [#build]
    static void invoke(CodeBuilder code, DynamicCallSiteDesc site) {
        var linkSites = CURRENT.get();
        var method = linkSites.sites.get(site);
        if (method == null) {
            method = ScriptStacks.SITE_METHOD_PREFIX + (linkSites.sites.size() + 1);
            linkSites.sites.put(site, method);
        }
        code.invokestatic(linkSites.owner, method, site.invocationType());
    }

    /// Pushes the default value of each parameter of `type`, from its parameter `first` on.
    public static void pushDefaults(CodeBuilder code, MethodTypeDesc type, int first) {
        for (var index = first; index < type.parameterCount(); index++) {
            pushDefault(code, TypeKind.from(type.parameterType(index)));
        }
    }

    /// Pushes the default value of `kind`: zero, `false` or `null`.
    public static void pushDefault(CodeBuilder code, TypeKind kind) {
        switch (kind) {
            case FLOAT -> code.fconst_0();
            case LONG -> code.lconst_0();
            case DOUBLE -> code.dconst_0();
            case REFERENCE -> code.aconst_null();
            default -> code.iconst_0();
        }
    }

    /// Discards a value of the type `type`, if it is not `void`.
    public static void pop(CodeBuilder code, ClassDesc type) {
        var slots = TypeKind.from(type).slotSize();
        if (slots == 1) {
            code.pop();
        } else if (slots == 2) {
            code.pop2();
        }
    }

    private void emitSites(ClassBuilder classBuilder) {
        for (var site : sites.entrySet()) {
            var type = site.getKey().invocationType();
            classBuilder.withMethodBody(site.getValue(), type, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC, code -> {
                var slot = 0;
                for (var parameter : type.parameterList()) {
                    var kind = TypeKind.from(parameter);
                    code.loadLocal(kind, slot);
                    slot += kind.slotSize();
                }
                code.invokedynamic(site.getKey());
                code.return_(TypeKind.from(type.returnType()));
            });
        }
    }

    /// Emits `$link`, and its parts if it is large, from the dynamic constants and `invokeExact` calls the class's
    /// pool holds once every other method is emitted, and the site methods.
    private void emitLink(ClassBuilder classBuilder) {
        var pool = classBuilder.constantPool();
        var entries = new ArrayList<PoolEntry>();
        for (var index = 1;
                index < pool.size();
                index += pool.entryByIndex(index).width()) {
            entries.add(pool.entryByIndex(index));
        }
        var steps = new ArrayList<Step>();
        for (var entry : entries) {
            if (entry instanceof ConstantDynamicEntry constant) {
                steps.add(new Step(STEP_BYTES, code -> {
                    code.ldc(constant);
                    pop(code, constant.typeSymbol());
                }));
            } else if (entry instanceof MethodRefEntry method
                    && method.owner().asSymbol().equals(CD_MethodHandle)
                    && method.name().equalsString(CompilerRuntime.INVOKE_EXACT)) {
                var type = method.typeSymbol();
                steps.add(new Step(STEP_BYTES + type.parameterCount(), code -> {
                    code.ldc(DynamicConstantDesc.ofNamed(
                            EMPTY_HANDLE_BOOTSTRAP, EMPTY_HANDLE_NAME, CD_MethodHandle, type.descriptorString()));
                    pushDefaults(code, type, 0);
                    code.invokevirtual(CD_MethodHandle, CompilerRuntime.INVOKE_EXACT, type);
                    pop(code, type.returnType());
                }));
            }
        }
        for (var site : sites.entrySet()) {
            var type = site.getKey().invocationType();
            steps.add(new Step(STEP_BYTES + type.parameterCount(), code -> {
                pushDefaults(code, type, 0);
                code.invokestatic(owner, site.getValue(), type);
                pop(code, type.returnType());
            }));
        }
        var parts = partsOf(steps);
        if (parts.size() == 1) {
            emitLinkMethod(classBuilder, ScriptStacks.LINK_METHOD_NAME, parts.getFirst());
            return;
        }
        var partNames = new ArrayList<String>();
        for (var part : parts) {
            var name = ScriptStacks.LINK_METHOD_NAME + "$" + (partNames.size() + 1);
            partNames.add(name);
            emitLinkMethod(classBuilder, name, part);
        }
        classBuilder.withMethodBody(
                ScriptStacks.LINK_METHOD_NAME, LINK_TYPE, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
                    partNames.forEach(name -> code.invokestatic(owner, name, LINK_TYPE));
                    code.return_();
                });
    }

    private static void emitLinkMethod(ClassBuilder classBuilder, String name, List<Step> steps) {
        classBuilder.withMethodBody(name, LINK_TYPE, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> {
            steps.forEach(step -> step.emit().accept(code));
            code.return_();
        });
    }

    /// Splits `steps` into parts of at most [#PART_BYTES] bytes of code each; one empty part if there is none.
    private static List<List<Step>> partsOf(List<Step> steps) {
        var parts = new ArrayList<List<Step>>();
        var part = new ArrayList<Step>();
        var bytes = 0;
        for (var step : steps) {
            if (bytes + step.bytes() > PART_BYTES) {
                parts.add(part);
                part = new ArrayList<>();
                bytes = 0;
            }
            part.add(step);
            bytes += step.bytes();
        }
        parts.add(part);
        return parts;
    }

    /// A step of `$link`: what it emits, at most `bytes` bytes of code.
    private record Step(int bytes, Consumer<CodeBuilder> emit) {}
}
