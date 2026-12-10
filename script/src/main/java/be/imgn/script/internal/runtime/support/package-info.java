/// The language's runtime library: the only code that generated script classes call, besides `String` methods.
///
/// Every member generated code may reference is listed in `CompilerRuntime`'s allowlist
/// (`docs/design/05-04-compiler-runtime-allowlist.md` 5.4). This package is not exported; the engine exports it, at
/// run time, to each script class loader's unnamed module only. No test class may live in this package, so that the
/// tests never open it more widely than a host would.
@NullMarked
package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.NullMarked;
