package be.imgn.script.internal.syntax;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.syntax.Expression.BlockExpression;
import be.imgn.script.internal.syntax.Expression.ErrorExpression;
import be.imgn.script.internal.syntax.Expression.IfArm;
import be.imgn.script.internal.syntax.Expression.IfExpression;
import be.imgn.script.internal.syntax.Expression.LambdaParameter;
import be.imgn.script.internal.syntax.Expression.MatchArm;
import be.imgn.script.internal.syntax.Expression.MatchExpression;
import be.imgn.script.internal.syntax.Expression.NameExpression;
import be.imgn.script.internal.syntax.FunctionDeclaration.Parameter;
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
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/// Builds the syntax tree of a module from its tokens by recursive descent; [ExpressionParser] parses expressions.
///
/// Error recovery (design 8.2): a statement with a syntax error is reported once and dropped, and the parser skips to
/// the end of the statement (see [TokenStream#skipToStatementEnd()]). A declaration whose name parsed is kept, with an
/// erroneous initialiser, so that its name is still declared and its uses report nothing more. A missing `;` before a
/// token on a new line is reported and the next line is parsed normally.
public final class Parser {

    private static final Map<TokenKind, AssignmentOperator> ASSIGNMENT_OPERATORS_BY_TOKEN = Arrays.stream(
                    AssignmentOperator.values())
            .collect(Collectors.toUnmodifiableMap(AssignmentOperator::tokenKind, Function.identity()));

    /// The operators a type may define (milestone 4 design 5); the binder tells binary `-` from unary `-` by the
    /// number of parameters.
    private static final Set<TokenKind> DEFINABLE_OPERATORS = EnumSet.of(
            TokenKind.PLUS, TokenKind.MINUS, TokenKind.STAR, TokenKind.SLASH, TokenKind.PERCENT, TokenKind.LESS);

    /// How E0102 names what may follow `operator`.
    private static final String DEFINABLE_OPERATORS_DESCRIPTION = "'+', '-', '*', '/', '%' or '<'";

    /// How many tokens `export global` takes (milestone 6 design 7.2), against 1 for `export`.
    private static final int PUBLISHING_EXPORT_LENGTH = 2;

    private final SourceText source;
    private final TokenStream tokens;
    private final ExpressionParser expressions;
    private final PatternParser patterns;

    private Parser(SourceText source, List<Token> tokens, DiagnosticBag diagnostics) {
        this.source = source;
        this.tokens = new TokenStream(source, tokens, diagnostics);
        this.expressions = new ExpressionParser(this.tokens, this);
        this.patterns = new PatternParser(this.tokens, this);
    }

    /// Parses `tokens`, which must end with [TokenKind#END_OF_FILE], and reports syntax errors to `diagnostics`.
    public static ModuleSyntax parse(SourceText source, List<Token> tokens, DiagnosticBag diagnostics) {
        return new Parser(source, tokens, diagnostics).parseModule();
    }

    /// Parses `tokens` as a snippet (milestone 2 design 6.1): the contents of a block up to the end of the text, where
    /// a final expression without `;` is the trailing expression. `tokens` must end with [TokenKind#END_OF_FILE].
    public static SnippetSyntax parseSnippet(SourceText source, List<Token> tokens, DiagnosticBag diagnostics) {
        return new Parser(source, tokens, diagnostics).parseSnippetBody();
    }

    private ModuleSyntax parseModule() {
        var items = new ArrayList<TopLevelItem>();
        // Whether an item other than an import was met, after which an import is misplaced (E0117).
        var otherItemMet = false;
        while (!tokens.at(TokenKind.END_OF_FILE)) {
            var itemStart = tokens.position();
            var item = parseTopLevelItem(otherItemMet);
            otherItemMet |= !(item instanceof ImportDeclaration);
            if (tokens.abandoned()) {
                tokens.skipAbandonedItem(itemStart);
                // A function or type stays declared, so that its uses report nothing more.
                if (item instanceof FunctionDeclaration function) {
                    items.add(function.abandoned());
                } else if (item instanceof StructDeclaration struct) {
                    items.add(struct.abandoned());
                } else if (item instanceof EnumDeclaration declaration) {
                    items.add(declaration.abandoned());
                }
            } else if (item != null) {
                items.add(item);
            }
        }
        return new ModuleSyntax(source, items);
    }

    /// Parses the statements of a snippet like those of a block, with the end of the text in place of the `}`.
    private SnippetSyntax parseSnippetBody() {
        var start = tokens.current().span().start();
        var statements = new ArrayList<Statement>();
        Expression trailingExpression = null;
        while (!tokens.at(TokenKind.END_OF_FILE)) {
            var itemStart = tokens.position();
            var itemSpan = tokens.current().span();
            var statement = parseStatementWithRecovery(TokenKind.END_OF_FILE);
            if (tokens.abandoned()) {
                tokens.skipAbandonedItem(itemStart);
                continue;
            }
            var atEnd = tokens.at(TokenKind.END_OF_FILE);
            if (statement == null) {
                if (atEnd) {
                    // As in a block: the last item had an error, so the value is erroneous too, which silences it.
                    trailingExpression = new ErrorExpression(itemSpan);
                }
            } else if (atEnd && endsBlockWithValue(statement)) {
                trailingExpression = toTrailingExpression(statement);
            } else {
                statements.add(statement);
            }
        }
        var span = tokens.position() == 0
                ? SourceSpan.emptyAt(0)
                : new SourceSpan(start, tokens.previous().span().end());
        return new SnippetSyntax(source, new Block(statements, trailingExpression, span));
    }

    /// Parses an import, a function, type, constant or variable declaration, exported or not, an event handler,
    /// or a statement; returns `null` for an item dropped because of a syntax error. An import is reported if
    /// `afterOtherItems` (E0117) and kept, so that the names it binds report nothing more.
    private @Nullable TopLevelItem parseTopLevelItem(boolean afterOtherItems) {
        skipMisplacedExports();
        if (startsImport()) {
            return parseImportWithRecovery(afterOtherItems);
        }
        if (startsFunction() || tokens.at(TokenKind.ON_KEYWORD)) {
            return startsFunction() ? parseFunction() : parseEventHandler();
        }
        if (startsTypeDeclaration(TokenKind.STRUCT_KEYWORD) || startsTypeDeclaration(TokenKind.ENUM_KEYWORD)) {
            return startsTypeDeclaration(TokenKind.STRUCT_KEYWORD) ? parseStruct() : parseEnum();
        }
        // After an export, a constant or a variable follows: skipMisplacedExports left no other export.
        return tokens.at(TokenKind.EXPORT_KEYWORD)
                ? parseWithRecovery(this::parseExportedDeclaration)
                : parseStatementWithRecovery(null);
    }

    /// Reports each `export` before something that cannot be exported (E0108, milestone 6 design 6.1), such as
    /// a statement, and skips it: the item after it is parsed as if it were not there, since only the `export`
    /// is wrong. `export global` is reported and skipped as a whole.
    private void skipMisplacedExports() {
        while (tokens.at(TokenKind.EXPORT_KEYWORD) && !startsExportableDeclaration()) {
            var enclosingState = tokens.beginStatement();
            try {
                var global = tokens.peek(1).kind() == TokenKind.GLOBAL_KEYWORD;
                var span = global
                        ? tokens.current().span().to(tokens.peek(1).span())
                        : tokens.current().span();
                tokens.report(DiagnosticCode.ONLY_DECLARATIONS_EXPORTED, span);
                tokens.advance();
                if (global) {
                    tokens.advance();
                }
            } finally {
                tokens.endStatement(enclosingState);
            }
        }
    }

    /// Returns whether the current `export` or `export global` is followed by a declaration that can be exported:
    /// `fn`, `coroutine`, `struct`, `enum`, `const`, `let` or `var`, but not `let _`, which declares nothing.
    private boolean startsExportableDeclaration() {
        var length = exportLength();
        return switch (tokens.peek(length).kind()) {
            case FN_KEYWORD, COROUTINE_KEYWORD, STRUCT_KEYWORD, ENUM_KEYWORD, CONST_KEYWORD, VAR_KEYWORD -> true;
            case LET_KEYWORD -> tokens.peek(length + 1).kind() != TokenKind.UNDERSCORE;
            default -> false;
        };
    }

    /// Parses an exported or published constant or module variable, `export const`, `export let`, `export var`,
    /// or the same after `export global` (milestone 6 design 7.2), from its `export`.
    private Statement parseExportedDeclaration() {
        var published = exportLength() == PUBLISHING_EXPORT_LENGTH;
        var export = tokens.advance();
        if (published) {
            tokens.advance();
        }
        return parseDeclaration(export, published);
    }

    /// Returns how many tokens the `export` or `export global` at the current token takes: 0 if there is none.
    private int exportLength() {
        if (!tokens.at(TokenKind.EXPORT_KEYWORD)) {
            return 0;
        }
        return tokens.peek(1).kind() == TokenKind.GLOBAL_KEYWORD ? PUBLISHING_EXPORT_LENGTH : 1;
    }

    /// Returns whether the current token starts an import (milestone 6 design 6.2): `import` or `from`.
    private boolean startsImport() {
        return tokens.at(TokenKind.IMPORT_KEYWORD) || tokens.at(TokenKind.FROM_KEYWORD);
    }

    /// Parses an import with its own error state, skipping the rest of it after a syntax error; returns `null` for
    /// an import dropped because of one. An import that parses is reported if `misplaced` (E0117): after another
    /// item of a module, or in a block or a snippet.
    private @Nullable ImportDeclaration parseImportWithRecovery(boolean misplaced) {
        var enclosingState = tokens.beginStatement();
        try {
            var start = tokens.position();
            var item = parseImport();
            if (tokens.statementHasError()) {
                if (!tokens.abandoned() && !endedStatement(start)) {
                    tokens.skipToStatementEnd();
                }
                return null;
            }
            if (misplaced) {
                tokens.report(DiagnosticCode.IMPORT_AFTER_OTHER_ITEMS, item.span());
            }
            return item;
        } finally {
            tokens.endStatement(enclosingState);
        }
    }

    /// Parses `import m;`, `import m as n;` or `from m import a, b;` from its first keyword, `m` a module path
    /// (`monsters.skeleton`).
    private ImportDeclaration parseImport() {
        var keyword = tokens.advance();
        var module = parseModulePath();
        if (keyword.kind() == TokenKind.FROM_KEYWORD) {
            tokens.expect(TokenKind.IMPORT_KEYWORD);
            var names = new ArrayList<ImportDeclaration.ImportedName>();
            do {
                if (!names.isEmpty()) {
                    tokens.advance();
                }
                var name = tokens.expect(TokenKind.IDENTIFIER);
                names.add(new ImportDeclaration.ImportedName(name.text(), name.span()));
            } while (tokens.at(TokenKind.COMMA) && !tokens.statementHasError());
            var end = expectStatementEnd();
            return new ImportDeclaration.FromImport(
                    module.name(), module.span(), names, keyword.span().to(end));
        }
        String alias = null;
        SourceSpan aliasSpan = null;
        if (tokens.at(TokenKind.AS_KEYWORD)) {
            tokens.advance();
            var aliasToken = tokens.expect(TokenKind.IDENTIFIER);
            alias = aliasToken.text();
            aliasSpan = aliasToken.span();
        }
        var end = expectStatementEnd();
        return new ImportDeclaration.ModuleImport(
                module.name(),
                module.span(),
                module.lastSegmentSpan(),
                alias,
                aliasSpan,
                keyword.span().to(end));
    }

    /// Parses the path of an imported module, `m` or `monsters.skeleton`: identifiers separated by `.`.
    private ModulePath parseModulePath() {
        var first = tokens.expect(TokenKind.IDENTIFIER);
        var name = new StringBuilder(first.text());
        var last = first;
        while (tokens.at(TokenKind.DOT) && !tokens.statementHasError()) {
            tokens.advance();
            last = tokens.expect(TokenKind.IDENTIFIER);
            name.append('.').append(last.text());
        }
        return new ModulePath(name.toString(), first.span().to(last.span()), last.span());
    }

    /// Returns whether the current token starts a type declaration introduced by `keyword`: `keyword`, or `export`
    /// or `export global` then `keyword`.
    private boolean startsTypeDeclaration(TokenKind keyword) {
        return tokens.at(keyword)
                || (tokens.at(TokenKind.EXPORT_KEYWORD)
                        && tokens.peek(exportLength()).kind() == keyword);
    }

    /// Parses a struct declaration at the top level (milestone 4 design 1.1), exported or not, with its own
    /// error state. A declaration whose body has a syntax error is kept, marked as broken, with the fields
    /// parsed before the error; a declaration without a name is skipped and dropped.
    private @Nullable StructDeclaration parseStruct() {
        var enclosingState = tokens.beginStatement();
        try {
            var exportLength = exportLength();
            var exported = exportLength > 0;
            var published = exportLength == PUBLISHING_EXPORT_LENGTH;
            var first = tokens.current();
            for (var skipped = 0; skipped <= exportLength; skipped++) {
                tokens.advance();
            }
            var name = tokens.expect(TokenKind.IDENTIFIER);
            if (name.kind() != TokenKind.IDENTIFIER) {
                tokens.skipBracedDeclaration();
                return null;
            }
            var fields = new ArrayList<FieldDeclaration>();
            var methods = new ArrayList<FunctionDeclaration>();
            var operators = new ArrayList<OperatorDeclaration>();
            var end = parseTypeBody(() -> parseFields(fields), methods, operators);
            var broken = tokens.statementHasError();
            if (!broken && fields.isEmpty()) {
                tokens.report(DiagnosticCode.TYPE_WITHOUT_MEMBERS, name.span(), name.text(), "field");
            }
            return new StructDeclaration(
                    exported,
                    published,
                    name.text(),
                    name.span(),
                    fields,
                    methods,
                    operators,
                    broken,
                    first.span().to(end));
        } finally {
            tokens.endStatement(enclosingState);
        }
    }

    /// Parses a sum type declaration at the top level (milestone 4 design 2.1), as [#parseStruct()] parses a struct:
    /// its variants, then its methods.
    private @Nullable EnumDeclaration parseEnum() {
        var enclosingState = tokens.beginStatement();
        try {
            var exportLength = exportLength();
            var exported = exportLength > 0;
            var published = exportLength == PUBLISHING_EXPORT_LENGTH;
            var first = tokens.current();
            for (var skipped = 0; skipped <= exportLength; skipped++) {
                tokens.advance();
            }
            var name = tokens.expect(TokenKind.IDENTIFIER);
            if (name.kind() != TokenKind.IDENTIFIER) {
                tokens.skipBracedDeclaration();
                return null;
            }
            var variants = new ArrayList<VariantDeclaration>();
            var methods = new ArrayList<FunctionDeclaration>();
            var operators = new ArrayList<OperatorDeclaration>();
            var end = parseTypeBody(() -> parseVariants(variants), methods, operators);
            var broken = tokens.statementHasError();
            if (!broken && variants.isEmpty()) {
                tokens.report(DiagnosticCode.TYPE_WITHOUT_MEMBERS, name.span(), name.text(), "variant");
            }
            return new EnumDeclaration(
                    exported,
                    published,
                    name.text(),
                    name.span(),
                    variants,
                    methods,
                    operators,
                    broken,
                    first.span().to(end));
        } finally {
            tokens.endStatement(enclosingState);
        }
    }

    /// Parses the body of a type declaration, `{ members fn method(self) { ... } operator +(...) -> T { ... } }`:
    /// its members with `parseMembers` (a struct's fields or a sum type's variants), then its methods and
    /// operator definitions (milestone 4 design 1.5, 5), adding them to `methods` and `operators`; returns the span
    /// of the body's last token. After a syntax error, which the caller sees in the statement state, the rest of
    /// the body is skipped; a method or an operator reports its own errors and is kept as [#parseFunction()] keeps
    /// a function.
    private SourceSpan parseTypeBody(
            Runnable parseMembers, List<FunctionDeclaration> methods, List<OperatorDeclaration> operators) {
        if (!tokens.at(TokenKind.LEFT_BRACE)) {
            tokens.reportExpected(TokenKind.LEFT_BRACE);
            tokens.skipBracedDeclaration();
            return tokens.previous().span();
        }
        tokens.advance();
        parseMembers.run();
        if (!tokens.statementHasError()) {
            parseMethodsAndOperators(methods, operators);
        }
        if (!tokens.statementHasError() && tokens.at(TokenKind.RIGHT_BRACE)) {
            return tokens.advance().span();
        }
        if (tokens.abandoned()) {
            // The parser skips the whole item.
            return tokens.previous().span();
        }
        tokens.reportExpected(TokenKind.RIGHT_BRACE);
        tokens.skipRestOfBody();
        return tokens.previous().span();
    }

    /// Returns whether the parser stands at the end of the members of a type body: its `}`, its first method or
    /// operator definition, or the end of the text.
    private boolean atEndOfMembers() {
        return tokens.at(TokenKind.RIGHT_BRACE)
                || tokens.at(TokenKind.FN_KEYWORD)
                || tokens.at(TokenKind.OPERATOR_KEYWORD)
                || tokens.at(TokenKind.END_OF_FILE)
                || tokens.abandoned();
    }

    /// Parses the fields of a struct body, separated by `,` with an optional trailing comma, up to its `}` or its
    /// first method; stops at the first syntax error.
    private void parseFields(List<FieldDeclaration> fields) {
        while (!atEndOfMembers()) {
            var field = parseField();
            if (field == null) {
                return;
            }
            fields.add(field);
            if (!tokens.at(TokenKind.COMMA)) {
                return;
            }
            tokens.advance();
        }
    }

    /// Parses the variants of a sum type body, separated by `,` with an optional trailing comma, up to its `}` or
    /// its first method; stops at the first syntax error.
    private void parseVariants(List<VariantDeclaration> variants) {
        while (!atEndOfMembers()) {
            var variant = parseVariant();
            if (variant == null) {
                return;
            }
            variants.add(variant);
            if (!tokens.at(TokenKind.COMMA)) {
                return;
            }
            tokens.advance();
        }
    }

    /// Parses a variant: `Name`, `Name { field: type, ... }` or `Name(type, ...)`, each list with at least one
    /// element and an optional trailing comma; returns `null` after a syntax error.
    private @Nullable VariantDeclaration parseVariant() {
        var name = tokens.expect(TokenKind.IDENTIFIER);
        if (name.kind() != TokenKind.IDENTIFIER) {
            return null;
        }
        var fields = new ArrayList<FieldDeclaration>();
        var form = VariantForm.UNIT;
        if (tokens.at(TokenKind.LEFT_BRACE)) {
            form = VariantForm.NAMED;
            parseVariantFields(TokenKind.RIGHT_BRACE, () -> parseNamedVariantField(fields));
        } else if (tokens.at(TokenKind.LEFT_PARENTHESIS)) {
            form = VariantForm.POSITIONAL;
            parseVariantFields(TokenKind.RIGHT_PARENTHESIS, () -> parsePositionalVariantField(fields));
        }
        return tokens.statementHasError() ? null : new VariantDeclaration(name.text(), name.span(), form, fields);
    }

    /// Parses the fields of a variant from its opening bracket, where the parser stands, to `closing`: one or more
    /// with `parseField`, which returns whether it parsed one, separated by `,` with an optional trailing comma;
    /// after a syntax error, skips the rest of the fields.
    private void parseVariantFields(TokenKind closing, BooleanSupplier parseField) {
        var opening = tokens.advance().kind();
        while (parseField.getAsBoolean() && tokens.at(TokenKind.COMMA)) {
            tokens.advance();
            if (tokens.at(closing)) {
                break;
            }
        }
        if (!tokens.statementHasError()) {
            tokens.expect(closing);
        }
        if (tokens.statementHasError()) {
            skipPastClosing(opening, closing);
        }
    }

    /// After a syntax error inside a variant's fields: skips past the `closing` bracket that closes them, matching
    /// the `opening` brackets met on the way, so that the rest of the body resumes at its own level; stops at a
    /// declaration in the first column of a line.
    private void skipPastClosing(TokenKind opening, TokenKind closing) {
        var depth = 0;
        while (!tokens.at(TokenKind.END_OF_FILE) && !tokens.atDeclarationInFirstColumn()) {
            var kind = tokens.advance().kind();
            if (kind == opening) {
                depth++;
            } else if (kind == closing) {
                if (depth == 0) {
                    return;
                }
                depth--;
            }
        }
    }

    /// Parses `name: type`, a field of a variant, which has no default, into `fields`; returns whether it parsed one.
    private boolean parseNamedVariantField(List<FieldDeclaration> fields) {
        var name = tokens.expect(TokenKind.IDENTIFIER);
        if (name.kind() != TokenKind.IDENTIFIER) {
            return false;
        }
        tokens.expect(TokenKind.COLON);
        var type = tokens.statementHasError() ? null : parseType();
        if (type == null) {
            return false;
        }
        fields.add(new FieldDeclaration(name.text(), name.span(), type, null));
        return true;
    }

    /// Parses the type of a positional field of a variant into `fields`, named by its position; returns whether it
    /// parsed one.
    private boolean parsePositionalVariantField(List<FieldDeclaration> fields) {
        var type = parseType();
        if (type == null) {
            return false;
        }
        fields.add(new FieldDeclaration(Integer.toString(fields.size()), type.span(), type, null));
        return true;
    }

    /// Parses the methods and operator definitions of a type body, each with its own error state, so that an error
    /// in one leaves the type and the others intact. A `fn` in the first column of a line is not a method but the
    /// next top-level function, after a type missing its `}`, as it ends a block missing its `}`.
    private void parseMethodsAndOperators(List<FunctionDeclaration> methods, List<OperatorDeclaration> operators) {
        while (atMethodOrOperator()) {
            if (tokens.at(TokenKind.OPERATOR_KEYWORD)) {
                var operator = parseOperator();
                if (operator != null) {
                    operators.add(operator);
                }
            } else {
                var method = parseFunction();
                if (method != null) {
                    methods.add(method);
                }
            }
        }
    }

    private boolean atMethodOrOperator() {
        if (tokens.abandoned()) {
            return false;
        }
        var atMethod = tokens.at(TokenKind.FN_KEYWORD) && !tokens.atDeclarationInFirstColumn();
        return atMethod || tokens.at(TokenKind.OPERATOR_KEYWORD);
    }

    /// Parses an operator definition, `operator +(self, other: Money) -> Money { ... }` (milestone 4 design 5), with
    /// its own error state. A header with a syntax error after the operator keeps the definition, marked as broken,
    /// as [#parseFunction()] keeps a function; a definition of an operator that cannot be defined is dropped, its
    /// body still parsed.
    private @Nullable OperatorDeclaration parseOperator() {
        var enclosingState = tokens.beginStatement();
        try {
            var keyword = tokens.advance();
            var operator = tokens.current();
            var definable = DEFINABLE_OPERATORS.contains(operator.kind());
            if (definable) {
                tokens.advance();
            } else {
                tokens.report(
                        DiagnosticCode.EXPECTED_TOKEN,
                        SourceSpan.emptyAt(keyword.span().end()),
                        DEFINABLE_OPERATORS_DESCRIPTION,
                        operator.describe());
            }
            var parameters = definable ? parseParameters() : List.<Parameter>of();
            TypeSyntax returnType = null;
            if (!tokens.statementHasError() && tokens.expect(TokenKind.ARROW).kind() == TokenKind.ARROW) {
                returnType = parseType();
            }
            var broken = tokens.statementHasError();
            var body = parseBodyAfterHeader(broken);
            if (!definable) {
                return null;
            }
            return new OperatorDeclaration(
                    operator.kind(),
                    keyword.span().to(operator.span()),
                    parameters,
                    returnType,
                    body,
                    broken,
                    keyword.span().to(body.span()));
        } finally {
            tokens.endStatement(enclosingState);
        }
    }

    /// Parses the body of a function or operator after its header, `broken` when the header had a syntax error:
    /// parsing then resumes at the body's `{`, or at the next line that starts a declaration, which leaves the body
    /// empty (design 8.2). The body's own errors are reported whatever happened in the header.
    private Block parseBodyAfterHeader(boolean broken) {
        if (broken) {
            tokens.skipToFunctionBody();
        }
        tokens.clearStatementError();
        return broken && !tokens.at(TokenKind.LEFT_BRACE)
                ? new Block(
                        List.of(),
                        null,
                        SourceSpan.emptyAt(tokens.previous().span().end()))
                : parseBlock();
    }

    /// Parses `name: type`, optionally followed by `= default`; returns `null` after a syntax error.
    private @Nullable FieldDeclaration parseField() {
        var name = tokens.expect(TokenKind.IDENTIFIER);
        if (name.kind() != TokenKind.IDENTIFIER) {
            return null;
        }
        tokens.expect(TokenKind.COLON);
        var type = tokens.statementHasError() ? null : parseType();
        if (type == null) {
            return null;
        }
        Expression defaultValue = null;
        if (tokens.at(TokenKind.EQUAL)) {
            tokens.advance();
            defaultValue = expressions.parseExpression();
        }
        return tokens.statementHasError() ? null : new FieldDeclaration(name.text(), name.span(), type, defaultValue);
    }

    /// Parses an event handler, `on path(parameters) { body }` (milestone 6 design 9.2), with its own error
    /// state. A header with a syntax error after the path keeps the handler, marked as broken, as a function's
    /// does; a handler without a path is dropped.
    private @Nullable EventHandler parseEventHandler() {
        var enclosingState = tokens.beginStatement();
        try {
            var keyword = tokens.advance();
            var first = tokens.expect(TokenKind.IDENTIFIER);
            if (first.kind() != TokenKind.IDENTIFIER) {
                return null;
            }
            var path = new StringBuilder(first.text());
            var pathSpan = first.span();
            while (tokens.at(TokenKind.DOT) && !tokens.statementHasError()) {
                tokens.advance();
                var segment = tokens.expect(TokenKind.IDENTIFIER);
                path.append('.').append(segment.text());
                pathSpan = pathSpan.to(segment.span());
            }
            List<LambdaParameter> parameters = List.of();
            if (!tokens.statementHasError()
                    && tokens.expect(TokenKind.LEFT_PARENTHESIS).kind() == TokenKind.LEFT_PARENTHESIS) {
                var parsed = expressions.parseLambdaParameters();
                parameters = parsed == null ? List.of() : parsed;
            }
            var broken = tokens.statementHasError();
            var body = parseBodyAfterHeader(broken);
            return new EventHandler(
                    path.toString(),
                    pathSpan,
                    parameters,
                    body,
                    broken,
                    keyword.span().to(body.span()));
        } finally {
            tokens.endStatement(enclosingState);
        }
    }

    /// Returns whether the current token starts a function declaration: `fn` not followed by `(`, which starts a
    /// lambda, or `coroutine fn` (milestone 10 design 2.1), either after `export` or `export global`.
    private boolean startsFunction() {
        if (tokens.at(TokenKind.FN_KEYWORD)) {
            return !startsLambda();
        }
        var keyword = tokens.peek(exportLength()).kind();
        return keyword == TokenKind.COROUTINE_KEYWORD
                || (tokens.at(TokenKind.EXPORT_KEYWORD) && keyword == TokenKind.FN_KEYWORD);
    }

    /// Returns whether the current token is the `fn` of a lambda: `fn(` (milestone 6 design 1.2 rule 4).
    boolean startsLambda() {
        return tokens.at(TokenKind.FN_KEYWORD) && tokens.peek(1).kind() == TokenKind.LEFT_PARENTHESIS;
    }

    /// Parses a function declaration at the top level, with its own error state. A header with a syntax error after
    /// the name keeps the declaration, marked as broken, and parsing resumes at the body's `{` or at the next line
    /// that starts a declaration (design 8.2); a declaration without a name is dropped.
    private @Nullable FunctionDeclaration parseFunction() {
        var enclosingState = tokens.beginStatement();
        try {
            var first = tokens.current();
            var exportLength = exportLength();
            var exported = exportLength > 0;
            var published = exportLength == PUBLISHING_EXPORT_LENGTH;
            for (var skipped = 0; skipped < exportLength; skipped++) {
                tokens.advance();
            }
            var coroutine = tokens.at(TokenKind.COROUTINE_KEYWORD);
            if (coroutine) {
                tokens.advance();
                tokens.expect(TokenKind.FN_KEYWORD);
            } else {
                tokens.advance();
            }
            var name = tokens.expect(TokenKind.IDENTIFIER);
            var parameters = name.kind() == TokenKind.IDENTIFIER ? parseParameters() : List.<Parameter>of();
            TypeSyntax returnType = null;
            if (!tokens.statementHasError() && tokens.at(TokenKind.ARROW)) {
                tokens.advance();
                returnType = parseType();
            }
            var broken = tokens.statementHasError();
            var body = parseBodyAfterHeader(broken);
            if (name.kind() != TokenKind.IDENTIFIER) {
                return null;
            }
            return new FunctionDeclaration(
                    exported,
                    published,
                    coroutine,
                    name.text(),
                    name.span(),
                    parameters,
                    returnType,
                    body,
                    broken,
                    first.span().to(body.span()));
        } finally {
            tokens.endStatement(enclosingState);
        }
    }

    /// Parses `(name: type, ...)`, where any parameter may be `self` without a type (milestone 4 design 1.5: the
    /// binder checks where it may stand); stops at the first syntax error, which the caller sees in the statement
    /// state.
    private List<Parameter> parseParameters() {
        var parameters = new ArrayList<Parameter>();
        if (tokens.expect(TokenKind.LEFT_PARENTHESIS).kind() != TokenKind.LEFT_PARENTHESIS) {
            return parameters;
        }
        while (!tokens.at(TokenKind.RIGHT_PARENTHESIS) && !tokens.statementHasError()) {
            var parameter = parseParameter();
            if (parameter == null) {
                return parameters;
            }
            parameters.add(parameter);
            if (!tokens.at(TokenKind.COMMA)) {
                break;
            }
            tokens.advance();
        }
        tokens.expect(TokenKind.RIGHT_PARENTHESIS);
        return parameters;
    }

    /// Parses `name: type` or `self`; returns `null` after a syntax error.
    private @Nullable Parameter parseParameter() {
        if (tokens.at(TokenKind.SELF_KEYWORD)) {
            var self = tokens.advance();
            return new Parameter(Parameter.SELF, self.span(), null);
        }
        var name = tokens.expect(TokenKind.IDENTIFIER);
        tokens.expect(TokenKind.COLON);
        var type = parseType();
        if (type == null || tokens.statementHasError()) {
            return null;
        }
        return new Parameter(name.text(), name.span(), type);
    }

    /// Parses a statement with its own error state; returns `null` for a statement dropped because of a syntax
    /// error.
    ///
    /// @param blockEnd the token that ends the enclosing block (`}`, or the end of the text in a snippet), before
    ///     which an expression without `;` is the block's trailing expression rather than a statement missing its
    ///     `;`; `null` at the top level of a module
    private @Nullable Statement parseStatementWithRecovery(@Nullable TokenKind blockEnd) {
        return parseWithRecovery(() -> parseStatement(blockEnd));
    }

    /// Parses a statement with `parser` and its own error state, recovering as
    /// [#parseStatementWithRecovery(TokenKind)] does; returns `null` for a statement dropped because of a
    /// syntax error.
    private @Nullable Statement parseWithRecovery(Supplier<Statement> parser) {
        var enclosingState = tokens.beginStatement();
        try {
            var start = tokens.position();
            var statement = parser.get();
            var hasError = tokens.statementHasError();
            if (hasError && !tokens.abandoned() && !endedStatement(start)) {
                tokens.skipToStatementEnd();
            }
            if (tokens.position() == start && !tokens.abandoned()) {
                // A token no statement can start with, already reported: skip it and the rest of its statement, so that
                // `return 1;` gives one error rather than a second one for `1;`.
                var skipped = tokens.advance();
                if (skipped.kind() != TokenKind.SEMICOLON && skipped.kind() != TokenKind.RIGHT_BRACE) {
                    tokens.skipToStatementEnd();
                }
            }
            return hasError && !keepsAfterError(statement) ? null : statement;
        } finally {
            tokens.endStatement(enclosingState);
        }
    }

    /// Returns whether `statement`, which has a syntax error, is still kept: a declaration, whose name later
    /// statements use, and a `return` with a value, whose path ends there.
    private static boolean keepsAfterError(Statement statement) {
        return statement instanceof VariableDeclaration
                || (statement instanceof ReturnStatement(var value, var _) && value != null);
    }

    /// Returns whether the statement that started at `start` ended with its own `;` or `}`, so that no skipping is
    /// needed after an error inside it.
    private boolean endedStatement(int start) {
        var last = tokens.previous().kind();
        return tokens.position() > start && (last == TokenKind.SEMICOLON || last == TokenKind.RIGHT_BRACE);
    }

    private Statement parseStatement(@Nullable TokenKind blockEnd) {
        return switch (tokens.currentKind()) {
            case CONST_KEYWORD, LET_KEYWORD, VAR_KEYWORD -> parseDeclaration(null, false);
            case IF_KEYWORD -> new IfStatement(parseIf());
            case MATCH_KEYWORD -> new MatchStatement(parseMatch());
            case WHILE_KEYWORD -> parseWhile();
            case FOR_KEYWORD -> parseFor();
            case BREAK_KEYWORD, CONTINUE_KEYWORD -> parseJump();
            case RETURN_KEYWORD -> parseReturn();
            case FN_KEYWORD, COROUTINE_KEYWORD, EXPORT_KEYWORD -> parseStatementStartingWithFn(blockEnd);
            case WAIT_KEYWORD -> parseWait();
            case STRUCT_KEYWORD, ENUM_KEYWORD, IMPORT_KEYWORD, FROM_KEYWORD, ON_KEYWORD -> parseMisplacedItem();
            case LEFT_BRACE -> new BlockStatement(parseBlock());
            default -> parseExpressionOrAssignment(blockEnd);
        };
    }

    /// Parses a type declaration, an event handler or an import where only a statement can stand, and reports
    /// it.
    private Statement parseMisplacedItem() {
        if (tokens.at(TokenKind.ON_KEYWORD)) {
            return parseMisplacedHandler();
        }
        return tokens.at(TokenKind.STRUCT_KEYWORD) || tokens.at(TokenKind.ENUM_KEYWORD)
                ? parseMisplacedType()
                : parseMisplacedImport();
    }

    /// Parses a `const`, `let` or `var` declaration, or `let _ = value;`, from its keyword; `export` is the
    /// `export` before it, `null` if there is none, and `published` whether `global` followed it.
    private Statement parseDeclaration(@Nullable Token export, boolean published) {
        var keyword = tokens.advance();
        var first = export == null ? keyword : export;
        var exported = export != null;
        if (keyword.kind() == TokenKind.LET_KEYWORD && tokens.at(TokenKind.UNDERSCORE)) {
            return parseDiscard(keyword);
        }
        var name = tokens.expect(TokenKind.IDENTIFIER);
        if (name.kind() != TokenKind.IDENTIFIER) {
            return erroneousStatement(first.span());
        }
        TypeSyntax type = null;
        if (tokens.at(TokenKind.COLON)) {
            tokens.advance();
            type = parseType();
        }
        tokens.expect(TokenKind.EQUAL);
        var initializer = expressions.parseExpression();
        var end = expectStatementEnd();
        if (tokens.statementHasError()) {
            initializer = new ErrorExpression(initializer.span());
        }
        var span = first.span().to(end);
        if (keyword.kind() == TokenKind.CONST_KEYWORD) {
            return new ConstantDeclaration(exported, published, name.text(), name.span(), type, initializer, span);
        }
        var mutable = keyword.kind() == TokenKind.VAR_KEYWORD;
        return new VariableDeclaration(exported, published, mutable, name.text(), name.span(), type, initializer, span);
    }

    /// Parses `let _ = value;` after its `let` (milestone 4 design 3.3): `_` names no variable and takes no type.
    private Statement parseDiscard(Token keyword) {
        tokens.advance();
        tokens.expect(TokenKind.EQUAL);
        var value = expressions.parseExpression();
        var end = expectStatementEnd();
        if (tokens.statementHasError()) {
            value = new ErrorExpression(value.span());
        }
        return new DiscardStatement(value, keyword.span().to(end));
    }

    /// Parses a type (milestone 4 design 1.1): `()`, a function type (milestone 6 design 1.1), whose `fn` is
    /// followed by `(`, so that a declaration after a broken header still starts a declaration, or a name
    /// with optional type arguments between `<` and `>`, optionally followed by `?`. Returns `null` after a
    /// syntax error. Type arguments and the parameters of function types nest at most as deeply as the nesting
    /// limit allows.
    @Nullable
    TypeSyntax parseType() {
        if (tokens.at(TokenKind.FN_KEYWORD) && tokens.peek(1).kind() == TokenKind.LEFT_PARENTHESIS) {
            return parseFunctionType();
        }
        if (tokens.at(TokenKind.LEFT_PARENTHESIS)) {
            var opening = tokens.advance();
            var closing = tokens.expect(TokenKind.RIGHT_PARENTHESIS);
            return closing.kind() == TokenKind.RIGHT_PARENTHESIS
                    ? new TypeSyntax.Empty(opening.span().to(closing.span()))
                    : null;
        }
        return parseNamedType();
    }

    /// Parses a named type, alone or after the name of a module and a `.` (milestone 6 design 6.2), with optional
    /// type arguments, optionally followed by `?`, or returns `null` after a syntax error.
    private @Nullable TypeSyntax parseNamedType() {
        var first = tokens.expect(TokenKind.IDENTIFIER);
        if (first.kind() != TokenKind.IDENTIFIER) {
            return null;
        }
        String module = null;
        var name = first;
        if (tokens.at(TokenKind.DOT)) {
            tokens.advance();
            name = tokens.expect(TokenKind.IDENTIFIER);
            if (name.kind() != TokenKind.IDENTIFIER) {
                return null;
            }
            module = first.text();
        }
        var arguments = new ArrayList<TypeSyntax>();
        var end = name.span();
        if (tokens.at(TokenKind.LESS)) {
            var closing = parseTypeArguments(arguments);
            if (closing == null) {
                return null;
            }
            end = closing;
        }
        var nullable = tokens.at(TokenKind.QUESTION);
        if (nullable) {
            end = tokens.advance().span();
        }
        return new TypeSyntax.Named(
                module, name.text(), arguments, nullable, first.span().to(end));
    }

    /// Parses `fn(type, ...)`, then an optional `?`, which the resolver rejects (E0253), then an optional `->
    /// type`, which binds to the right since its type may itself be a function type. Returns `null` after a
    /// syntax error.
    private @Nullable TypeSyntax parseFunctionType() {
        var keyword = tokens.advance();
        var parameters = new ArrayList<TypeSyntax>();
        // The caller saw `(` after `fn`.
        tokens.advance();
        var closing = parseFunctionTypeParameters(parameters);
        if (closing == null) {
            return null;
        }
        var nullable = tokens.at(TokenKind.QUESTION);
        var end = nullable ? tokens.advance().span() : closing;
        if (!tokens.at(TokenKind.ARROW)) {
            return new TypeSyntax.Function(
                    parameters, null, nullable, keyword.span().to(end));
        }
        tokens.advance();
        var result = parseType();
        return result == null
                ? null
                : new TypeSyntax.Function(
                        parameters, result, nullable, keyword.span().to(result.span()));
    }

    /// Parses the parameter types of a function type, after its `(`, into `parameters`, and returns the span of
    /// its `)`, or `null` after a syntax error.
    private @Nullable SourceSpan parseFunctionTypeParameters(List<TypeSyntax> parameters) {
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return null;
        }
        try {
            while (!tokens.at(TokenKind.RIGHT_PARENTHESIS)) {
                var parameter = parseType();
                if (parameter == null) {
                    return null;
                }
                parameters.add(parameter);
                if (!tokens.at(TokenKind.COMMA)) {
                    break;
                }
                tokens.advance();
            }
            var closing = tokens.expect(TokenKind.RIGHT_PARENTHESIS);
            return closing.kind() == TokenKind.RIGHT_PARENTHESIS ? closing.span() : null;
        } finally {
            tokens.exitNesting();
        }
    }

    /// Parses `<type, ...>` into `arguments` and returns the span of its `>`, or `null` after a syntax error. A token
    /// that begins with `>` closes the list with its first character (see [TokenStream#splitGreater()]).
    @Nullable
    SourceSpan parseTypeArguments(List<TypeSyntax> arguments) {
        tokens.advance();
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return null;
        }
        try {
            while (true) {
                var argument = parseType();
                if (argument == null) {
                    return null;
                }
                arguments.add(argument);
                if (!tokens.at(TokenKind.COMMA)) {
                    break;
                }
                tokens.advance();
            }
            tokens.splitGreater();
            var closing = tokens.expect(TokenKind.GREATER);
            return closing.kind() == TokenKind.GREATER ? closing.span() : null;
        } finally {
            tokens.exitNesting();
        }
    }

    /// Parses `for name in iterable { body }` and `for index, name in iterable { body }` (milestone 5 design 1.5),
    /// each name an identifier or `_`, after an optional `var`, which the binder accepts on the element only.
    /// The iterable is parsed as a condition, since a `{` after it opens the body.
    private Statement parseFor() {
        var keyword = tokens.advance();
        var first = parseLoopName();
        if (first == null) {
            return erroneousStatement(keyword.span());
        }
        LoopName index = null;
        var element = first;
        if (tokens.at(TokenKind.COMMA)) {
            tokens.advance();
            var second = parseLoopName();
            if (second == null) {
                return erroneousStatement(keyword.span());
            }
            index = first;
            element = second;
        }
        tokens.expect(TokenKind.IN_KEYWORD);
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return erroneousStatement(keyword.span());
        }
        try {
            var iterable = expressions.parseCondition();
            var body = parseBlock();
            return new ForStatement(
                    index, element, iterable, body, keyword.span().to(body.span()));
        } finally {
            tokens.exitNesting();
        }
    }

    /// Parses the name of a loop variable, or `_`, after an optional `var`; reports anything else as a missing
    /// identifier and returns `null`.
    private @Nullable LoopName parseLoopName() {
        var start = tokens.current().span();
        var alias = tokens.at(TokenKind.VAR_KEYWORD);
        if (alias) {
            tokens.advance();
        }
        if (tokens.at(TokenKind.UNDERSCORE)) {
            return new LoopName(null, alias, start.to(tokens.advance().span()));
        }
        var name = tokens.expect(TokenKind.IDENTIFIER);
        return name.kind() == TokenKind.IDENTIFIER ? new LoopName(name.text(), alias, start.to(name.span())) : null;
    }

    /// Parses `return`, with or without a value. A `return` whose value has a syntax error is kept, with an
    /// erroneous value, so that its path still ends there and the error is the only one.
    private Statement parseReturn() {
        var keyword = tokens.advance();
        var value = tokens.at(TokenKind.SEMICOLON) ? null : expressions.parseExpression();
        var span = keyword.span().to(expectStatementEnd());
        if (value != null && tokens.statementHasError()) {
            value = new ErrorExpression(value.span());
        }
        return new ReturnStatement(value, span);
    }

    /// Parses `wait next;`, `wait until condition;`, `wait operand;` or `wait count ticks;` (milestone 10 design
    /// 2.3) from its `wait`.
    private Statement parseWait() {
        var keyword = tokens.advance();
        if (expressions.atWaitUntil()) {
            tokens.advance();
            var condition = expressions.parseExpression();
            var conditionSpan = keyword.span().to(expectStatementEnd());
            return new WaitUntilStatement(
                    tokens.statementHasError() ? new ErrorExpression(condition.span()) : condition, conditionSpan);
        }
        var operand = expressions.parseWaitOperand();
        var ticks = operand != null && expressions.atTickUnit();
        if (ticks) {
            tokens.advance();
        }
        var span = keyword.span().to(expectStatementEnd());
        if (operand != null && tokens.statementHasError()) {
            operand = new ErrorExpression(operand.span());
        }
        return new WaitStatement(operand, ticks, span);
    }

    /// Parses a statement starting with `fn` or `export`: `fn(` starts a lambda, the start of an expression
    /// (milestone 6 design 1.2 rule 4); anything else is a misplaced declaration.
    private Statement parseStatementStartingWithFn(@Nullable TokenKind blockEnd) {
        return startsLambda() ? parseExpressionOrAssignment(blockEnd) : parseMisplacedDeclaration();
    }

    /// Reports `fn` or `export` inside a block or a snippet, where nothing is exported, and skips the
    /// declaration, after `export` and an optional `global`: a function or type by matching its braces, `let` or
    /// `var` as a declaration without the `export`, anything else as an erroneous statement.
    private Statement parseMisplacedDeclaration() {
        var first = tokens.current();
        if (!startsFunction()) {
            tokens.report(DiagnosticCode.ONLY_DECLARATIONS_EXPORTED, first.span());
            tokens.advance();
            if (tokens.at(TokenKind.GLOBAL_KEYWORD)) {
                tokens.advance();
            }
            if (tokens.at(TokenKind.LET_KEYWORD) || tokens.at(TokenKind.VAR_KEYWORD)) {
                // The variable stays declared, so that its uses report nothing more.
                return parseDeclaration(null, false);
            }
            if (tokens.at(TokenKind.STRUCT_KEYWORD) || tokens.at(TokenKind.ENUM_KEYWORD)) {
                tokens.skipBracedDeclaration();
            }
            return erroneousStatement(first.span());
        }
        tokens.report(DiagnosticCode.FUNCTION_NOT_AT_TOP_LEVEL, first.span());
        tokens.skipBracedDeclaration();
        return erroneousStatement(first.span());
    }

    /// Reports an import inside a block or a snippet, where imports cannot stand: a snippet's names come from the
    /// global scope (milestone 6 design 6.2, E0117), and skips it.
    private Statement parseMisplacedImport() {
        var item = parseImport();
        tokens.report(DiagnosticCode.IMPORT_AFTER_OTHER_ITEMS, item.span());
        return erroneousStatement(item.span());
    }

    /// Reports `struct` or `enum` inside a block or a snippet (milestone 4 design 1.1) and skips the declaration by
    /// matching its braces.
    private Statement parseMisplacedType() {
        var keyword = tokens.current();
        tokens.report(DiagnosticCode.TYPE_NOT_AT_TOP_LEVEL, keyword.span());
        tokens.skipBracedDeclaration();
        return erroneousStatement(keyword.span());
    }

    /// Reports `on` inside a block or a snippet, where no handler can be declared (milestone 6 design 9.2,
    /// E0118), and skips the handler by matching its braces.
    private Statement parseMisplacedHandler() {
        var keyword = tokens.current();
        tokens.report(DiagnosticCode.HANDLER_NOT_AT_TOP_LEVEL, keyword.span());
        tokens.skipBracedDeclaration();
        return erroneousStatement(keyword.span());
    }

    /// Parses `break;` or `continue;`.
    private Statement parseJump() {
        var keyword = tokens.advance();
        var span = keyword.span().to(expectStatementEnd());
        return keyword.kind() == TokenKind.BREAK_KEYWORD ? new BreakStatement(span) : new ContinueStatement(span);
    }

    private Statement parseWhile() {
        var keyword = tokens.advance();
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return erroneousStatement(keyword.span());
        }
        try {
            var condition = expressions.parseCondition();
            var body = parseBlock();
            return new WhileStatement(condition, body, keyword.span().to(body.span()));
        } finally {
            tokens.exitNesting();
        }
    }

    /// Parses an `if` with its `else if` arms and its `else` block; an arm's condition is a `bool` expression or a
    /// `let` (milestone 3 design 4.6). The whole chain is one level of nesting.
    IfExpression parseIf() {
        var keyword = tokens.advance();
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return new IfExpression(List.of(), null, keyword.span());
        }
        try {
            var arms = new ArrayList<IfArm>();
            Block elseBlock = null;
            var end = keyword.span();
            while (!tokens.abandoned()) {
                var condition = parseIfCondition();
                var block = parseBlock();
                arms.add(new IfArm(condition, block));
                end = block.span();
                if (!tokens.at(TokenKind.ELSE_KEYWORD)) {
                    break;
                }
                tokens.advance();
                if (!tokens.at(TokenKind.IF_KEYWORD)) {
                    elseBlock = parseBlock();
                    end = elseBlock.span();
                    break;
                }
                tokens.advance();
            }
            return new IfExpression(arms, elseBlock, keyword.span().to(end));
        } finally {
            tokens.exitNesting();
        }
    }

    /// Parses the condition of an `if` arm: a `bool` expression, or `let pattern = scrutinee` (milestone 3 design 4.6).
    private IfCondition parseIfCondition() {
        if (!tokens.at(TokenKind.LET_KEYWORD)) {
            return new IfCondition.BooleanCondition(expressions.parseCondition());
        }
        var keyword = tokens.advance();
        var pattern = patterns.parse();
        if (tokens.statementHasError() && !tokens.at(TokenKind.EQUAL)) {
            // Without its '=', what follows a broken pattern may be anything, such as the arm's block mistaken for
            // the braces of a struct pattern: it is left to the statement's recovery rather than parsed.
            var span = keyword.span().to(tokens.previous().span());
            return new IfCondition.LetCondition(pattern, new ErrorExpression(span), span);
        }
        tokens.expect(TokenKind.EQUAL);
        var scrutinee = expressions.parseCondition();
        return new IfCondition.LetCondition(pattern, scrutinee, keyword.span().to(scrutinee.span()));
    }

    /// Parses a `match` (milestone 4 design 4.1): its scrutinee, a head expression, then its arms between braces.
    /// An arm whose body is a block ends at the block's `}` and may be followed by a `,`; any other body needs
    /// a `,` unless the arm is the last. After a syntax error in its arms, the parser skips past the `}` that
    /// closes them. The whole `match` is one level of nesting.
    MatchExpression parseMatch() {
        var keyword = tokens.advance();
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return new MatchExpression(new ErrorExpression(keyword.span()), List.of(), keyword.span());
        }
        try {
            var scrutinee = expressions.parseCondition();
            if (tokens.statementHasError()
                    || tokens.expect(TokenKind.LEFT_BRACE).kind() != TokenKind.LEFT_BRACE) {
                return new MatchExpression(scrutinee, List.of(), keyword.span().to(scrutinee.span()));
            }
            var wasInCondition = tokens.setInCondition(false);
            try {
                return parseMatchArms(keyword, scrutinee);
            } finally {
                tokens.setInCondition(wasInCondition);
            }
        } finally {
            tokens.exitNesting();
        }
    }

    /// Parses the arms of the `match` that starts with `keyword`, after its `{`, and its closing `}`.
    private MatchExpression parseMatchArms(Token keyword, Expression scrutinee) {
        var arms = new ArrayList<MatchArm>();
        while (!tokens.at(TokenKind.RIGHT_BRACE) && !tokens.at(TokenKind.END_OF_FILE) && !tokens.statementHasError()) {
            var arm = parseMatchArm();
            arms.add(arm);
            var blockBody = arm.body() instanceof BlockExpression;
            if (tokens.at(TokenKind.COMMA)) {
                tokens.advance();
            } else if (!blockBody && !tokens.at(TokenKind.RIGHT_BRACE)) {
                reportExpectedArmEnd();
            }
        }
        if (tokens.statementHasError()) {
            if (!tokens.abandoned()) {
                tokens.skipRestOfBody();
            }
            return new MatchExpression(
                    scrutinee, arms, keyword.span().to(tokens.previous().span()));
        }
        var closing = tokens.expect(TokenKind.RIGHT_BRACE);
        return new MatchExpression(scrutinee, arms, keyword.span().to(closing.span()));
    }

    /// Parses `pattern [if guard] => body`. A body that starts with `{` is a block, which ends the arm.
    private MatchArm parseMatchArm() {
        var pattern = patterns.parse();
        Expression guard = null;
        if (tokens.at(TokenKind.IF_KEYWORD)) {
            tokens.advance();
            guard = expressions.parseExpression();
        }
        tokens.expect(TokenKind.FAT_ARROW);
        var body = tokens.at(TokenKind.LEFT_BRACE) ? new BlockExpression(parseBlock()) : expressions.parseExpression();
        return new MatchArm(pattern, guard, body, pattern.span().to(body.span()));
    }

    /// Reports that an arm whose body is not a block is followed by neither `,` nor the `}` of its `match`.
    private void reportExpectedArmEnd() {
        tokens.report(
                DiagnosticCode.EXPECTED_TOKEN,
                SourceSpan.emptyAt(tokens.previous().span().end()),
                "',' or '}'",
                tokens.current().describe());
    }

    /// Parses a block. An expression before the closing `}` without a `;`, and a block or `if` statement that ends the
    /// block, form its trailing expression (design 5.1).
    Block parseBlock() {
        if (!tokens.at(TokenKind.LEFT_BRACE)) {
            tokens.reportExpected(TokenKind.LEFT_BRACE);
            return new Block(
                    List.of(), null, SourceSpan.emptyAt(tokens.previous().span().end()));
        }
        var opening = tokens.advance();
        if (!tokens.enterNesting()) {
            tokens.reportNestedTooDeeply();
            return new Block(List.of(), null, opening.span());
        }
        var wasInCondition = tokens.setInCondition(false);
        try {
            return parseBlockContents(opening);
        } finally {
            tokens.setInCondition(wasInCondition);
            tokens.exitNesting();
        }
    }

    private Block parseBlockContents(Token opening) {
        var statements = new ArrayList<Statement>();
        Expression trailingExpression = null;
        while (!tokens.at(TokenKind.RIGHT_BRACE)
                && !tokens.at(TokenKind.END_OF_FILE)
                && !tokens.abandoned()
                && !tokens.atDeclarationInFirstColumn()) {
            var itemStart = tokens.current().span();
            var statement = parseStatementWithRecovery(TokenKind.RIGHT_BRACE);
            var atEnd = tokens.at(TokenKind.RIGHT_BRACE);
            if (statement == null) {
                if (atEnd) {
                    // The last item had an error: the block's value is erroneous too, which silences its uses.
                    trailingExpression = new ErrorExpression(itemStart);
                }
            } else if (atEnd && endsBlockWithValue(statement)) {
                trailingExpression = toTrailingExpression(statement);
            } else {
                statements.add(statement);
            }
        }
        var closing = tokens.expectClosingBrace();
        return new Block(statements, trailingExpression, opening.span().to(closing.span()));
    }

    /// Returns whether the statement just parsed, the last of its block, is the block's trailing expression: an
    /// expression written without `;`, or a block, `if` or `match` statement.
    private boolean endsBlockWithValue(Statement statement) {
        return switch (statement) {
            case BlockStatement _, IfStatement _, MatchStatement _ -> true;
            case ExpressionStatement _ -> tokens.previous().kind() != TokenKind.SEMICOLON;
            default -> false;
        };
    }

    private static Expression toTrailingExpression(Statement statement) {
        return switch (statement) {
            case BlockStatement block -> new BlockExpression(block.block());
            case IfStatement ifStatement -> ifStatement.ifExpression();
            case MatchStatement matchStatement -> matchStatement.match();
            case ExpressionStatement expressionStatement -> expressionStatement.expression();
            default -> throw new IllegalArgumentException("not a trailing expression: " + statement);
        };
    }

    private Statement parseExpressionOrAssignment(@Nullable TokenKind blockEnd) {
        var expression = expressions.parseExpression();
        var assignmentOperator = ASSIGNMENT_OPERATORS_BY_TOKEN.get(tokens.currentKind());
        if (assignmentOperator != null) {
            return parseAssignment(expression, assignmentOperator);
        }
        if (blockEnd != null && tokens.at(blockEnd)) {
            return new ExpressionStatement(expression, expression.span());
        }
        var end = expectStatementEnd();
        return new ExpressionStatement(expression, expression.span().to(end));
    }

    /// Parses the rest of an assignment to `target`, which must be a place: a name followed by any number of
    /// `.name` and `[index]` (design 3.2, milestone 5 design 1.4). Whether the place can be
    /// assigned is the checker's concern.
    private Statement parseAssignment(Expression target, AssignmentOperator operator) {
        if (!isPlace(target)) {
            tokens.report(DiagnosticCode.ONLY_VARIABLE_ASSIGNABLE, target.span());
        }
        var operatorToken = tokens.advance();
        var value = expressions.parseExpression();
        var end = expectStatementEnd();
        return new Assignment(
                target, operator, operatorToken.span(), value, target.span().to(end));
    }

    /// Returns whether `expression` is a path: a name followed by any number of `.name`, without parentheses.
    static boolean isPath(Expression expression) {
        var current = expression;
        while (current instanceof Expression.MemberAccess access) {
            current = access.receiver();
        }
        return current instanceof NameExpression;
    }

    /// Returns whether `expression` is a place an assignment may target: a name followed by any number of `.name` and
    /// `[index]`, without parentheses (milestone 5 design 1.4).
    static boolean isPlace(Expression expression) {
        var current = expression;
        while (current instanceof Expression.MemberAccess || current instanceof Expression.IndexExpression) {
            current = current instanceof Expression.MemberAccess access
                    ? access.receiver()
                    : ((Expression.IndexExpression) current).receiver();
        }
        return current instanceof NameExpression;
    }

    /// Consumes the `;` that ends a statement and returns its span. A missing `;` is reported at the end of the
    /// previous token; when the next token starts a new line, the statement keeps no error, so that the next
    /// line is parsed normally.
    private SourceSpan expectStatementEnd() {
        if (tokens.at(TokenKind.SEMICOLON)) {
            return tokens.advance().span();
        }
        var hadEarlierError = tokens.statementHasError();
        var previousEnd = tokens.previous().span();
        tokens.reportExpected(TokenKind.SEMICOLON);
        if (!hadEarlierError && tokens.currentStartsLine() && !tokens.at(TokenKind.BAD_TOKEN)) {
            tokens.clearStatementError();
        }
        return previousEnd;
    }

    private static Statement erroneousStatement(SourceSpan span) {
        return new ExpressionStatement(new ErrorExpression(span), span);
    }

    /// The path of an imported module: its name, where it is written, and where its last segment is.
    private record ModulePath(String name, SourceSpan span, SourceSpan lastSegmentSpan) {}
}
