package be.imgn.script.testsuite;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/// Marks a public field of a test fixture that generated script code reaches: scripts read and write the fields of
/// declared classes directly, so such a field must be public, which Checkstyle's `VisibilityModifier` rule
/// otherwise rejects. `script/pom.xml` lists this annotation in `checkstyle.visibility.ignoredAnnotations`
/// (milestone 3 plan, amendment 34). It has no effect at run time.
@Documented
@Retention(RetentionPolicy.SOURCE)
@Target(ElementType.FIELD)
public @interface ScriptField {}
