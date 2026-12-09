package be.imgn.script.testsuite.fixtures;

import be.imgn.script.testsuite.ScriptField;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Members a script could use to get out of the sandbox (milestone 3 design 9.3), each bound as design 2.1 and 2.4
/// say: invisible, read-only, or with an opaque result. The adversarial scripts of `java/sandbox/` use them.
///
/// It is a generic container whose `add(E)` is not visible and whose `E` field is read-only (erasure would let a
/// script store any entity); it inherits a method from an undeclared superclass, [EscapeHatch], and one from an
/// undeclared interface, [EscapeRoute], neither visible.
///
/// @param <E> the type of the entities it holds
public class Escapes<E extends Entity> extends EscapeHatch implements EscapeRoute {

    /// The entity last added, `null` at first: a field of a type variable, read-only to scripts.
    @ScriptField
    public @Nullable E item;

    /// An object of the undeclared subclass [EscapesSubclass], `null` at first: read as an `Escapes`, but no `Escapes`
    /// of a script can be written to it.
    @ScriptField
    public @Nullable EscapesSubclass special;

    /// A [Disguise], `null` at first: read as a `Named`, but no `Named` of a script can be written to it.
    @ScriptField
    public @Nullable Disguise disguise;

    /// A sidekick, `null` at first: of a class scripts cannot access, so read as an `Entity` and read-only, since no
    /// value of a script can be of that class.
    @ScriptField
    public @Nullable Sidekick sidekick;

    private @Nullable Object lastValue;

    /// Creates an empty container.
    public Escapes() {}

    /// Adds `entity`: not visible, since its parameter is a type variable of the class.
    public void add(E entity) {
        item = entity;
    }

    /// Returns the heroes it knows: a `List<Hero>`, seen as an opaque `List`.
    public List<Hero> heroes() {
        return List.of(new Hero("Aria"));
    }

    /// Returns the names of its heroes: a `List<String>`, seen as an opaque `List`.
    public List<String> names() {
        return List.of("Aria");
    }

    /// Returns the number of heroes in `heroes`: not visible, since its parameter is a parameterized type, which a
    /// `List<String>` would pass once erased.
    public static int heroCount(List<Hero> heroes) {
        return heroes.size();
    }

    /// Returns the number of heroes in `heroes`: not visible, since the bound of its type variable is a
    /// parameterized type (plan amendment 36).
    public static <L extends List<Hero>> int boundedCount(L heroes) {
        return heroes.size();
    }

    /// Returns the number of `heroes`: a varargs method, whose parameter is an array that scripts only pass back.
    public static int countAll(Hero... heroes) {
        return heroes.length;
    }

    /// Returns `"object"`: the overload that scripts see, since the other one takes a forbidden type.
    public static String inspect(Object value) {
        return "object";
    }

    /// Returns `"class"`: not visible, since its parameter is a forbidden type.
    public static String inspect(Class<?> type) {
        return "class";
    }

    /// Returns a disguise named `Mask`: of the undeclared [Disguise], seen as a `Named`.
    public Disguise disguised() {
        return () -> "Mask";
    }

    /// Returns the name under `disguise`: its parameter accepts no `Named` of a script.
    public static String unmask(Disguise disguise) {
        return disguise.name();
    }

    /// Returns the size of `values`, a list of unknown element type, which a script can pass back.
    public static int size(List<?> values) {
        return values.size();
    }

    /// Returns the entity last added, or `null`: a result of the class's type variable, seen as its bound.
    public @Nullable E last() {
        return item;
    }

    /// Returns the key of a health value: of the undeclared generic type [Key], opaque.
    public static Key<Integer> healthKey() {
        return new Key<>("health", 10);
    }

    /// Stores `value` under `key`: not visible, since `T` ties the key to the value.
    public <T> void set(Key<T> key, T value) {
        lastValue = value;
    }

    /// Returns what [#set(Key, Object)] stored last, or `"nothing"`.
    public String lastValue() {
        return lastValue == null ? "nothing" : lastValue.toString();
    }

    /// Returns two heroes in an array: opaque.
    public Hero[] heroArray() {
        return new Hero[] {new Hero("Aria"), new Hero("Bram")};
    }

    /// Returns the length of `heroes`, an array a script can only pass back.
    public static int count(Hero[] heroes) {
        return heroes.length;
    }

    /// Returns a `Class` as an `Object`: opaque, so a script cannot use it.
    public Object type() {
        return Escapes.class;
    }

    /// Returns a text as an `Object`: opaque.
    public Object anything() {
        return "anything";
    }

    /// Returns the class named `className`: a string-based lookup the host wrote, whose result is an opaque `Object`.
    ///
    /// @throws ClassNotFoundException if there is no such class
    public static Object load(String className) throws ClassNotFoundException {
        return Class.forName(className, false, Escapes.class.getClassLoader());
    }

    /// Returns the class loader of this class: not visible, since its signature mentions a forbidden type.
    public ClassLoader loader() {
        return Escapes.class.getClassLoader();
    }

    /// Returns `"hidden"`: a member that tests hide with `// setup: class Escapes hide hidden`.
    public String hidden() {
        return "hidden";
    }

    /// Returns `"exposed"`: a member that tests expose alone with `// setup: class Escapes expose exposed`.
    public String exposed() {
        return "exposed";
    }

    /// Returns an object of the undeclared subclass [EscapesSubclass], which scripts see as an `Escapes`.
    public EscapesSubclass subclassInstance() {
        return new EscapesSubclass();
    }
}
