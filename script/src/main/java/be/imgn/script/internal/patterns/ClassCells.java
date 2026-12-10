package be.imgn.script.internal.patterns;

import be.imgn.script.internal.java.ClassLookup;
import be.imgn.script.internal.java.DeclaredClass;
import be.imgn.script.internal.semantics.TypeRelations;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// Splits a column whose non-null type is a declared Java class or interface `D` into **cells**, the constructors
/// of such a column (milestone 4 design 4.6, "Java classes"). Type patterns overlap, so they are not constructors
/// themselves; each relates to each cell as covering it, disjoint from it, or possibly matching some of it.
///
/// 1. `K` is `D` and every class a type pattern of the column names that is a proper subtype of `D`.
/// 2. Sealed closure: for each class of `K` that is sealed and whose permitted subclasses are all declared, those
///    subclasses join `K`. A permitted subclass the engine does not declare as a class, such as a record declared
///    as a struct (design 8.4), stops the closure there; the lookup must not give such a record.
/// 3. The cell of each class `C` of `K` holds the instances of `C` that are not instances of another class of `K`
///    below `C`. An interface or an abstract class whose sealed closure was taken has no instance of its own: its
///    cell is empty, and left out.
///
/// Every non-null value of the column lies in some cell, so the cells form a complete set.
final class ClassCells {

    private final ClassLookup classes;

    /// The declared permitted subclasses of each class met so far, by script name, or `null` when the class is not
    /// sealed or permits a class that is not declared.
    private final Map<DeclaredClass, @Nullable List<DeclaredClass>> closures = new HashMap<>();

    ClassCells(ClassLookup classes) {
        this.classes = classes;
    }

    /// Returns the cells of a column of the class `column` whose type patterns name `named`, in order: `column`'s
    /// own first, then those of the named classes in the order given, then those the sealed closure adds.
    Cells of(DeclaredClass column, Collection<DeclaredClass> named) {
        var members = new LinkedHashSet<DeclaredClass>();
        members.add(column);
        for (var type : named) {
            if (isProperSubtype(type, column)) {
                members.add(type);
            }
        }
        var closed = new ArrayList<>(members);
        for (var index = 0; index < closed.size(); index++) {
            var permitted = declaredPermittedSubclasses(closed.get(index));
            for (var subclass : permitted == null ? List.<DeclaredClass>of() : permitted) {
                if (members.add(subclass)) {
                    closed.add(subclass);
                }
            }
        }
        var cellClasses = new ArrayList<DeclaredClass>();
        for (var member : closed) {
            if (!hasEmptyCell(member)) {
                cellClasses.add(member);
            }
        }
        return new Cells(List.copyOf(closed), List.copyOf(cellClasses));
    }

    /// Returns whether the cell of `member`, once its sealed closure is in `K`, holds no instance: it is an
    /// interface or an abstract class all of whose permitted subclasses are declared, and so in `K`.
    private boolean hasEmptyCell(DeclaredClass member) {
        var javaClass = member.javaClass();
        var abstractType = javaClass.isInterface() || Modifier.isAbstract(javaClass.getModifiers());
        return abstractType && declaredPermittedSubclasses(member) != null;
    }

    /// Returns the permitted subclasses of `sealed` as declared classes, by script name, or `null` if it is not
    /// sealed or one of them is not declared.
    private @Nullable List<DeclaredClass> declaredPermittedSubclasses(DeclaredClass sealed) {
        if (!closures.containsKey(sealed)) {
            closures.put(sealed, findDeclaredPermittedSubclasses(sealed.javaClass()));
        }
        return closures.get(sealed);
    }

    /// Finds the permitted subclasses of `sealed` as declared classes. The order the JDK gives them in is
    /// unspecified, so they are sorted by script name, which keeps witnesses deterministic.
    private @Nullable List<DeclaredClass> findDeclaredPermittedSubclasses(Class<?> sealed) {
        var permitted = sealed.getPermittedSubclasses();
        if (permitted == null) {
            return null;
        }
        var declared = new ArrayList<DeclaredClass>(permitted.length);
        for (var subclass : permitted) {
            var declaration = classes.declaredClassOf(subclass);
            if (declaration.isEmpty()) {
                return null;
            }
            declared.add(declaration.get());
        }
        declared.sort(Comparator.comparing(DeclaredClass::scriptName));
        return List.copyOf(declared);
    }

    private static boolean isProperSubtype(DeclaredClass candidate, DeclaredClass of) {
        return !candidate.javaClass().equals(of.javaClass()) && of.javaClass().isAssignableFrom(candidate.javaClass());
    }

    /// How a type pattern relates to a cell.
    enum Relation {
        /// Every value of the cell is of the tested class.
        COVERS,

        /// No value of the cell is of the tested class.
        DISJOINT,

        /// Some values of the cell may be of the tested class: an interface that a subclass the engine does not
        /// know may implement.
        MAY_MATCH
    }

    /// The cells of one column.
    ///
    /// @param members the classes of `K`, in order
    /// @param cellClasses the classes of `K` whose cells are not empty, in the same order
    record Cells(List<DeclaredClass> members, List<DeclaredClass> cellClasses) {

        /// Returns the cells as constructors, in order.
        List<Constructor> constructors() {
            var constructors = new ArrayList<Constructor>(cellClasses.size());
            for (var cellClass : cellClasses) {
                constructors.add(new Constructor.Cell(cellClass));
            }
            return constructors;
        }

        /// Returns the cells that a type pattern of `tested` covers or may match, in order: those a row of that
        /// pattern is kept in when it is the row under test.
        List<Constructor> matchedBy(DeclaredClass tested) {
            var matched = new ArrayList<Constructor>();
            for (var cellClass : cellClasses) {
                if (relation(tested, cellClass) != Relation.DISJOINT) {
                    matched.add(new Constructor.Cell(cellClass));
                }
            }
            return matched;
        }

        /// Returns whether every cell is covered by a type pattern of one of `tested`.
        boolean coveredBy(Collection<DeclaredClass> tested) {
            for (var cellClass : cellClasses) {
                if (!isCoveredByOneOf(tested, cellClass)) {
                    return false;
                }
            }
            return true;
        }

        private boolean isCoveredByOneOf(Collection<DeclaredClass> tested, DeclaredClass cellClass) {
            for (var type : tested) {
                if (relation(type, cellClass) == Relation.COVERS) {
                    return true;
                }
            }
            return false;
        }

        /// Returns how a type pattern of `tested` relates to the cell of `cellClass`. It covers the cell
        /// if `cellClass` is a subtype of `tested`. It is disjoint from the cell if the two are provably
        /// disjoint, or if `tested` is a subtype of a class of `K` below `cellClass`, whose instances the
        /// cell leaves out. Otherwise it may match some of the cell.
        Relation relation(DeclaredClass tested, DeclaredClass cellClass) {
            var testedClass = tested.javaClass();
            var cellJavaClass = cellClass.javaClass();
            if (testedClass.isAssignableFrom(cellJavaClass)) {
                return Relation.COVERS;
            }
            if (TypeRelations.provablyDisjoint(testedClass, cellJavaClass) || isExcluded(testedClass, cellClass)) {
                return Relation.DISJOINT;
            }
            return Relation.MAY_MATCH;
        }

        /// Returns whether every instance of `testedClass` belongs to a class of `K` below `cellClass`, and so
        /// not to the cell of `cellClass`.
        private boolean isExcluded(Class<?> testedClass, DeclaredClass cellClass) {
            for (var member : members) {
                if (isProperSubtype(member, cellClass) && member.javaClass().isAssignableFrom(testedClass)) {
                    return true;
                }
            }
            return false;
        }
    }
}
