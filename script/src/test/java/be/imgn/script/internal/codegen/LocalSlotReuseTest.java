package be.imgn.script.internal.codegen;

import static org.assertj.core.api.Assertions.assertThat;

import be.imgn.script.Source;
import be.imgn.script.internal.compiler.Compiler;
import be.imgn.script.internal.vm.GlobalScope;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.CodeAttribute;
import org.junit.jupiter.api.Test;

/// The hidden locals that lowering adds for one statement of a function, such as the operands of `p + vel * dt`,
/// are scoped to that statement, so the next statement reuses their slots: a function of many vector updates takes
/// the slots of its own variables and of one statement's hidden locals, rather than six more per statement.
class LocalSlotReuseTest {

    /// The updates in the function measured.
    private static final int UPDATES = 100;

    @Test
    void eachStatementReusesTheSlotsOfTheHiddenLocalsOfTheOneBefore() {
        var body = new StringBuilder();
        for (var index = 0; index < UPDATES; index++) {
            body.append("    p = p + vel * dt;\n");
            body.append("    let q").append(index).append(" = p - vel * dt;\n");
            body.append("    total += q").append(index).append(".x;\n");
        }
        var module = "fn f(dt: f32) -> f32 {\n"
                + "    var p = vec3(0.0, 0.0, 0.0);\n"
                + "    let vel = vec3(1.0, 2.0, 3.0);\n"
                + "    var total = 0.0;\n"
                + body
                + "    return total + p.x;\n"
                + "}\n";

        // dt, p, vel and total take 8 slots, q0 to q99 300, and the six hidden operands of one statement 6.
        assertThat(maxLocalsOf(module, "f")).isEqualTo(314);
    }

    private static int maxLocalsOf(String module, String methodName) {
        var result = Compiler.compile(Source.of("game.script", module), "game", GlobalScope.EMPTY);
        assertThat(result.hasErrors()).as("%s", result.diagnostics()).isFalse();
        for (var compiled : result.classes()) {
            for (var method : ClassFile.of().parse(compiled.classBytes()).methods()) {
                if (method.methodName().equalsString(methodName)) {
                    var code = (CodeAttribute) method.code().orElseThrow();
                    return code.maxLocals();
                }
            }
        }
        throw new AssertionError("no method " + methodName);
    }
}
