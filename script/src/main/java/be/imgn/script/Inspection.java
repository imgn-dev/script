package be.imgn.script;

import static java.util.Objects.requireNonNull;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// A description of a VM as it was when [Vm#inspect()] returned it: its installed modules with their definitions,
/// its global definitions, its event handlers and its live coroutines, each variable with its value. It is a
/// snapshot: it does not follow the VM's later changes.
///
/// A value is written as the language's text form writes it (language 6.10) where its type has one, and otherwise as
/// script source would construct it: `Point { x: 1, y: 2 }`, `Shape.Circle { radius: 1.0 }`, `Some(3)`, `["a": 1]`,
/// `fn combat.heal`, `subscription entity.hit`, `<coroutine quests.ask>` for a coroutine handle, `<Monster>` for a
/// Java object of the declared class `Monster`. A collection shows its first 100 entries, then how many more it holds
/// (`, … 900 more]`); a value nested deeper than 16 levels is written `…`. Inspecting runs no script code: a
/// struct's declared `toString` is not called.
///
/// A function is named by its module, then its enclosing functions, outermost first, then its own name; a lambda is
/// named `<lambda>`, and a lambda or a declared handler is followed by `#` and its position among its siblings
/// (`combat.make.<lambda>#1`, `combat.on entity.hit#1`).
///
/// @param modules the installed modules, in installation order
/// @param globals the global definitions, in definition order: the engine's, then the host's and the modules'
///     publications, then the events
/// @param handlers the active subscriptions of every event, the events in declaration order, each event's in
///     dispatch order
/// @param coroutines the live coroutines, suspended or running, in start order
/// @since 0.1.0
public record Inspection(
        List<Module> modules, List<Definition> globals, List<Handler> handlers, List<Coroutine> coroutines) {

    /// Creates an inspection.
    ///
    /// @throws NullPointerException if an argument or an element is `null`
    /// @since 0.1.0
    public Inspection {
        modules = List.copyOf(modules);
        globals = List.copyOf(globals);
        handlers = List.copyOf(handlers);
        coroutines = List.copyOf(coroutines);
    }

    /// What a definition is.
    ///
    /// @since 0.1.0
    public enum Kind {
        /// A variable scripts can assign: a module's `var`, or a global variable that is not read-only.
        VARIABLE,
        /// A variable scripts cannot assign: a module's `let`, or a read-only global variable.
        READ_ONLY_VARIABLE,
        /// A constant.
        CONSTANT,
        /// A function, a method or an operator.
        FUNCTION,
        /// A struct.
        STRUCT,
        /// A sum type, which the language declares with `enum`.
        ENUM,
        /// An event scripts can subscribe to and raise.
        EVENT,
        /// A host array.
        HOST_ARRAY
    }

    /// An installed module.
    ///
    /// @param name the module's name, such as `monsters.skeleton`
    /// @param sourceName the name of the source it was compiled from, such as `monsters/skeleton.script`
    /// @param enabled whether its handlers run ([Vm#isModuleEnabled(String)])
    /// @param faultCount how many traps its code raised ([Vm#faultCount(String)])
    /// @param definitions its variables, functions, types and exported constants, in that order, each in
    ///     declaration order
    /// @since 0.1.0
    public record Module(
            String name, String sourceName, boolean enabled, long faultCount, List<Definition> definitions) {

        /// Creates the description of a module.
        ///
        /// @throws NullPointerException if an argument or an element is `null`
        /// @since 0.1.0
        public Module {
            requireNonNull(name, "name");
            requireNonNull(sourceName, "sourceName");
            definitions = List.copyOf(definitions);
        }
    }

    /// An active subscription of an event.
    ///
    /// @param event the event's path
    /// @param owner the name of the module whose code subscribed
    /// @param function the name of the handler's function
    /// @since 0.1.0
    public record Handler(String event, String owner, String function) {

        /// Creates the description of a subscription.
        ///
        /// @throws NullPointerException if an argument is `null`
        /// @since 0.1.0
        public Handler {
            requireNonNull(event, "event");
            requireNonNull(owner, "owner");
            requireNonNull(function, "function");
        }
    }

    /// A live coroutine: suspended, or running while a host function called from its code inspects the VM. A
    /// coroutine is listed from its first suspension on: its first run, inside the `start` that created it, is part
    /// of the code that started it. Its frame variables are not listed: a debug view watches module state instead.
    ///
    /// @since 0.1.0
    public static final class Coroutine {

        private final String function;
        private final @Nullable String module;
        private final String state;
        private final String location;

        /// Creates the description of a coroutine.
        ///
        /// @param function the name of its coroutine function, named as any function is (`quests.ask`)
        /// @param module the name of the module whose code started it, with `start` or `wait f(args)`, whose
        ///     limits it counts against; `null` if no installed module started it (a global-scope snippet)
        /// @param state what it waits for: `waiting 1.25 s` (the seconds left before its deadline, as the text
        ///     form of an `f32` writes them), `waiting 30 ticks` (the ticks left before its deadline, on a
        ///     clock in ticks, `waiting 1 tick` for the last one, `waiting forever` for an endless wait),
        ///     `waiting for the next tick`, `waiting until a condition` or `waiting for quests.ask` (the
        ///     function of the coroutine it joined); `running` while its code runs
        /// @param location where it is suspended, as its source's name and the line of its `wait`
        ///     (`quests.script:12`); while it runs, the line of the `wait` it resumed from; for a coroutine a
        ///     restore reset to its start ([Resolution#reset()]), the line of its declaration
        /// @throws NullPointerException if `function`, `state` or `location` is `null`
        /// @since 0.1.0
        public Coroutine(String function, @Nullable String module, String state, String location) {
            this.function = requireNonNull(function, "function");
            this.module = module;
            this.state = requireNonNull(state, "state");
            this.location = requireNonNull(location, "location");
        }

        /// Returns the name of its coroutine function.
        ///
        /// @return the function's name
        /// @since 0.1.0
        public String function() {
            return function;
        }

        /// Returns the name of the module whose code started it, whose limits it counts against.
        ///
        /// @return the module, empty if no installed module started it
        /// @since 0.1.0
        public Optional<String> module() {
            return Optional.ofNullable(module);
        }

        /// Returns what it waits for, or `running`.
        ///
        /// @return the state's text
        /// @since 0.1.0
        public String state() {
            return state;
        }

        /// Returns where it is suspended, or the `wait` it resumed from while it runs.
        ///
        /// @return the source's name and the line
        /// @since 0.1.0
        public String location() {
            return location;
        }

        /// Returns whether `other` is a coroutine with the same components.
        ///
        /// @return whether they are equal
        /// @since 0.1.0
        @Override
        public boolean equals(@Nullable Object other) {
            return other instanceof Coroutine that
                    && function.equals(that.function)
                    && Objects.equals(module, that.module)
                    && state.equals(that.state)
                    && location.equals(that.location);
        }

        /// Returns a hash code consistent with [#equals(Object)].
        ///
        /// @return the hash code
        /// @since 0.1.0
        @Override
        public int hashCode() {
            return Objects.hash(function, module, state, location);
        }

        /// Returns the coroutine as `function from module: state at location`, without `from` if no module started
        /// it.
        ///
        /// @return the text
        /// @since 0.1.0
        @Override
        public String toString() {
            var text = new StringBuilder(function);
            if (module != null) {
                text.append(" from ").append(module);
            }
            return text.append(": ")
                    .append(state)
                    .append(" at ")
                    .append(location)
                    .toString();
        }
    }

    /// A definition: of a module, or global.
    ///
    /// @since 0.1.0
    public static final class Definition {

        private final String name;
        private final Kind kind;
        private final String type;
        private final boolean exported;
        private final @Nullable String owner;
        private final @Nullable String value;

        /// Creates the description of a definition.
        ///
        /// @param name its name: a module definition's own, a global's full path
        /// @param kind what it is
        /// @param type its type as script source writes it (`List<Monster>`, `fn(i32) -> bool`)
        /// @param exported whether other modules can use it; always for a global
        /// @param owner the name of the module that publishes a global, `null` for a module definition or a
        ///     global the engine or the host defines
        /// @param value the text of a variable's, a constant's or a host array's value, `null` for any other
        ///     definition
        /// @throws NullPointerException if `name`, `kind` or `type` is `null`
        /// @since 0.1.0
        public Definition(
                String name, Kind kind, String type, boolean exported, @Nullable String owner, @Nullable String value) {
            this.name = requireNonNull(name, "name");
            this.kind = requireNonNull(kind, "kind");
            this.type = requireNonNull(type, "type");
            this.exported = exported;
            this.owner = owner;
            this.value = value;
        }

        /// Returns the definition's name: a module definition's own, a global's full path.
        ///
        /// @return the name
        /// @since 0.1.0
        public String name() {
            return name;
        }

        /// Returns what the definition is.
        ///
        /// @return the kind
        /// @since 0.1.0
        public Kind kind() {
            return kind;
        }

        /// Returns the definition's type as script source writes it: a variable's, a constant's or a host array's,
        /// a function's function type (`fn(i32) -> bool`), with `coroutine` before a coroutine function's
        /// (`coroutine fn(Npc) -> i32`), an event's handler type, a type's own name.
        ///
        /// @return the type
        /// @since 0.1.0
        public String type() {
            return type;
        }

        /// Returns whether other modules can use the definition; always for a global.
        ///
        /// @return whether it is exported
        /// @since 0.1.0
        public boolean exported() {
            return exported;
        }

        /// Returns the name of the module that publishes a global definition.
        ///
        /// @return the module, empty for a module definition or a global the engine or the host defines
        /// @since 0.1.0
        public Optional<String> owner() {
            return Optional.ofNullable(owner);
        }

        /// Returns the text of the value of a variable, a constant or a host array.
        ///
        /// @return the value's text, empty for a function, a type or an event
        /// @since 0.1.0
        public Optional<String> value() {
            return Optional.ofNullable(value);
        }

        /// Returns whether `other` is a definition with the same components.
        ///
        /// @return whether they are equal
        /// @since 0.1.0
        @Override
        public boolean equals(@Nullable Object other) {
            return other instanceof Definition that
                    && name.equals(that.name)
                    && kind == that.kind
                    && type.equals(that.type)
                    && exported == that.exported
                    && Objects.equals(owner, that.owner)
                    && Objects.equals(value, that.value);
        }

        /// Returns a hash code of the components.
        ///
        /// @return the hash code
        /// @since 0.1.0
        @Override
        public int hashCode() {
            return Objects.hash(name, kind, type, exported, owner, value);
        }

        /// Returns the definition as `name: type = value`, its kind and owner in brackets.
        ///
        /// @return the text
        /// @since 0.1.0
        @Override
        public String toString() {
            var text = new StringBuilder(name).append(": ").append(type);
            if (value != null) {
                text.append(" = ").append(value);
            }
            text.append(" [").append(kind);
            if (exported) {
                text.append(", exported");
            }
            if (owner != null) {
                text.append(", owner ").append(owner);
            }
            return text.append(']').toString();
        }
    }
}
