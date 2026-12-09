/// The fixture classes of the script test suite (milestone 3 design 13.1): small, deterministic Java classes that
/// the standard test engine declares, so that test files can use Java objects. They are listed, with their members,
/// in `src/test/scripts/README.md`.
///
/// The package holds a test class, [FixtureClassesTest], because Surefire opens to script class loaders only the
/// packages of the tests it runs (milestone 3 plan, amendment 44).
@NullMarked
package be.imgn.script.testsuite.fixtures;

import org.jspecify.annotations.NullMarked;
