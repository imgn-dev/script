package be.imgn.script.internal.lowering;

import be.imgn.script.internal.semantics.BoundExpression;
import java.util.ArrayList;
import java.util.List;

/// The geometric operations of the built-in structs as design 6.2 defines them (milestone 4), written literally on
/// the scalars of their operands: the same operations in the same order, sums associated to the left. Each scalar
/// given is pure, so it may be read several times; an intermediate value read several times is stored in a hidden
/// `let` ([F32Operations#stored]).
final class VectorFormulas {

    /// The half of an angle that a rotation quaternion's sine and cosine take, in `fromAxisAngle`.
    private static final float HALF = 0.5f;

    /// The factor of `t` in `rotate`: twice the cross product.
    private static final float TWICE = 2.0f;

    private static final int X = 0;
    private static final int Y = 1;
    private static final int Z = 2;
    private static final int W = 3;

    private VectorFormulas() {}

    /// `a.dot(b)`: `ax*bx + ay*by + ...`, as many terms as components.
    static BoundExpression dot(F32Operations f, List<BoundExpression> a, List<BoundExpression> b) {
        var sum = f.multiply(a.getFirst(), b.getFirst());
        for (var index = 1; index < a.size(); index++) {
            sum = f.add(sum, f.multiply(a.get(index), b.get(index)));
        }
        return sum;
    }

    /// `a.lengthSquared()`: `a.dot(a)`.
    static BoundExpression lengthSquared(F32Operations f, List<BoundExpression> a) {
        return dot(f, a, a);
    }

    /// `a.length()`: `math.sqrt(a.lengthSquared())`.
    static BoundExpression length(F32Operations f, List<BoundExpression> a) {
        return f.sqrt(lengthSquared(f, a));
    }

    /// `a.distance(b)`: `(a - b).length()`, each difference computed once.
    static BoundExpression distance(F32Operations f, List<BoundExpression> a, List<BoundExpression> b) {
        var differences = new ArrayList<BoundExpression>();
        for (var index = 0; index < a.size(); index++) {
            differences.add(f.stored("difference", f.subtract(a.get(index), b.get(index))));
        }
        return length(f, differences);
    }

    /// `a.lerp(b, t)`: per component `ac + (bc - ac) * t`.
    static List<BoundExpression> lerp(
            F32Operations f, List<BoundExpression> a, List<BoundExpression> b, BoundExpression t) {
        var components = new ArrayList<BoundExpression>();
        for (var index = 0; index < a.size(); index++) {
            var ac = a.get(index);
            components.add(f.add(ac, f.multiply(f.subtract(b.get(index), ac), t)));
        }
        return components;
    }

    /// `a.cross(b)`: `(ay*bz - az*by, az*bx - ax*bz, ax*by - ay*bx)`.
    static List<BoundExpression> cross(F32Operations f, List<BoundExpression> a, List<BoundExpression> b) {
        return List.of(crossComponent(f, a, b, Y, Z), crossComponent(f, a, b, Z, X), crossComponent(f, a, b, X, Y));
    }

    /// `quat.fromAxisAngle(v, angle)`: `h = angle * 0.5`, `s = math.sin(h)`, then `(vx*s, vy*s, vz*s,
    /// math.cos(h))`.
    static List<BoundExpression> fromAxisAngle(F32Operations f, List<BoundExpression> v, BoundExpression angle) {
        var half = f.stored("half", f.multiply(angle, f.literal(HALF)));
        var sine = f.stored("sine", f.sin(half));
        return List.of(f.multiply(v.get(X), sine), f.multiply(v.get(Y), sine), f.multiply(v.get(Z), sine), f.cos(half));
    }

    /// `q * r`, the Hamilton product: `x = qw*rx + qx*rw + qy*rz - qz*ry`, `y = qw*ry - qx*rz + qy*rw + qz*rx`,
    /// `z = qw*rz + qx*ry - qy*rx + qz*rw`, `w = qw*rw - qx*rx - qy*ry - qz*rz`.
    static List<BoundExpression> hamiltonProduct(F32Operations f, List<BoundExpression> q, List<BoundExpression> r) {
        var x = f.subtract(
                f.add(f.add(product(f, q, W, r, X), product(f, q, X, r, W)), product(f, q, Y, r, Z)),
                product(f, q, Z, r, Y));
        var y = f.add(
                f.add(f.subtract(product(f, q, W, r, Y), product(f, q, X, r, Z)), product(f, q, Y, r, W)),
                product(f, q, Z, r, X));
        var z = f.add(
                f.subtract(f.add(product(f, q, W, r, Z), product(f, q, X, r, Y)), product(f, q, Y, r, X)),
                product(f, q, Z, r, W));
        var w = f.subtract(
                f.subtract(f.subtract(product(f, q, W, r, W), product(f, q, X, r, X)), product(f, q, Y, r, Y)),
                product(f, q, Z, r, Z));
        return List.of(x, y, z, w);
    }

    /// `q.conjugate()`: `(-qx, -qy, -qz, qw)`.
    static List<BoundExpression> conjugate(F32Operations f, List<BoundExpression> q) {
        return List.of(f.negate(q.get(X)), f.negate(q.get(Y)), f.negate(q.get(Z)), q.get(W));
    }

    /// `q.rotate(v)`: `t = ((qy*vz - qz*vy) * 2.0, (qz*vx - qx*vz) * 2.0, (qx*vy - qy*vx) * 2.0)`, each component
    /// computed once, then `v + t * qw + (qy*tz - qz*ty, qz*tx - qx*tz, qx*ty - qy*tx)` component by component.
    static List<BoundExpression> rotate(F32Operations f, List<BoundExpression> q, List<BoundExpression> v) {
        var axis = q.subList(X, W);
        var t = new ArrayList<BoundExpression>();
        for (var component : cross(f, axis, v)) {
            t.add(f.stored("twiceCross", f.multiply(component, f.literal(TWICE))));
        }
        var turn = cross(f, axis, t);
        var components = new ArrayList<BoundExpression>();
        for (var index = X; index <= Z; index++) {
            var moved = f.add(v.get(index), f.multiply(t.get(index), q.get(W)));
            components.add(f.add(moved, turn.get(index)));
        }
        return components;
    }

    /// `a[first]*b[second] - a[second]*b[first]`, a component of a cross product.
    private static BoundExpression crossComponent(
            F32Operations f, List<BoundExpression> a, List<BoundExpression> b, int first, int second) {
        return f.subtract(product(f, a, first, b, second), product(f, a, second, b, first));
    }

    /// `a[left] * b[right]`.
    private static BoundExpression product(
            F32Operations f, List<BoundExpression> a, int left, List<BoundExpression> b, int right) {
        return f.multiply(a.get(left), b.get(right));
    }
}
