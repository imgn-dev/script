package be.imgn.script.internal.semantics;

import org.jspecify.annotations.Nullable;

/// A member of arrays, lists and maps (milestone 5 design 1.3), called on a value; `filled`, named through the types
/// `Array` and `List`, is bound apart ([BoundExpression.FilledCollection]).
public enum CollectionMember {
    /// `c.length`: the number of elements, or of a map's entries, a property.
    LENGTH("length", true, false, Receivers.ALL),
    /// `c.get(i)`: `Some` of element `i`, or `None` outside `0..length`; `map.get(key)`: `Some` of the key's value, or
    /// `None`.
    GET("get", false, false, Receivers.ALL),
    /// `map.contains(key)`: whether the key is present.
    CONTAINS("contains", false, false, Receivers.MAPS),
    /// `array.toList()`: a list of the same elements, which shares the array's storage.
    TO_LIST("toList", false, false, Receivers.ARRAYS),
    /// `list.toArray()`: an array of the same elements, which shares the list's storage.
    TO_ARRAY("toArray", false, false, Receivers.LISTS),
    /// `list.add(v)`: appends `v`.
    ADD("add", false, true, Receivers.LISTS),
    /// `list.insert(i, v)`: inserts `v` before element `i`, `0 <= i <= length`.
    INSERT("insert", false, true, Receivers.LISTS),
    /// `list.removeAt(i)`: removes element `i`, moving the later ones down, and returns it.
    REMOVE_AT("removeAt", false, true, Receivers.LISTS),
    /// `list.swapRemove(i)`: removes element `i`, moving the last one into its place, and returns it.
    SWAP_REMOVE("swapRemove", false, true, Receivers.LISTS),
    /// `list.removeLast()`: removes the last element and returns it in a `Some`, or `None` when empty.
    REMOVE_LAST("removeLast", false, true, Receivers.LISTS),
    /// `map.remove(key)`: removes the key's entry and returns its value in a `Some`, or `None` when absent.
    REMOVE("remove", false, true, Receivers.MAPS),
    /// `list.clear()`, `map.clear()`: removes every element or entry.
    CLEAR("clear", false, true, Receivers.LISTS_AND_MAPS),
    /// `list.removeWhere(f)`: removes the elements for which `f` is true, and returns how many (milestone 6
    /// design 4.1).
    REMOVE_WHERE("removeWhere", false, true, Receivers.LISTS),
    /// `c.sort()`: sorts elements of type `i32`, `f32` or `string` in ascending order.
    SORT("sort", false, true, Receivers.ARRAYS_AND_LISTS),
    /// `c.sortDescending()`: sorts elements of type `i32`, `f32` or `string` in descending order.
    SORT_DESCENDING("sortDescending", false, true, Receivers.ARRAYS_AND_LISTS),
    /// `c.sortBy(key)`: sorts stably by the key `key` gives each element, in ascending order.
    SORT_BY("sortBy", false, true, Receivers.ARRAYS_AND_LISTS),
    /// `c.sortByDescending(key)`: sorts stably by the key `key` gives each element, in descending order.
    SORT_BY_DESCENDING("sortByDescending", false, true, Receivers.ARRAYS_AND_LISTS),
    /// `c.indexWhere(f)`: `Some` of the index of the first element for which `f` is true, or `None`.
    INDEX_WHERE("indexWhere", false, false, Receivers.ARRAYS_AND_LISTS),
    /// `c.find(f)`: `Some` of the first element for which `f` is true, or `None`.
    FIND("find", false, false, Receivers.ARRAYS_AND_LISTS),
    /// `c.any(f)`: whether `f` is true for some element.
    ANY("any", false, false, Receivers.ARRAYS_AND_LISTS);

    private final String memberName;
    private final boolean property;
    private final boolean changing;
    private final Receivers receivers;

    CollectionMember(String memberName, boolean property, boolean changing, Receivers receivers) {
        this.memberName = memberName;
        this.property = property;
        this.changing = changing;
        this.receivers = receivers;
    }

    /// Returns the member named `name` of a collection of type `type`, or `null` if it has none.
    public static @Nullable CollectionMember lookup(CollectionType type, String name) {
        for (var member : values()) {
            if (member.memberName.equals(name) && member.receivers.accepts(type)) {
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

    /// Returns whether the member removes an element and returns it: `removeAt` or `swapRemove`.
    public boolean removesAtIndex() {
        return this == REMOVE_AT || this == SWAP_REMOVE;
    }

    /// Returns whether the member takes a function, which it calls for each element (milestone 6 design 4.1):
    /// `removeWhere`, `sortBy`, `sortByDescending` and the searches.
    public boolean takesFunction() {
        return this == REMOVE_WHERE || sortsByKey() || searches();
    }

    /// Returns whether the member is a search: `indexWhere`, `find` or `any`.
    public boolean searches() {
        return this == INDEX_WHERE || this == FIND || this == ANY;
    }

    /// Returns whether the member sorts its collection, changing the order of its elements but not their number.
    public boolean reorders() {
        return this == SORT || this == SORT_DESCENDING || sortsByKey();
    }

    /// Returns whether the member sorts by the keys a function gives: `sortBy` or `sortByDescending`.
    public boolean sortsByKey() {
        return this == SORT_BY || this == SORT_BY_DESCENDING;
    }

    /// Returns whether the member sorts in descending order.
    public boolean descending() {
        return this == SORT_DESCENDING || this == SORT_BY_DESCENDING;
    }

    /// The collections a member belongs to.
    private enum Receivers {
        ALL,
        ARRAYS,
        ARRAYS_AND_LISTS,
        LISTS,
        LISTS_AND_MAPS,
        MAPS;

        boolean accepts(CollectionType type) {
            return switch (this) {
                case ALL -> true;
                case ARRAYS -> type instanceof ArrayType;
                case ARRAYS_AND_LISTS -> !(type instanceof MapType);
                case LISTS -> type instanceof ListType;
                case LISTS_AND_MAPS -> !(type instanceof ArrayType);
                case MAPS -> type instanceof MapType;
            };
        }
    }
}
