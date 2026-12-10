package be.imgn.script.internal.patterns;

import be.imgn.script.internal.diagnostics.DiagnosticBag;
import be.imgn.script.internal.diagnostics.DiagnosticCode;
import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.semantics.BoundArm;
import be.imgn.script.internal.semantics.BoundCondition;
import be.imgn.script.internal.semantics.BoundExpression;
import be.imgn.script.internal.semantics.BoundIfArm;
import be.imgn.script.internal.semantics.BoundPattern;
import be.imgn.script.internal.semantics.BoundStatement;
import be.imgn.script.internal.semantics.BoundTreeWalker;
import be.imgn.script.internal.semantics.BuiltinVariants;
import be.imgn.script.internal.semantics.NullableType;
import be.imgn.script.internal.syntax.SourceSpan;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/// Checks the patterns of every `match` and `if let` of a module or snippet (milestone 4 design 4.4 to 4.6), after
/// binding and whatever other errors the module has:
///
/// - W0004 on each arm, or top-level alternative, that no value can reach: its pattern is not useful against the
///   unguarded arms before it and the alternatives before it in its arm;
/// - E0269 on a `match` that misses a value, the witness of the true wildcard after its unguarded arms;
/// - E0247 on an `if let` whose pattern cannot fail: the true wildcard is not useful after it. Milestone 3's
///   conditions are read as their patterns: a name on the scrutinee (`NonNullMatch`), `Ok(_)` or `Err(_)`
///   (`ResultMatch`);
/// - E0276 on the scrutinee of a match past its budget, and once at the match past the module's budget, after which
///   no match is checked ([PatternBudget]).
///
/// It then builds the decision tree ([DecisionTreeBuilder]) of each `match` that covers every value and of each
/// `if let` pattern that can fail, within the same budget, and records it in the match's [PatternResult].
///
/// The matches are analysed in source order. An arm whose pattern has an error is left out, and its `match` is
/// not checked for exhaustiveness; a match whose scrutinee has the error type, or an `if let` whose pattern has an
/// error, is not checked at all. A match's diagnostics are reported only once its analysis completes, so that a
/// match past its budget reports E0276 alone.
public final class PatternAnalysis {

    private static final String MATCH_KEYWORD = "match";

    private static final PatternResult NOT_CHECKED = new PatternResult(false, null);

    private final DiagnosticBag diagnostics;
    private final Columns columns;
    private final PatternBudget budget;
    private final PatternResults results = new PatternResults();

    /// The diagnostics of the match being analysed, reported once its analysis completes.
    private final List<PendingReport> pending = new ArrayList<>();

    private PatternAnalysis(
            DiagnosticBag diagnostics, EnumConstants enumConstants, ClassLookup classes, PatternBudget budget) {
        this.diagnostics = diagnostics;
        this.columns = new Columns(enumConstants, classes);
        this.budget = budget;
    }

    /// Analyses the matches of `roots`, the statements of a module or snippet (a function's body as a block
    /// statement), reporting to `diagnostics`, and returns their results. `classes` gives the classes the engine
    /// declares, through which the sealed hierarchies of class columns are closed ([ClassCells]).
    public static PatternResults analyse(
            List<BoundStatement> roots, EnumConstants enumConstants, ClassLookup classes, DiagnosticBag diagnostics) {
        return analyse(roots, enumConstants, classes, diagnostics, new PatternBudget());
    }

    /// Analyses as [#analyse(List, EnumConstants, ClassLookup, DiagnosticBag)] does, within `budget`.
    static PatternResults analyse(
            List<BoundStatement> roots,
            EnumConstants enumConstants,
            ClassLookup classes,
            DiagnosticBag diagnostics,
            PatternBudget budget) {
        var analysis = new PatternAnalysis(diagnostics, enumConstants, classes, budget);
        for (var site : sitesOf(roots)) {
            analysis.analyseSite(site);
        }
        return analysis.results;
    }

    /// Returns the matches and `if let`s of `roots`, in source order.
    private static List<Site> sitesOf(List<BoundStatement> roots) {
        var sites = new ArrayList<Site>();
        var walker = new BoundTreeWalker(
                statement -> addSitesOf(statement, sites), expression -> addSitesOf(expression, sites));
        for (var root : roots) {
            walker.walk(root);
        }
        sites.sort(Comparator.comparingInt(Site::offset));
        return sites;
    }

    private static void addSitesOf(BoundStatement statement, List<Site> sites) {
        switch (statement) {
            case BoundStatement.If ifStatement -> addIfLetSites(ifStatement.arms(), sites);
            case BoundStatement.MatchStatement match ->
                sites.add(new MatchSite(match, match.scrutinee(), match.arms(), match.span()));
            default -> {
                // Neither a match nor an if.
            }
        }
    }

    private static void addSitesOf(BoundExpression expression, List<Site> sites) {
        switch (expression) {
            case BoundExpression.IfValue ifValue -> addIfLetSites(ifValue.arms(), sites);
            case BoundExpression.MatchValue match ->
                sites.add(new MatchSite(match, match.scrutinee(), match.arms(), match.span()));
            default -> {
                // Neither a match nor an if.
            }
        }
    }

    private static void addIfLetSites(List<BoundIfArm> arms, List<Site> sites) {
        for (var arm : arms) {
            var condition = arm.condition();
            var head = condition.head();
            switch (condition) {
                case BoundCondition.BooleanCondition _ -> {
                    // Not an if let.
                }
                case BoundCondition.PatternMatch match ->
                    sites.add(new IfLetSite(
                            match, head, match.pattern(), match.span().start()));
                case BoundCondition.NonNullMatch _ -> {
                    // `if let name = head`: a name, at the top of the pattern.
                    var name = new BoundPattern.Wildcard(head.type() instanceof NullableType, head.span());
                    sites.add(new IfLetSite(condition, head, name, head.span().start()));
                }
                case BoundCondition.ResultMatch match -> {
                    var tag = match.variant() == BoundCondition.ResultVariant.OK
                            ? BuiltinVariants.OK_TAG
                            : BuiltinVariants.ERR_TAG;
                    var outcome = new BoundPattern.Variant(head.type(), tag, List.of(PatternHeads.ANY), head.span());
                    sites.add(
                            new IfLetSite(condition, head, outcome, head.span().start()));
                }
            }
        }
    }

    private void analyseSite(Site site) {
        var analysable = !site.scrutinee().type().isError()
                && !(site instanceof IfLetSite ifLet && ifLet.pattern() instanceof BoundPattern.Invalid);
        if (!analysable || !budget.startMatch()) {
            results.put(site.node(), NOT_CHECKED);
            return;
        }
        pending.clear();
        PatternResult result;
        try {
            result = switch (site) {
                case MatchSite match -> checkMatch(match);
                case IfLetSite ifLet -> checkIfLet(ifLet);
            };
        } catch (PatternBudget.Exhausted exhausted) {
            reportExhausted(site, exhausted.module());
            results.put(site.node(), NOT_CHECKED);
            return;
        }
        for (var report : pending) {
            diagnostics.report(report.code(), report.span(), report.arguments().toArray());
        }
        results.put(site.node(), result);
    }

    private void reportExhausted(Site site, boolean module) {
        var span = site.scrutinee().span();
        if (module) {
            diagnostics.report(
                    DiagnosticCode.MATCH_TOO_COMPLEX,
                    span,
                    "the pattern matches of this module are too complex to check in total",
                    "them");
        } else {
            diagnostics.report(
                    DiagnosticCode.MATCH_TOO_COMPLEX, span, "this pattern match is too complex to check", "it");
        }
    }

    /// Checks the arms of a `match` for reachability and, if none has an error, the `match` for exhaustiveness,
    /// then builds its decision tree if it covers every value.
    private PatternResult checkMatch(MatchSite match) {
        var type = match.scrutinee().type();
        var heads = new PatternHeads(columns);
        var arms = new ArrayList<BoundArm>();
        for (var arm : match.arms()) {
            if (!(arm.pattern() instanceof BoundPattern.Invalid)) {
                heads.add(arm.pattern(), type);
                arms.add(arm);
            }
        }
        var usefulness = new Usefulness(heads, columns, budget);
        var unguardedRows = new ArrayList<List<BoundPattern>>();
        for (var arm : arms) {
            checkReachable(arm.pattern(), unguardedRows, usefulness, match);
            if (arm.guard() == null) {
                unguardedRows.add(List.of(arm.pattern()));
            }
        }
        if (arms.size() < match.arms().size()) {
            return NOT_CHECKED;
        }
        var missing = usefulness.missingValue(matrixOf(match, unguardedRows));
        if (missing != null) {
            var start = match.span().start();
            var keyword = new SourceSpan(start, start + MATCH_KEYWORD.length());
            pending.add(new PendingReport(DiagnosticCode.MATCH_NOT_EXHAUSTIVE, keyword, List.of(missing.toPattern())));
            return new PatternResult(true, null);
        }
        var rows = new ArrayList<DecisionTreeBuilder.Row>(arms.size());
        for (var index = 0; index < arms.size(); index++) {
            var arm = arms.get(index);
            rows.add(new DecisionTreeBuilder.Row(arm.pattern(), index, arm.guard() != null));
        }
        return new PatternResult(
                true, treeBuilder(heads).build(match.scrutinee().type(), rows));
    }

    /// Checks that the pattern of an `if let` can fail, and that each of its top-level alternatives is reachable,
    /// then builds its decision tree if it can fail and is not one of milestone 3's conditions.
    private PatternResult checkIfLet(IfLetSite ifLet) {
        var heads = new PatternHeads(columns);
        var type = ifLet.scrutinee().type();
        heads.add(ifLet.pattern(), type);
        var usefulness = new Usefulness(heads, columns, budget);
        checkReachable(ifLet.pattern(), List.of(), usefulness, ifLet);
        if (usefulness.missingValue(matrixOf(ifLet, List.of(List.of(ifLet.pattern())))) == null) {
            pending.add(new PendingReport(
                    DiagnosticCode.IF_LET_ALWAYS_MATCHES, ifLet.scrutinee().span(), List.of(type.displayName())));
            return new PatternResult(true, null);
        }
        if (!(ifLet.node() instanceof BoundCondition.PatternMatch)) {
            return new PatternResult(true, null);
        }
        var row = new DecisionTreeBuilder.Row(ifLet.pattern(), 0, false);
        return new PatternResult(true, treeBuilder(heads).build(type, List.of(row)));
    }

    private DecisionTreeBuilder treeBuilder(PatternHeads heads) {
        return new DecisionTreeBuilder(heads, columns, columns.classCells(), budget);
    }

    /// Reports `pattern` as unreachable (W0004) if no value reaches it after `rowsBefore`; else each of its
    /// top-level alternatives that no value reaches after `rowsBefore` and the alternatives before it.
    private void checkReachable(
            BoundPattern pattern, List<List<BoundPattern>> rowsBefore, Usefulness usefulness, Site site) {
        var alternatives = pattern instanceof BoundPattern.Alternatives(var listed, var _) ? listed : List.of(pattern);
        var rows = new ArrayList<>(rowsBefore);
        var unreachable = new ArrayList<BoundPattern>();
        for (var alternative : alternatives) {
            if (!usefulness.isUseful(matrixOf(site, rows), List.of(alternative))) {
                unreachable.add(alternative);
            }
            rows.add(List.of(alternative));
        }
        if (unreachable.size() == alternatives.size()) {
            pending.add(new PendingReport(DiagnosticCode.UNREACHABLE_PATTERN, pattern.span(), List.of()));
            return;
        }
        for (var alternative : unreachable) {
            pending.add(new PendingReport(DiagnosticCode.UNREACHABLE_PATTERN, alternative.span(), List.of()));
        }
    }

    /// Returns the one-column matrix of `rows` on the scrutinee of `site`, charging its rows to the budget.
    private PatternMatrix matrixOf(Site site, List<List<BoundPattern>> rows) {
        budget.charge(rows.size());
        return new PatternMatrix(List.of(site.scrutinee().type()), List.copyOf(rows));
    }

    /// A `match` or an `if let` to analyse.
    private sealed interface Site {

        /// The bound node the result is recorded for.
        Object node();

        /// The scrutinee, where E0276 is reported.
        BoundExpression scrutinee();

        /// Where the site starts in the source, which orders the analysis.
        int offset();
    }

    private record MatchSite(Object node, BoundExpression scrutinee, List<BoundArm> arms, SourceSpan span)
            implements Site {

        @Override
        public int offset() {
            return span.start();
        }
    }

    private record IfLetSite(Object node, BoundExpression scrutinee, BoundPattern pattern, int offset)
            implements Site {}

    private record PendingReport(DiagnosticCode code, SourceSpan span, List<Object> arguments) {}
}
