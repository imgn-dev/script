package be.imgn.script.internal.runtime.support;

import org.jspecify.annotations.Nullable;

/// The storage of a module or global variable of a Java class type, a nullable type or an opaque type
/// (milestone 3 design 7.3), and of each reference scalar of a compound variable, a collection (milestone 5), a
/// function value or a `Subscription` (milestone 6) included: the VM creates one per variable or scalar, and
/// the generated code loads it as a linkage entry. It holds any object, so the code casts what [#get()] returns
/// to the scalar's class. It starts with `null`, which no script can observe for a variable of a non-null type,
/// since a declaration stores its initial value first.
public final class ReferenceCell {

    private @Nullable Object value;

    public @Nullable Object get() {
        return value;
    }

    public void set(@Nullable Object value) {
        this.value = value;
    }
}
