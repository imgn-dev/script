package be.imgn.script.internal.semantics;

import org.jspecify.annotations.Nullable;

/// A member of arrays and lists (milestone 5 design 1.3) that scripts can use in this milestone; the others are
/// reported as unknown (E0230) until the plan's later steps add them.
public enum CollectionMember {
    /// `c.length`: the number of elements, a property.
    LENGTH("length", true, false, false),
    /// `c.get(i)`: `Some` of element `i`, or `None` outside `0..length`.
    GET("get", false, false, false),
    /// `list.add(v)`: appends `v`.
    ADD("add", false, true, true),
    /// `list.removeLast()`: removes the last element and returns it in a `Some`, or `None` when empty.
    REMOVE_LAST("removeLast", false, true, true);

    private final String memberName;
    private final boolean property;
    private final boolean changing;
    private final boolean listOnly;

    CollectionMember(String memberName, boolean property, boolean changing, boolean listOnly) {
        this.memberName = memberName;
        this.property = property;
        this.changing = changing;
        this.listOnly = listOnly;
    }

    /// Returns the member named `name` of a collection of type `type`, or `null` if it has none.
    public static @Nullable CollectionMember lookup(CollectionType type, String name) {
        for (var member : values()) {
            if (member.memberName.equals(name) && (!member.listOnly || type instanceof ListType)) {
                return member;
            }
        }
        return null;
    }

    /// Returns the member's name in scripts.
    public String memberName() {
        return memberName;
    }

    /// Returns whether the member is used without parentheses.
    public boolean property() {
        return property;
    }

    /// Returns whether the member changes its collection, which must then be a place (design 1.4).
    public boolean changing() {
        return changing;
    }
}
