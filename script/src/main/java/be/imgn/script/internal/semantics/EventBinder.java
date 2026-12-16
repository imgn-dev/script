package be.imgn.script.internal.semantics;

import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression;
import be.imgn.script.internal.vm.EventSignature;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Binds the expressions that name the engine's events through the predeclared namespace `events` (milestone 6
/// design 9.3, 9.4): `events.entityHit.raise(m, 3)` and `events.entityHit.subscribe(f)`, the calls of an
/// event's two members, and the reports of everything else written after `events.`, which names no value: an
/// event (E0231), a namespace of events (E0231), a member an event does not have (E0230), or nothing (E0307).
/// Only a module's code subscribes (E0309).
final class EventBinder {

    /// The predeclared namespace of the engine's events.
    static final String NAMESPACE = "events";

    /// The member of an event that raises it.
    static final String RAISE = "raise";

    /// The member of an event that subscribes a handler to it.
    static final String SUBSCRIBE = "subscribe";

    private static final String EVENT_DESCRIPTION = "an event";
    private static final String NAMESPACE_DESCRIPTION = "a namespace";
    private static final String METHOD_DESCRIPTION = "a method";

    private final BindingContext context;
    private final ExpressionBinder expressions;

    EventBinder(BindingContext context, ExpressionBinder expressions) {
        this.context = context;
        this.expressions = expressions;
    }

    /// Returns whether `access` is a member, at any depth, of the predeclared `events`, which the script does
    /// not shadow: `events.entityHit`, `events.player.enteredArea.raise`.
    boolean handles(Expression.MemberAccess access) {
        return segmentsOf(access) != null;
    }

    /// Binds `access`, which [#handles] says names something under `events`, used as a value: reported, since
    /// nothing under `events` is a value.
    BoundExpression bindValue(Expression.MemberAccess access) {
        var segments = requireSegments(access);
        reportNotValue(segments, access);
        return new BoundExpression.ErrorExpression(access.span());
    }

    /// Binds `access(arguments)`, where [#handles] says `access` names something under `events`: a raise of an
    /// event, `events.e.raise(arguments)`, whose arguments are checked against the event's parameters, a
    /// subscription, `events.e.subscribe(handler)`, or a report of anything else, the arguments still bound for
    /// their own errors.
    BoundExpression bindCall(Expression.MemberAccess access, Expression.CallExpression call) {
        var segments = requireSegments(access);
        var receiverPath = String.join(".", segments.subList(0, segments.size() - 1));
        var event = segments.size() > 1 ? context.events().lookup(receiverPath) : null;
        if (event != null && access.name().equals(SUBSCRIBE)) {
            return bindSubscribe(event, call);
        }
        if (event == null || !access.name().equals(RAISE)) {
            if (event == null && segments.size() > 1 && isMember(access.name())) {
                // The raise or subscription of what is not an event: what the receiver names is reported.
                var receiver = (Expression.MemberAccess) ExpressionBinder.withoutParentheses(access.receiver());
                reportNotValue(segments.subList(0, segments.size() - 1), receiver);
            } else if (event == null) {
                reportNotValue(segments, access);
            } else {
                context.report(
                        DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), written(receiverPath), access.name());
            }
            for (var argument : call.arguments()) {
                expressions.bindValue(argument);
            }
            return new BoundExpression.ErrorExpression(call.span());
        }
        return bindRaise(event, call);
    }

    /// Reports `access`, under `events`, assigned: nothing under `events` can be.
    void reportAssigned(Expression.MemberAccess access) {
        reportNotValue(requireSegments(access), access);
    }

    /// Binds `events.e.subscribe(handler)` of the event `event` (design 9.3): `handler` must be of exactly the
    /// event's function type, which a lambda takes its parameter types from. Only a module's code subscribes,
    /// since a subscription is owned by a module (E0309 in a snippet, design 6.8).
    private BoundExpression bindSubscribe(EventSignature event, Expression.CallExpression call) {
        var handlerType = new FunctionType(event.parameterTypes(), BuiltinType.UNIT);
        var arguments = expressions.bindArgumentValues(call.arguments(), List.of(handlerType));
        var name = written(event.path()) + "." + SUBSCRIBE;
        var checked = expressions.checkArguments(name, List.of(handlerType), arguments, call.span());
        if (context.inSnippet()) {
            context.report(DiagnosticCode.SUBSCRIBE_OUTSIDE_MODULE, call.span());
            return new BoundExpression.ErrorExpression(call.span());
        }
        return checked == null
                ? new BoundExpression.ErrorExpression(call.span())
                : new BoundExpression.SubscriptionCall(
                        BoundExpression.SubscriptionMember.SUBSCRIBE, event.path(), checked.getFirst(), call.span());
    }

    /// Returns whether `name` is one of an event's members: `raise` or `subscribe`.
    private static boolean isMember(String name) {
        return name.equals(RAISE) || name.equals(SUBSCRIBE);
    }

    /// Binds `events.e.raise(arguments)` of the event `event`: a call of the VM's call site of the event, whose
    /// arguments must be assignable to its parameter types (design 9.4).
    private BoundExpression bindRaise(EventSignature event, Expression.CallExpression call) {
        var parameterTypes = event.parameterTypes();
        var arguments = expressions.bindArgumentValues(call.arguments(), parameterTypes);
        var name = written(event.path()) + "." + RAISE;
        var checked = expressions.checkArguments(name, parameterTypes, arguments, call.span());
        return checked == null
                ? new BoundExpression.ErrorExpression(call.span())
                : new BoundExpression.HostFunctionCall(
                        BoundExpression.HostFunctionCall.raisePathOf(event.path()),
                        event.raiseSignature(),
                        checked,
                        call.span());
    }

    /// Reports what the path `segments` after `events`, written as `access`, names, which is not a value: an
    /// event or a namespace of events (E0231); `raise` or `subscribe` of an event, a method (E0231); another
    /// member of an event (E0230); or nothing (E0307).
    private void reportNotValue(List<String> segments, Expression.MemberAccess access) {
        var path = String.join(".", segments);
        var events = context.events();
        if (events.lookup(path) != null || events.isNamespace(path)) {
            var description = events.lookup(path) != null ? EVENT_DESCRIPTION : NAMESPACE_DESCRIPTION;
            context.report(DiagnosticCode.NOT_A_VALUE, access.span(), written(path), description);
            return;
        }
        for (var length = segments.size() - 1; length > 0; length--) {
            var prefix = String.join(".", segments.subList(0, length));
            if (events.lookup(prefix) != null) {
                var member = segments.get(length);
                if (isMember(member)) {
                    var method = written(prefix) + "." + member;
                    context.report(DiagnosticCode.NOT_A_VALUE, access.span(), method, METHOD_DESCRIPTION);
                } else {
                    context.report(DiagnosticCode.MEMBER_NOT_FOUND, access.nameSpan(), written(prefix), member);
                }
                return;
            }
        }
        context.report(DiagnosticCode.EVENT_NOT_FOUND, access.span(), path);
    }

    /// Returns how messages write the event or namespace `path`: `events.entityHit`.
    private static String written(String path) {
        return NAMESPACE + "." + path;
    }

    private List<String> requireSegments(Expression.MemberAccess access) {
        var segments = segmentsOf(access);
        if (segments == null) {
            throw new IllegalStateException("not a member of 'events': " + access);
        }
        if (context.recordsSymbols()) {
            recordPath(access);
        }
        return segments;
    }

    /// Records for an editor what each name of `access`, a chain of members under `events`, refers to: `events`,
    /// the namespaces and the event it walks through, and `raise` or `subscribe` of the event.
    private void recordPath(Expression.MemberAccess access) {
        var members = new ArrayDeque<Expression.MemberAccess>();
        Expression current = access;
        while (ExpressionBinder.withoutParentheses(current) instanceof Expression.MemberAccess member) {
            members.push(member);
            current = member.receiver();
        }
        if (ExpressionBinder.withoutParentheses(current) instanceof Expression.NameExpression root) {
            context.recordName(root.name(), root.span());
        }
        var path = "";
        EventSignature event = null;
        for (var member : members) {
            context.recordEventMembers(member.nameSpan(), event == null ? path : event.path());
            if (event != null) {
                recordMember(member, event);
                return;
            }
            path = path.isEmpty() ? member.name() : path + "." + member.name();
            event = context.events().lookup(path);
            if (event != null) {
                context.recordEvent(member.nameSpan(), event);
            } else if (context.events().isNamespace(path)) {
                context.recordNamespace(member.nameSpan(), written(path));
            }
        }
    }

    /// Records for an editor that `member` is `raise` or `subscribe` of `event`, if it is either.
    private void recordMember(Expression.MemberAccess member, EventSignature event) {
        var handlerType = new FunctionType(event.parameterTypes(), BuiltinType.UNIT);
        if (member.name().equals(RAISE)) {
            context.recordBuiltin(member.nameSpan(), RAISE, handlerType.displayName());
        } else if (member.name().equals(SUBSCRIBE)) {
            var type = new FunctionType(List.of(handlerType), SubscriptionType.SUBSCRIPTION);
            context.recordBuiltin(member.nameSpan(), SUBSCRIBE, type.displayName());
        }
    }

    /// Returns the names after `events` in `access`, `[player, enteredArea]` for `events.player.enteredArea`,
    /// or `null` if `access` is not a chain of members whose receiver is the predeclared `events`, unshadowed.
    private @Nullable List<String> segmentsOf(Expression.MemberAccess access) {
        var segments = new ArrayList<String>();
        Expression current = access;
        while (ExpressionBinder.withoutParentheses(current) instanceof Expression.MemberAccess member) {
            segments.addFirst(member.name());
            current = member.receiver();
        }
        var root = ExpressionBinder.withoutParentheses(current);
        if (root instanceof Expression.NameExpression name
                && name.name().equals(NAMESPACE)
                && context.scope().lookup(NAMESPACE) == null) {
            return segments;
        }
        return null;
    }
}
