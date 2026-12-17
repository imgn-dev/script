/// Script values as the host receives and passes them: the forms that copy a value of a script type out of its
/// scalars into Java objects (boxed primitives, strings, records, Java enums or variant names, `Optional`s or
/// nullable references, fresh arrays, unmodifiable lists and maps), and back into scalars, new storages
/// included. They serve the host's reads of module values and its calls of exported functions whose types the
/// typed paths of design 5.5 and 5.16 do not cover, and the collections host functions take.
@NullMarked
package be.imgn.script.internal.host;

import org.jspecify.annotations.NullMarked;
