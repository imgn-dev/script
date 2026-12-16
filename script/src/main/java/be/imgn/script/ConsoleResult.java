package be.imgn.script;

import static java.util.Objects.requireNonNull;

/// What a console line returned ([Vm#console(String)], [Vm#console(String, String)]): the static type of its result
/// and the inspection text of its value, as [Inspection] shows values, so that collections, structs and sum values,
/// which a host cannot receive, read as they do in a script.
///
/// ```java
/// vm.console("combat", "enemies"); // ConsoleResult[type=List<Enemy>, text=[Enemy { hp: 10 }]]
/// ```
///
/// @param type the static type of the result, as the scope names it: `i32`, `List<Enemy>`, `()` without a value
/// @param text the inspection text of the value: `42`, `[1, 2]`, `Hit(3)`, `()` without a value
/// @since 0.1.0
public record ConsoleResult(String type, String text) {

    /// Creates the result of a console line.
    ///
    /// @throws NullPointerException if an argument is `null`
    /// @since 0.1.0
    public ConsoleResult {
        requireNonNull(type, "type");
        requireNonNull(text, "text");
    }
}
