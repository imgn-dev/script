package be.imgn.script.internal.codegen;

/// Java classes for [StackMapHierarchyTest]: two declared classes, [Entity] and [Rival], which implement the declared
/// interface [Named] and whose only common superclass, [Base], is not declared. They are in the test's own package,
/// which Surefire exports to the script class loaders even when it runs that test alone.
public final class StackMapFixtures {

    private StackMapFixtures() {}

    /// A declared interface.
    public interface Named {}

    /// The undeclared superclass of [Entity] and [Rival].
    public static class Base {}

    /// A declared class.
    public static final class Entity extends Base implements Named {}

    /// A declared class whose only common superclass with [Entity] is [Base].
    public static final class Rival extends Base implements Named {}
}
