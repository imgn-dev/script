package be.imgn.script.testsuite.fixtures;

import org.jspecify.annotations.Nullable;

/// Overloaded constructors, methods and statics (milestone 3 design 4.2): each returns, or [#made()] gives, the
/// Java signature that ran, so that a script prints which overload a call chose.
public final class Overloads {

    private final String made;

    /// Creates an object made by `Overloads()`.
    public Overloads() {
        this.made = "Overloads()";
    }

    /// Creates an object made by `Overloads(int)`.
    public Overloads(int number) {
        this.made = "Overloads(int)";
    }

    /// Creates an object made by `Overloads(String)`.
    public Overloads(String text) {
        this.made = "Overloads(String)";
    }

    /// Creates an object made by `Overloads(Entity)`; ambiguous with [#Overloads(Named)] for a [Hero].
    public Overloads(Entity entity) {
        this.made = "Overloads(Entity)";
    }

    /// Creates an object made by `Overloads(Named)`; ambiguous with [#Overloads(Entity)] for a [Hero].
    public Overloads(Named named) {
        this.made = "Overloads(Named)";
    }

    /// Returns the signature of the constructor that made this object.
    public String made() {
        return made;
    }

    /// Overloads by arity: returns `arity()`.
    public String arity() {
        return "arity()";
    }

    /// Overloads by arity: returns `arity(int)`.
    public String arity(int first) {
        return "arity(int)";
    }

    /// Overloads by arity: returns `arity(int, int)`.
    public String arity(int first, int second) {
        return "arity(int, int)";
    }

    /// Overloads by primitive type: returns `number(int)`.
    public String number(int value) {
        return "number(int)";
    }

    /// Overloads by primitive type: returns `number(float)`.
    public String number(float value) {
        return "number(float)";
    }

    /// Overloads by declared-class subtype: returns `pick(Object)`.
    public String pick(Object value) {
        return "pick(Object)";
    }

    /// Overloads by declared-class subtype: returns `pick(Entity)`.
    public String pick(Entity entity) {
        return "pick(Entity)";
    }

    /// Overloads by declared-class subtype: returns `pick(Hero)`.
    public String pick(Hero hero) {
        return "pick(Hero)";
    }

    /// `String` against a declared class: returns `show(String)`.
    public String show(String text) {
        return "show(String)";
    }

    /// `String` against a declared class: returns `show(Entity)`.
    public String show(Entity entity) {
        return "show(Entity)";
    }

    /// A declared interface against a declared class, ambiguous for a [Hero]: returns `meet(Named)`.
    public String meet(Named named) {
        return "meet(Named)";
    }

    /// A declared interface against a declared class, ambiguous for a [Hero]: returns `meet(Entity)`.
    public String meet(Entity entity) {
        return "meet(Entity)";
    }

    /// Two interfaces of [Hero], one declared and one not, ambiguous for it: returns `greet(Named)`.
    public String greet(Named named) {
        return "greet(Named)";
    }

    /// Two interfaces of [Hero], one declared and one not, ambiguous for it: returns `greet(Tagged)`.
    public String greet(Tagged tagged) {
        return "greet(Tagged)";
    }

    /// Crossed parameter types, ambiguous for two heroes: returns `pair(Entity, Hero)`.
    public String pair(Entity first, Hero second) {
        return "pair(Entity, Hero)";
    }

    /// Crossed parameter types, ambiguous for two heroes: returns `pair(Hero, Entity)`.
    public String pair(Hero first, Entity second) {
        return "pair(Hero, Entity)";
    }

    /// A nullable parameter against a non-null one: returns `maybe(String?)`.
    public String maybe(@Nullable String text) {
        return "maybe(String?)";
    }

    /// A nullable parameter against a non-null one: returns `maybe(Hero)`.
    public String maybe(Hero hero) {
        return "maybe(Hero)";
    }

    /// Two nullable parameters, ambiguous for `null`: returns `either(String?)`.
    public String either(@Nullable String text) {
        return "either(String?)";
    }

    /// Two nullable parameters, ambiguous for `null`: returns `either(Hero?)`.
    public String either(@Nullable Hero hero) {
        return "either(Hero?)";
    }

    /// A nullable subclass against a non-null superclass: returns `describe(Hero?)`.
    public String describe(@Nullable Hero hero) {
        return "describe(Hero?)";
    }

    /// A nullable subclass against a non-null superclass: returns `describe(Entity)`.
    public String describe(Entity entity) {
        return "describe(Entity)";
    }

    /// `long` against `double`, both reached by widening from `i32`: returns `wide(long)`.
    public String wide(long value) {
        return "wide(long)";
    }

    /// `long` against `double`, both reached by widening from `i32`: returns `wide(double)`.
    public String wide(double value) {
        return "wide(double)";
    }

    /// `float` against `double`, of which an `i32` widens only to `double`: returns `real(float)`.
    public String real(float value) {
        return "real(float)";
    }

    /// `float` against `double`, of which an `i32` widens only to `double`: returns `real(double)`.
    public String real(double value) {
        return "real(double)";
    }

    /// Static overloads: returns `of(int)`.
    public static String of(int number) {
        return "of(int)";
    }

    /// Static overloads: returns `of(String)`.
    public static String of(String text) {
        return "of(String)";
    }

    /// Static overloads: returns `of(Entity)`.
    public static String of(Entity entity) {
        return "of(Entity)";
    }

    /// Static overloads: returns `of(Hero)`.
    public static String of(Hero hero) {
        return "of(Hero)";
    }
}
