package be.imgn.script.testsuite;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Member;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/// Reads a `// setup: class` directive (milestone 3 design 13.1):
/// `setup: class FIXTURE [as NAME] [expose m, ...] [hide m, ...] [nullable m, ...] [nonnull m, ...] [nullmarked]
/// [allowerased] [map m: E, ...]`.
///
/// Words are separated by one space, and the items of a list by a comma and a space. Each option may appear once,
/// in any order, and at least one must appear, since a directive without options would change nothing, but for a
/// fixture declared only on request, which such a directive declares with default options (`Triangle`). `map`
/// maps exception fixture classes to results (milestone 3 design 6.2), for every method of a name (`new` for the
/// constructors) or for one method or constructor, named with its parameter types: `pick(String)`. Member names
/// are checked by the engine when it declares the class.
final class ClassDirectiveParser {

    private static final String PREFIX = "setup: class ";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private final String comment;
    private final int line;
    private final String[] words;
    private int nextWord;
    private final Set<String> options = new HashSet<>();
    private @Nullable String scriptName;
    private final List<String> exposed = new ArrayList<>();
    private final List<String> hidden = new ArrayList<>();
    private final List<String> nullable = new ArrayList<>();
    private final List<String> nonNull = new ArrayList<>();
    private boolean nullMarked;
    private boolean allowErasedParameters;
    private final List<ClassDirective.Mapping> mappings = new ArrayList<>();
    private Class<?> fixture = Object.class;

    private ClassDirectiveParser(String comment, int line) {
        this.comment = comment;
        this.line = line;
        this.words = comment.substring(PREFIX.length()).split(" ", -1);
    }

    /// Returns whether `comment`, the text after `//`, is a `setup: class` directive.
    static boolean isClassDirective(String comment) {
        return comment.startsWith(PREFIX) || comment.stripTrailing().equals(PREFIX.strip());
    }

    /// Parses the class directive `comment`, the text after `//`, on line `line`.
    ///
    /// @throws TestScriptException if it is not a valid class directive
    static ClassDirective parse(String comment, int line) {
        var text = comment.stripTrailing();
        if (!text.startsWith(PREFIX)) {
            throw new TestScriptException(
                    "line " + line + ": malformed setup class directive (no fixture class): // " + comment);
        }
        return new ClassDirectiveParser(text, line).directive();
    }

    private ClassDirective directive() {
        var fixtureName = nextWord();
        var named = FixtureClasses.classes().get(fixtureName);
        if (named == null) {
            throw new TestScriptException("line " + line + ": unknown fixture class '" + fixtureName + "'");
        }
        fixture = named;
        while (nextWord < words.length) {
            option();
        }
        if (options.isEmpty() && !FixtureClasses.isOnRequest(fixture)) {
            throw new TestScriptException("line " + line + ": a setup class directive needs at least one option, or "
                    + "it would change nothing: // " + comment);
        }
        return new ClassDirective(
                line,
                fixture,
                scriptName,
                exposed,
                hidden,
                nullable,
                nonNull,
                nullMarked,
                allowErasedParameters,
                mappings);
    }

    private void option() {
        var option = nextWord();
        switch (option) {
            case "as" -> scriptName = identifier(nextWord());
            case "expose" -> exposed.addAll(names());
            case "hide" -> hidden.addAll(names());
            case "nullable" -> nullable.addAll(names());
            case "nonnull" -> nonNull.addAll(names());
            case "nullmarked" -> nullMarked = true;
            case "allowerased" -> allowErasedParameters = true;
            case "map" -> mappings.addAll(mappings(fixture));
            default -> throw malformed("unknown option '" + option + "'");
        }
        if (!options.add(option)) {
            throw malformed("'" + option + "' appears twice");
        }
    }

    /// Reads a list of names separated by `, `.
    private List<String> names() {
        var names = new ArrayList<String>();
        String word;
        do {
            word = nextWord();
            names.add(identifier(withoutComma(word)));
        } while (word.endsWith(","));
        return names;
    }

    /// Reads a list of `member: ExceptionFixture` pairs separated by `, `. A member is a method name, `new` for the
    /// constructors, or one method or constructor with its parameter types' simple names, separated by a comma
    /// only: `pick(String)`, `new(int)`.
    private List<ClassDirective.Mapping> mappings(Class<?> fixture) {
        var mappings = new ArrayList<ClassDirective.Mapping>();
        String exception;
        do {
            var member = nextWord();
            if (!member.endsWith(":")) {
                throw malformed("a mapping is 'member: ExceptionFixture'");
            }
            exception = nextWord();
            mappings.add(mapping(fixture, member.substring(0, member.length() - 1), withoutComma(exception)));
        } while (exception.endsWith(","));
        return mappings;
    }

    /// Returns the mapping of the exception fixture `exceptionName` for `target`, a name or a member of `fixture`.
    private ClassDirective.Mapping mapping(Class<?> fixture, String target, String exceptionName) {
        var exceptionType = FixtureClasses.exceptionsByName().get(identifier(exceptionName));
        if (exceptionType == null) {
            throw malformed("unknown exception fixture '" + exceptionName + "'");
        }
        var mapped = exceptionType.asSubclass(Exception.class);
        var parameterStart = target.indexOf('(');
        if (parameterStart < 0) {
            return new ClassDirective.Mapping(identifier(target), null, mapped);
        }
        if (!target.endsWith(")")) {
            throw malformed("a member is 'name(Type,Type)'");
        }
        var name = identifier(target.substring(0, parameterStart));
        var parameters = target.substring(parameterStart + 1, target.length() - 1);
        var parameterNames = parameters.isEmpty() ? List.<String>of() : List.of(parameters.split(",", -1));
        return new ClassDirective.Mapping(name, member(fixture, name, parameterNames), mapped);
    }

    /// Returns the public method `name` of `fixture`, or its constructor for `new`, whose parameter types have the
    /// simple names `parameterNames`.
    private Member member(Class<?> fixture, String name, List<String> parameterNames) {
        Executable[] candidates = "new".equals(name) ? fixture.getConstructors() : fixture.getMethods();
        for (var candidate : candidates) {
            var candidateName = candidate instanceof Constructor<?> ? "new" : candidate.getName();
            var candidateParameters = Arrays.stream(candidate.getParameterTypes())
                    .map(Class::getSimpleName)
                    .toList();
            if (candidateName.equals(name) && candidateParameters.equals(parameterNames)) {
                return candidate;
            }
        }
        throw malformed("no public member " + name + parameterNames + " in " + fixture.getSimpleName());
    }

    private String nextWord() {
        if (nextWord == words.length) {
            throw malformed("it ends too early");
        }
        return words[nextWord++];
    }

    private String identifier(String word) {
        if (!IDENTIFIER.matcher(word).matches()) {
            throw malformed("'" + word + "' is not a name");
        }
        return word;
    }

    private static String withoutComma(String word) {
        return word.endsWith(",") ? word.substring(0, word.length() - 1) : word;
    }

    private TestScriptException malformed(String reason) {
        return new TestScriptException(
                "line " + line + ": malformed setup class directive (" + reason + "): // " + comment);
    }
}
