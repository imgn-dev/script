package be.imgn.script.internal.semantics;

import be.imgn.script.internal.runtime.ScriptStacks;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// A lambda of the module (milestone 6 design 1.2, 1.3): its parameters, its function type, the locals it captures
/// and its body, a function body of its own, which lowering compiles to a method of the module class. Compared by
/// identity, like every symbol.
///
/// The binder creates it when it starts binding the lambda, with what its header says, and completes it once the
/// body is bound, which decides the captures and, without a written or expected result, the result type.
public final class LambdaSymbol implements ValueFunction {

    /// How diagnostics name a lambda, as in `function 'lambda' must return a value of type 'i32' on every path`.
    public static final String NAME = "lambda";

    private final List<LocalVariable> parameters;
    private final @Nullable ValueFunction enclosing;
    private final Expression.Lambda syntax;
    private final FunctionSymbol signature;
    private final boolean inSnippet;
    private @Nullable FunctionType type;
    private @Nullable List<Capture> captures;
    private @Nullable BoundBlock body;
    private int ordinal;
    private LambdaForm form = LambdaForm.ALLOCATING;

    /// Creates the lambda written as `syntax` directly in the body of `enclosing`, whose parameters are
    /// `parameters` and whose `return` statements return values of the type `signature` returns.
    ///
    /// @param enclosing the function, method, operator or lambda whose body contains it directly; `null` for the
    ///     module initialiser, which holds the top-level code, the constants and the fields' defaults, or for a
    ///     snippet's body
    /// @param inSnippet whether it is written in a snippet
    LambdaSymbol(
            List<LocalVariable> parameters,
            @Nullable ValueFunction enclosing,
            Expression.Lambda syntax,
            FunctionSymbol signature,
            boolean inSnippet) {
        this.parameters = List.copyOf(parameters);
        this.enclosing = enclosing;
        this.syntax = syntax;
        this.signature = signature;
        this.inSnippet = inSnippet;
    }

    /// Completes the lambda once its body is bound: its function type, its captures in the order of their
    /// first mention, and its body.
    ///
    /// @throws IllegalStateException if it is complete already
    void complete(FunctionType type, List<Capture> captures, BoundBlock body) {
        if (this.body != null) {
            throw new IllegalStateException("the lambda is complete already: " + syntax.span());
        }
        this.type = type;
        this.captures = List.copyOf(captures);
        this.body = body;
    }

    /// Numbers the lambda among those written directly in the body of its enclosing function, from 1, in source
    /// order (design 1.6).
    void number(int ordinal) {
        this.ordinal = ordinal;
    }

    /// Returns its ordinal among the lambdas written directly in the body of its enclosing function, from 1, in
    /// source order (design 1.6).
    ///
    /// @throws IllegalStateException if the lambdas of the module are not numbered yet
    public int ordinal() {
        if (ordinal == 0) {
            throw new IllegalStateException("the lambda is not numbered yet: " + syntax.span());
        }
        return ordinal;
    }

    /// Returns the name of its method in the module class (design 2.1): its enclosing function's method's,
    /// `$initialize` for the module initialiser or `$snippet` for a snippet's body, then `$lambda$` and its
    /// ordinal, as in `update$lambda$1` or `update$lambda$1$lambda$1`. Script names never contain `$`, so it
    /// collides with no other method.
    public String methodName() {
        var enclosingMethod = switch (enclosing) {
            case null -> inSnippet ? ScriptStacks.SNIPPET_METHOD_NAME : ScriptStacks.INITIALIZER_METHOD_NAME;
            case FunctionSymbol function -> function.methodName();
            case LambdaSymbol lambda -> lambda.methodName();
        };
        return enclosingMethod + ScriptStacks.LAMBDA_METHOD_INFIX + ordinal();
    }

    /// Returns how the lambda is compiled (design 2.2): allocating until its form is decided after binding.
    public LambdaForm form() {
        return form;
    }

    /// Records how the lambda is compiled, once the module or snippet is bound.
    void decideForm(LambdaForm decided) {
        this.form = decided;
    }

    /// Returns whether the lambda is written in a snippet, where only a direct one is accepted (design 6.8).
    public boolean inSnippet() {
        return inSnippet;
    }

    public List<LocalVariable> parameters() {
        return parameters;
    }

    /// Returns the function, method, operator or lambda whose body contains this lambda directly, or `null` for
    /// the module initialiser.
    public @Nullable ValueFunction enclosing() {
        return enclosing;
    }

    public Expression.Lambda syntax() {
        return syntax;
    }

    public SourceSpan span() {
        return syntax.span();
    }

    /// Returns the function its `return` statements return from: named [#NAME], of the lambda's result type.
    public FunctionSymbol signature() {
        return signature;
    }

    /// Returns the name of the module whose source contains it, [ScriptStacks#SNIPPET_NAME] for a snippet's: the
    /// module of its identity (design 1.6), wherever its value is used.
    public String module() {
        return Objects.requireNonNull(signature.module(), "the module of a lambda");
    }

    public FunctionType type() {
        return requireComplete(type);
    }

    /// Returns the locals it captures, in the order of their first mention in its body (design 1.3).
    public List<Capture> captures() {
        return requireComplete(captures);
    }

    public BoundBlock body() {
        return requireComplete(body);
    }

    private <T> T requireComplete(@Nullable T part) {
        if (part == null) {
            throw new IllegalStateException("the lambda is not complete yet: " + syntax.span());
        }
        return part;
    }

    @Override
    public String toString() {
        return "lambda at " + syntax.span();
    }

    /// A local the lambda captures by value.
    ///
    /// @param variable the capture as the body sees it, of kind [LocalVariable.LocalKind#CAPTURE]
    /// @param source the local of the enclosing body whose value is captured: a local, a parameter, `self`, a
    ///     loop variable, a binding, a `for var` alias, or the enclosing lambda's own capture
    /// @param firstMention where the body first mentions it
    public record Capture(LocalVariable variable, LocalVariable source, SourceSpan firstMention) {}
}
