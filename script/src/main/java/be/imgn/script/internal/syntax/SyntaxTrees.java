package be.imgn.script.internal.syntax;

import be.imgn.script.SyntaxNode;
import be.imgn.script.SyntaxNode.Flag;
import be.imgn.script.SyntaxNode.Kind;
import be.imgn.script.SyntaxNode.Role;
import be.imgn.script.internal.syntax.Expression.BinaryExpression;
import be.imgn.script.internal.syntax.Expression.BlockExpression;
import be.imgn.script.internal.syntax.Expression.BooleanLiteral;
import be.imgn.script.internal.syntax.Expression.CallExpression;
import be.imgn.script.internal.syntax.Expression.ConstructionExpression;
import be.imgn.script.internal.syntax.Expression.ErrorExpression;
import be.imgn.script.internal.syntax.Expression.FloatLiteral;
import be.imgn.script.internal.syntax.Expression.IfExpression;
import be.imgn.script.internal.syntax.Expression.IndexExpression;
import be.imgn.script.internal.syntax.Expression.IntegerLiteral;
import be.imgn.script.internal.syntax.Expression.InterpolatedString;
import be.imgn.script.internal.syntax.Expression.Lambda;
import be.imgn.script.internal.syntax.Expression.LambdaParameter;
import be.imgn.script.internal.syntax.Expression.ListLiteral;
import be.imgn.script.internal.syntax.Expression.LongLiteral;
import be.imgn.script.internal.syntax.Expression.MapLiteral;
import be.imgn.script.internal.syntax.Expression.MatchExpression;
import be.imgn.script.internal.syntax.Expression.MemberAccess;
import be.imgn.script.internal.syntax.Expression.NameExpression;
import be.imgn.script.internal.syntax.Expression.NewExpression;
import be.imgn.script.internal.syntax.Expression.NullLiteral;
import be.imgn.script.internal.syntax.Expression.ParenthesizedExpression;
import be.imgn.script.internal.syntax.Expression.RangeExpression;
import be.imgn.script.internal.syntax.Expression.StartExpression;
import be.imgn.script.internal.syntax.Expression.StringLiteral;
import be.imgn.script.internal.syntax.Expression.UnaryExpression;
import be.imgn.script.internal.syntax.Expression.WaitExpression;
import be.imgn.script.internal.syntax.FunctionDeclaration.Parameter;
import be.imgn.script.internal.syntax.ImportDeclaration.FromImport;
import be.imgn.script.internal.syntax.ImportDeclaration.ModuleImport;
import be.imgn.script.internal.syntax.Statement.Assignment;
import be.imgn.script.internal.syntax.Statement.BlockStatement;
import be.imgn.script.internal.syntax.Statement.BreakStatement;
import be.imgn.script.internal.syntax.Statement.ConstantDeclaration;
import be.imgn.script.internal.syntax.Statement.ContinueStatement;
import be.imgn.script.internal.syntax.Statement.DiscardStatement;
import be.imgn.script.internal.syntax.Statement.ExpressionStatement;
import be.imgn.script.internal.syntax.Statement.ForStatement;
import be.imgn.script.internal.syntax.Statement.IfStatement;
import be.imgn.script.internal.syntax.Statement.LoopName;
import be.imgn.script.internal.syntax.Statement.MatchStatement;
import be.imgn.script.internal.syntax.Statement.ReturnStatement;
import be.imgn.script.internal.syntax.Statement.VariableDeclaration;
import be.imgn.script.internal.syntax.Statement.WaitStatement;
import be.imgn.script.internal.syntax.Statement.WaitUntilStatement;
import be.imgn.script.internal.syntax.Statement.WhileStatement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// Turns a module's syntax tree into the [SyntaxNode] tree of the editor API (design 3.8), the syntax tree's stable
/// public form.
///
/// Each sealed hierarchy of syntax records has one exhaustive `switch`, so that a new record does not compile until
/// it is given a node. A record that wraps another as a statement or an expression (`IfStatement`,
/// `BlockExpression`) is the node of what it wraps, and the condition of an `if` arm that is an expression is that
/// expression. Names are [Kind#NAME] nodes. A node's span is its record's span, or else the union of its children's
/// (`IfArm`, `MapEntry`, a parameter). Children are sorted by where they start, since a record's components are not
/// always in source order (a type's methods come before its operator definitions).
public final class SyntaxTrees {

    private final SourceText source;

    private SyntaxTrees(SourceText source) {
        this.source = source;
    }

    /// Returns the tree of `syntax`, whose root spans the whole source.
    public static SyntaxNode of(ModuleSyntax syntax) {
        var trees = new SyntaxTrees(syntax.source());
        var root =
                trees.node(Kind.MODULE, null, new SourceSpan(0, syntax.source().length()));
        for (var item : syntax.items()) {
            root.add(trees.item(item, Role.ITEM));
        }
        return root.build();
    }

    private SyntaxNode item(TopLevelItem item, Role role) {
        return switch (item) {
            case Statement statement -> statement(statement, role);
            case FunctionDeclaration function -> function(function, role);
            case StructDeclaration struct ->
                node(Kind.STRUCT_DECLARATION, role, struct.span())
                        .flag(Flag.EXPORTED, struct.exported())
                        .flag(Flag.GLOBAL, struct.published())
                        .name(Role.NAME, struct.name(), struct.nameSpan())
                        .fields(struct.fields(), false)
                        .members(struct)
                        .build();
            case EnumDeclaration declaration -> {
                var node = node(Kind.ENUM_DECLARATION, role, declaration.span())
                        .flag(Flag.EXPORTED, declaration.exported())
                        .flag(Flag.GLOBAL, declaration.published())
                        .name(Role.NAME, declaration.name(), declaration.nameSpan());
                for (var variant : declaration.variants()) {
                    node.add(node(Kind.VARIANT_DECLARATION, Role.VARIANT, null)
                            .name(Role.NAME, variant.name(), variant.nameSpan())
                            .fields(variant.fields(), variant.form() == VariantForm.POSITIONAL)
                            .build());
                }
                yield node.members(declaration).build();
            }
            case ModuleImport moduleImport -> {
                var node = node(Kind.MODULE_IMPORT, role, moduleImport.span())
                        .name(Role.MODULE, moduleImport.moduleName(), moduleImport.moduleSpan());
                var alias = moduleImport.alias();
                var aliasSpan = moduleImport.aliasSpan();
                if (alias != null && aliasSpan != null) {
                    node.name(Role.ALIAS, alias, aliasSpan);
                }
                yield node.build();
            }
            case FromImport fromImport -> {
                var node = node(Kind.FROM_IMPORT, role, fromImport.span())
                        .name(Role.MODULE, fromImport.moduleName(), fromImport.moduleSpan());
                for (var name : fromImport.names()) {
                    node.name(Role.NAME, name.name(), name.span());
                }
                yield node.build();
            }
            case EventHandler handler ->
                node(Kind.EVENT_HANDLER, role, handler.span())
                        .name(Role.NAME, handler.path(), handler.pathSpan())
                        .lambdaParameters(handler.parameters())
                        .block(Role.BODY, handler.body())
                        .build();
        };
    }

    private SyntaxNode function(FunctionDeclaration function, Role role) {
        return node(Kind.FUNCTION_DECLARATION, role, function.span())
                .flag(Flag.EXPORTED, function.exported())
                .flag(Flag.GLOBAL, function.published())
                .flag(Flag.COROUTINE, function.coroutine())
                .name(Role.NAME, function.name(), function.nameSpan())
                .parameters(function.parameters())
                .type(Role.RESULT_TYPE, function.returnType())
                .block(Role.BODY, function.body())
                .build();
    }

    private SyntaxNode statement(Statement statement, Role role) {
        return switch (statement) {
            case ExpressionStatement _, DiscardStatement _, ReturnStatement _, BreakStatement _, ContinueStatement _ ->
                simpleStatement(statement, role);
            case VariableDeclaration variable ->
                node(Kind.VARIABLE_DECLARATION, role, variable.span())
                        .flag(Flag.EXPORTED, variable.exported())
                        .flag(Flag.GLOBAL, variable.published())
                        .flag(Flag.MUTABLE, variable.mutable())
                        .name(Role.NAME, variable.name(), variable.nameSpan())
                        .type(Role.TYPE, variable.type())
                        .expression(Role.VALUE, variable.initializer())
                        .build();
            case ConstantDeclaration constant ->
                node(Kind.CONSTANT_DECLARATION, role, constant.span())
                        .flag(Flag.EXPORTED, constant.exported())
                        .flag(Flag.GLOBAL, constant.published())
                        .name(Role.NAME, constant.name(), constant.nameSpan())
                        .type(Role.TYPE, constant.type())
                        .expression(Role.VALUE, constant.initializer())
                        .build();
            case Assignment assignment ->
                node(Kind.ASSIGNMENT, role, assignment.span())
                        .text(assignment.operator().text())
                        .expression(Role.TARGET, assignment.target())
                        .expression(Role.VALUE, assignment.value())
                        .build();
            case IfStatement ifStatement -> ifExpression(ifStatement.ifExpression(), role);
            case MatchStatement match -> match(match.match(), role);
            case WhileStatement loop ->
                node(Kind.WHILE_STATEMENT, role, loop.span())
                        .expression(Role.CONDITION, loop.condition())
                        .block(Role.BODY, loop.body())
                        .build();
            case ForStatement loop ->
                node(Kind.FOR_STATEMENT, role, loop.span())
                        .loopVariable(Role.INDEX, loop.index())
                        .loopVariable(Role.ELEMENT, loop.element())
                        .expression(Role.ITERABLE, loop.iterable())
                        .block(Role.BODY, loop.body())
                        .build();
            case WaitStatement wait ->
                node(Kind.WAIT_STATEMENT, role, wait.span())
                        .flag(Flag.TICKS, wait.ticks())
                        .expression(Role.OPERAND, wait.operand())
                        .build();
            case WaitUntilStatement wait ->
                node(Kind.WAIT_UNTIL_STATEMENT, role, wait.span())
                        .expression(Role.CONDITION, wait.condition())
                        .build();
            case BlockStatement block -> block(block.block(), role);
        };
    }

    /// Returns the node of a statement that is at most a value: an expression statement, a discard, a `return`, a
    /// `break` or a `continue`.
    private SyntaxNode simpleStatement(Statement statement, Role role) {
        return switch (statement) {
            case ExpressionStatement expression ->
                node(Kind.EXPRESSION_STATEMENT, role, expression.span())
                        .expression(Role.VALUE, expression.expression())
                        .build();
            case DiscardStatement discard ->
                node(Kind.DISCARD_STATEMENT, role, discard.span())
                        .expression(Role.VALUE, discard.value())
                        .build();
            case ReturnStatement returnStatement ->
                node(Kind.RETURN_STATEMENT, role, returnStatement.span())
                        .expression(Role.VALUE, returnStatement.value())
                        .build();
            case BreakStatement breakStatement ->
                node(Kind.BREAK_STATEMENT, role, breakStatement.span()).build();
            case ContinueStatement continueStatement ->
                node(Kind.CONTINUE_STATEMENT, role, continueStatement.span()).build();
            default -> throw new IllegalArgumentException("not a simple statement: " + statement);
        };
    }

    private SyntaxNode block(Block block, Role role) {
        var node = node(Kind.BLOCK, role, block.span());
        for (var statement : block.statements()) {
            node.add(statement(statement, Role.STATEMENT));
        }
        return node.expression(Role.VALUE, block.trailingExpression()).build();
    }

    private SyntaxNode expression(Expression expression, Role role) {
        return switch (expression) {
            case Expression.Literal literal -> literal(literal, role);
            case Expression.Operation operation -> operation(operation, role);
            case BlockExpression block -> block(block.block(), role);
            case IfExpression ifExpression -> ifExpression(ifExpression, role);
            case MatchExpression match -> match(match, role);
            case NameExpression _, ErrorExpression _, ParenthesizedExpression _, StartExpression _, WaitExpression _ ->
                simpleExpression(expression, role);
            case CallExpression _, NewExpression _, MemberAccess _, IndexExpression _ -> access(expression, role);
            case InterpolatedString string -> interpolatedString(string, role);
            case ConstructionExpression construction -> construction(construction, role);
            case ListLiteral _, MapLiteral _ -> collection(expression, role);
            case Lambda lambda ->
                node(Kind.LAMBDA, role, lambda.span())
                        .lambdaParameters(lambda.parameters())
                        .type(Role.RESULT_TYPE, lambda.resultType())
                        .expression(Role.BODY, lambda.body())
                        .build();
        };
    }

    private SyntaxNode literal(Expression.Literal literal, Role role) {
        return switch (literal) {
            case IntegerLiteral integer ->
                node(Kind.INTEGER_LITERAL, role, integer.span()).value(integer.value());
            case LongLiteral integer ->
                node(Kind.INTEGER_LITERAL, role, integer.span()).value(integer.value());
            case FloatLiteral number ->
                node(Kind.FLOAT_LITERAL, role, number.span()).value(number.value());
            case BooleanLiteral bool ->
                node(Kind.BOOLEAN_LITERAL, role, bool.span()).value(bool.value());
            case StringLiteral string ->
                node(Kind.STRING_LITERAL, role, string.span()).value(string.value());
            case NullLiteral nullLiteral ->
                node(Kind.NULL_LITERAL, role, nullLiteral.span()).build();
        };
    }

    private SyntaxNode operation(Expression.Operation operation, Role role) {
        return switch (operation) {
            case UnaryExpression unary ->
                node(Kind.UNARY_EXPRESSION, role, unary.span())
                        .text(unary.operator().text())
                        .expression(Role.OPERAND, unary.operand())
                        .build();
            case BinaryExpression binary ->
                node(Kind.BINARY_EXPRESSION, role, binary.span())
                        .text(binary.operator().text())
                        .expression(Role.LEFT, binary.left())
                        .expression(Role.RIGHT, binary.right())
                        .build();
            case RangeExpression range ->
                node(Kind.RANGE_EXPRESSION, role, range.span())
                        .flag(Flag.INCLUSIVE, range.inclusive())
                        .expression(Role.START, range.start())
                        .expression(Role.END, range.end())
                        .build();
        };
    }

    /// Returns the node of an expression that is at most one operand: a name, an error, a parenthesised expression,
    /// a `start` or a `wait`.
    private SyntaxNode simpleExpression(Expression expression, Role role) {
        return switch (expression) {
            case NameExpression name ->
                node(Kind.NAME_EXPRESSION, role, name.span()).text(name.name()).build();
            case ErrorExpression error ->
                node(Kind.ERROR_EXPRESSION, role, error.span()).build();
            case ParenthesizedExpression parenthesized ->
                node(Kind.PARENTHESIZED_EXPRESSION, role, parenthesized.span())
                        .expression(Role.VALUE, parenthesized.inner())
                        .build();
            case StartExpression start ->
                node(Kind.START_EXPRESSION, role, start.span())
                        .expression(Role.OPERAND, start.call())
                        .build();
            case WaitExpression wait ->
                node(Kind.WAIT_EXPRESSION, role, wait.span())
                        .expression(Role.OPERAND, wait.operand())
                        .build();
            default -> throw new IllegalArgumentException("not a simple expression: " + expression);
        };
    }

    /// Returns the node of a call, a `new`, a member access or an index expression.
    private SyntaxNode access(Expression expression, Role role) {
        return switch (expression) {
            case CallExpression call ->
                node(Kind.CALL_EXPRESSION, role, call.span())
                        .expression(Role.CALLEE, call.callee())
                        .expressions(Role.ARGUMENT, call.arguments())
                        .build();
            case NewExpression newExpression ->
                node(Kind.NEW_EXPRESSION, role, newExpression.span())
                        .add(node(Kind.NAMED_TYPE, Role.TYPE, newExpression.typeSpan())
                                .text(newExpression.typeName())
                                .build())
                        .expressions(Role.ARGUMENT, newExpression.arguments())
                        .build();
            case MemberAccess member ->
                node(Kind.MEMBER_ACCESS, role, member.span())
                        .expression(Role.RECEIVER, member.receiver())
                        .name(Role.NAME, member.name(), member.nameSpan())
                        .build();
            case IndexExpression index ->
                node(Kind.INDEX_EXPRESSION, role, index.span())
                        .expression(Role.RECEIVER, index.receiver())
                        .expression(Role.INDEX, index.index())
                        .build();
            default -> throw new IllegalArgumentException("not an access: " + expression);
        };
    }

    /// Returns the node of `string`: its pieces of text and its parts, each a [Role#PART].
    private SyntaxNode interpolatedString(InterpolatedString string, Role role) {
        var node = node(Kind.INTERPOLATED_STRING, role, string.span());
        for (var index = 0; index < string.pieces().size(); index++) {
            node.add(node(Kind.STRING_PART, Role.PART, string.pieceSpans().get(index))
                    .value(string.pieces().get(index)));
        }
        return node.expressions(Role.PART, string.parts()).build();
    }

    private SyntaxNode construction(ConstructionExpression construction, Role role) {
        var node = node(Kind.CONSTRUCTION_EXPRESSION, role, construction.span())
                .expression(Role.PATH, construction.path());
        for (var initializer : construction.initializers()) {
            node.add(node(Kind.FIELD_INITIALIZER, Role.FIELD, null)
                    .flag(Flag.SHORTHAND, initializer.value() == null)
                    .name(Role.NAME, initializer.name(), initializer.nameSpan())
                    .expression(Role.VALUE, initializer.value())
                    .build());
        }
        return node.build();
    }

    /// Returns the node of a list or a map literal.
    private SyntaxNode collection(Expression expression, Role role) {
        return switch (expression) {
            case ListLiteral list ->
                node(Kind.LIST_LITERAL, role, list.span())
                        .expressions(Role.ELEMENT, list.elements())
                        .build();
            case MapLiteral map -> {
                var node = node(Kind.MAP_LITERAL, role, map.span());
                for (var entry : map.entries()) {
                    node.add(node(Kind.MAP_ENTRY, Role.ENTRY, null)
                            .expression(Role.KEY, entry.key())
                            .expression(Role.VALUE, entry.value())
                            .build());
                }
                yield node.build();
            }
            default -> throw new IllegalArgumentException("not a collection literal: " + expression);
        };
    }

    private SyntaxNode ifExpression(IfExpression ifExpression, Role role) {
        var node = node(Kind.IF, role, ifExpression.span());
        for (var arm : ifExpression.arms()) {
            var armNode = node(Kind.IF_ARM, Role.ARM, null);
            switch (arm.condition()) {
                case IfCondition.BooleanCondition condition -> armNode.expression(Role.CONDITION, condition.head());
                case IfCondition.LetCondition condition ->
                    armNode.add(node(Kind.LET_CONDITION, Role.CONDITION, condition.span())
                            .pattern(Role.PATTERN, condition.pattern())
                            .expression(Role.SCRUTINEE, condition.head())
                            .build());
            }
            node.add(armNode.block(Role.BODY, arm.block()).build());
        }
        return node.block(Role.ELSE, ifExpression.elseBlock()).build();
    }

    private SyntaxNode match(MatchExpression match, Role role) {
        var node = node(Kind.MATCH, role, match.span()).expression(Role.SCRUTINEE, match.scrutinee());
        for (var arm : match.arms()) {
            node.add(node(Kind.MATCH_ARM, Role.ARM, arm.span())
                    .pattern(Role.PATTERN, arm.pattern())
                    .expression(Role.GUARD, arm.guard())
                    .expression(Role.BODY, arm.body())
                    .build());
        }
        return node.build();
    }

    private SyntaxNode pattern(Pattern pattern, Role role) {
        return switch (pattern) {
            case Pattern.ValuePattern value -> valuePattern(value, role);
            case Pattern.BindingPattern binding ->
                node(Kind.BINDING_PATTERN, role, binding.span())
                        .text(binding.name())
                        .build();
            case Pattern.WildcardPattern wildcard ->
                node(Kind.WILDCARD_PATTERN, role, wildcard.span()).build();
            case Pattern.TypePattern typePattern -> {
                var node = node(Kind.TYPE_PATTERN, role, typePattern.span()).type(Role.TYPE, typePattern.type());
                var binding = typePattern.binding();
                if (binding != null) {
                    // The binding is the last token of the pattern.
                    var end = typePattern.span().end();
                    node.name(Role.NAME, binding, new SourceSpan(end - binding.length(), end));
                }
                yield node.build();
            }
            case Pattern.PathPattern path ->
                node(Kind.PATH_PATTERN, role, path.span())
                        .text(String.join(".", path.path()))
                        .build();
            case Pattern.StructPattern struct -> {
                var node = node(Kind.STRUCT_PATTERN, role, struct.span())
                        .flag(Flag.REST, struct.rest())
                        .name(Role.PATH, String.join(".", struct.path()), struct.pathSpan());
                for (var field : struct.fields()) {
                    node.add(node(Kind.FIELD_PATTERN, Role.FIELD, null)
                            .flag(Flag.SHORTHAND, field.pattern() == null)
                            .name(Role.NAME, field.name(), field.nameSpan())
                            .pattern(Role.PATTERN, field.pattern())
                            .build());
                }
                yield node.build();
            }
            case Pattern.VariantPattern variant ->
                node(Kind.VARIANT_PATTERN, role, variant.span())
                        .name(Role.PATH, String.join(".", variant.path()), variant.pathSpan())
                        .patterns(Role.ARGUMENT, variant.arguments())
                        .build();
            case Pattern.AlternativePattern alternatives ->
                node(Kind.ALTERNATIVE_PATTERN, role, alternatives.span())
                        .patterns(Role.ALTERNATIVE, alternatives.alternatives())
                        .build();
        };
    }

    private SyntaxNode valuePattern(Pattern.ValuePattern pattern, Role role) {
        return switch (pattern) {
            case Pattern.LiteralPattern literal ->
                node(Kind.LITERAL_PATTERN, role, literal.span()).value(literal.value());
            case Pattern.NumericConstantPattern constant ->
                node(Kind.NUMERIC_CONSTANT_PATTERN, role, constant.span())
                        .text(constant.typeName() + "." + constant.constantName())
                        .flag(Flag.NEGATED, constant.negated())
                        .build();
            case Pattern.RangePattern range ->
                node(Kind.RANGE_PATTERN, role, range.span())
                        .flag(Flag.INCLUSIVE, range.inclusive())
                        .pattern(Role.START, range.low())
                        .pattern(Role.END, range.high())
                        .build();
            case Pattern.NullPattern nullPattern ->
                node(Kind.NULL_PATTERN, role, nullPattern.span()).build();
        };
    }

    private SyntaxNode type(TypeSyntax type, Role role) {
        return switch (type) {
            case TypeSyntax.Named named -> {
                var node = node(Kind.NAMED_TYPE, role, named.span())
                        .text(named.writtenName())
                        .flag(Flag.NULLABLE, named.nullable());
                for (var argument : named.arguments()) {
                    node.type(Role.TYPE_ARGUMENT, argument);
                }
                yield node.build();
            }
            case TypeSyntax.Empty empty ->
                node(Kind.EMPTY_TYPE, role, empty.span()).build();
            case TypeSyntax.Function function -> {
                var node = node(Kind.FUNCTION_TYPE, role, function.span()).flag(Flag.NULLABLE, function.nullable());
                for (var parameter : function.parameters()) {
                    node.type(Role.PARAMETER, parameter);
                }
                yield node.type(Role.RESULT_TYPE, function.result()).build();
            }
        };
    }

    private Node node(Kind kind, @Nullable Role role, @Nullable SourceSpan span) {
        return new Node(kind, role, span);
    }

    /// A node being built: its children, each added with its role, and its attributes.
    private final class Node {

        private final Kind kind;
        private final @Nullable Role role;
        private final @Nullable SourceSpan span;
        private final List<SyntaxNode> children = new ArrayList<>();
        private final EnumSet<Flag> flags = EnumSet.noneOf(Flag.class);
        private @Nullable String text;

        /// Starts a node spanning `span`, or what its children span if `null`.
        Node(Kind kind, @Nullable Role role, @Nullable SourceSpan span) {
            this.kind = kind;
            this.role = role;
            this.span = span;
        }

        Node add(SyntaxNode child) {
            children.add(child);
            return this;
        }

        Node flag(Flag flag, boolean set) {
            if (set) {
                flags.add(flag);
            }
            return this;
        }

        Node text(String written) {
            text = written;
            return this;
        }

        Node name(Role nameRole, String name, SourceSpan nameSpan) {
            return add(node(Kind.NAME, nameRole, nameSpan).text(name).build());
        }

        Node expression(Role childRole, @Nullable Expression expression) {
            return expression == null ? this : add(SyntaxTrees.this.expression(expression, childRole));
        }

        Node expressions(Role childRole, List<Expression> expressions) {
            expressions.forEach(expression -> expression(childRole, expression));
            return this;
        }

        Node type(Role childRole, @Nullable TypeSyntax type) {
            return type == null ? this : add(SyntaxTrees.this.type(type, childRole));
        }

        Node pattern(Role childRole, @Nullable Pattern pattern) {
            return pattern == null ? this : add(SyntaxTrees.this.pattern(pattern, childRole));
        }

        Node patterns(Role childRole, List<Pattern> patterns) {
            patterns.forEach(pattern -> pattern(childRole, pattern));
            return this;
        }

        Node block(Role childRole, @Nullable Block block) {
            return block == null ? this : add(SyntaxTrees.this.block(block, childRole));
        }

        Node parameters(List<Parameter> parameters) {
            parameters.forEach(parameter -> parameter(parameter.name(), parameter.nameSpan(), parameter.type()));
            return this;
        }

        Node lambdaParameters(List<LambdaParameter> parameters) {
            parameters.forEach(parameter -> parameter(parameter.name(), parameter.nameSpan(), parameter.type()));
            return this;
        }

        private void parameter(String name, SourceSpan nameSpan, @Nullable TypeSyntax type) {
            add(node(Kind.PARAMETER, Role.PARAMETER, null)
                    .name(Role.NAME, name, nameSpan)
                    .type(Role.TYPE, type)
                    .build());
        }

        /// Adds `fields`, without their names if they are `positional`, named by their position.
        Node fields(List<FieldDeclaration> fields, boolean positional) {
            for (var field : fields) {
                var node = node(Kind.FIELD_DECLARATION, Role.FIELD, null);
                if (!positional) {
                    node.name(Role.NAME, field.name(), field.nameSpan());
                }
                add(node.type(Role.TYPE, field.type())
                        .expression(Role.VALUE, field.defaultValue())
                        .build());
            }
            return this;
        }

        /// Adds the methods and the operator definitions of `type`.
        Node members(TypeDeclaration type) {
            type.methods().forEach(method -> add(function(method, Role.METHOD)));
            for (var operator : type.operators()) {
                add(node(Kind.OPERATOR_DECLARATION, Role.OPERATOR, operator.span())
                        .text(operator.symbol())
                        .parameters(operator.parameters())
                        .type(Role.RESULT_TYPE, operator.returnType())
                        .block(Role.BODY, operator.body())
                        .build());
            }
            return this;
        }

        Node loopVariable(Role childRole, @Nullable LoopName variable) {
            if (variable == null) {
                return this;
            }
            var node = node(Kind.LOOP_VARIABLE, childRole, variable.span()).flag(Flag.MUTABLE, variable.alias());
            var name = variable.name();
            if (name != null) {
                // The name is the last token of the variable, after its `var`.
                var end = variable.span().end();
                node.name(Role.NAME, name, new SourceSpan(end - name.length(), end));
            }
            return add(node.build());
        }

        /// Returns the leaf of a literal of value `value`.
        SyntaxNode value(Object value) {
            return new SyntaxNode(kind, role, source.locationOf(spanOrEmpty()), List.of(), null, value, flags);
        }

        SyntaxNode build() {
            children.sort(Comparator.comparingInt(child -> child.location().startOffset()));
            return new SyntaxNode(kind, role, source.locationOf(spanOrEmpty()), children, text, null, flags);
        }

        private SourceSpan spanOrEmpty() {
            if (span != null) {
                return span;
            }
            if (children.isEmpty()) {
                return SourceSpan.emptyAt(0);
            }
            var start = Integer.MAX_VALUE;
            var end = 0;
            for (var child : children) {
                start = Math.min(start, child.location().startOffset());
                end = Math.max(end, child.location().endOffset());
            }
            return new SourceSpan(start, end);
        }
    }
}
