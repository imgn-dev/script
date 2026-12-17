package be.imgn.script.internal.inspect;

import be.imgn.script.internal.runtime.support.Storage;
import be.imgn.script.internal.semantics.CollectionType;
import be.imgn.script.internal.semantics.StructType;
import be.imgn.script.internal.semantics.Type;
import org.jspecify.annotations.Nullable;

/// What a [ValueWalker] reports of a value, in the order a script would write it: a scalar, or a compound value
/// entered, its parts, then left. A struct reports each field after [#enterField(int, String)]; a sum type, an
/// `Option` or a `Result` its variant's fields the same way, positional fields named `0`, `1`...; an array or a list
/// each visited element after [#enterEntry(int)]; a map each visited entry's key after [#enterEntry(int)], then its
/// value after [#enterMapValue()].
public interface ValueVisitor {

    /// Returns how many compound values (structs, variants and collections) may enclose a value before the walker
    /// reports it as [#visitElided()] instead of entering it.
    int maxDepth();

    /// Returns whether the walker visits the entry `index` of the collection entered last, asked before each entry
    /// from the first: once it answers `false`, the walker leaves the collection's other entries out.
    boolean visitsEntry(int index);

    /// Returns whether the walker skips one more removed entry of the map entered last to reach its next live one,
    /// asked for each removed entry it skips, after [#visitsEntry(int)] for the entry it looks for: once it answers
    /// `false`, the walker leaves the map's other entries out. A map's removed entries are skipped one by one, so
    /// this bounds what a map whose entries were mostly removed costs a walk.
    boolean skipsRemovedEntry();

    /// Returns whether the visitor defers the collection of type `type` whose storage is `storage`, met as a part
    /// of the value walked: the walker then neither enters nor reports it, and the visitor walks it later, if it
    /// wants to, with [ValueWalker#walkCollection]. A visitor that defers every collection walks a value without
    /// recursion through its collections, and can walk a storage that several parts share once.
    boolean defersCollection(CollectionType type, Storage storage);

    /// Reports an `i32`.
    void visitInt(int value);

    /// Reports an `i64`.
    void visitLong(long value);

    /// Reports an `f32`.
    void visitFloat(float value);

    /// Reports a `bool`.
    void visitBool(boolean value);

    /// Reports the value of `()`.
    void visitUnit();

    /// Reports a value of one reference scalar of type `type`: a string, a Java object, a function value or a
    /// subscription, or `null`; also a collection whose storage is `null`, as a variable whose initialiser has not
    /// run holds.
    void visitReference(Type type, @Nullable Object value);

    /// Reports a compound value nested deeper than [#maxDepth()], which the walker does not enter.
    void visitElided();

    /// Enters a value of the struct `type`.
    void enterStruct(StructType type);

    /// Begins the field `name`, of position `index`, of the struct or variant entered last.
    void enterField(int index, String name);

    /// Leaves a value of the struct `type`.
    void exitStruct(StructType type);

    /// Enters a value of `type`, a sum type, an `Option` or a `Result`, whose variant has the tag `tag`.
    void enterVariant(Type type, int tag);

    /// Leaves a value of `type`, whose variant has the tag `tag`.
    void exitVariant(Type type, int tag);

    /// Enters a collection of type `type` that holds `length` entries.
    void enterCollection(CollectionType type, int length);

    /// Begins the entry `index` of the collection entered last: an element, or a map entry's key.
    void enterEntry(int index);

    /// Begins the value of the map entry begun last.
    void enterMapValue();

    /// Leaves a collection of type `type` that holds `length` entries, of which the walker visited `visited`.
    void exitCollection(CollectionType type, int length, int visited);
}
