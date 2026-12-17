## 14. Standard library

### 14.1 Printing *(M0)*

`print(value)` writes the text form of an `i32`, `i64`, `f32`, `bool` or `string` value (6.10) to the VM's print sink,
which the host provides, as one call of the sink. The text may itself contain line breaks (`print("a\nb")`). Java
references and `string?` values have no text form and cannot be printed (6.10). *(M4)* `print` also prints the vector
types, and the structs and sum types that define `toString`.

### 14.2 Numbers *(M1)*

| Name                   | Value                                                                       |
|------------------------|-----------------------------------------------------------------------------|
| `i32.min`, `i32.max`   | −2147483648, 2147483647                                                     |
| `i64.min`, `i64.max`   | −9223372036854775808, 9223372036854775807                                   |
| `f32.nan`              | NaN                                                                         |
| `f32.infinity`         | positive infinity (`-f32.infinity` is negative infinity)                   |
| `f32.max`              | the largest finite value, `3.4028235E38`                                    |
| `f32.min`              | the most negative finite value, `-3.4028235E38`                             |
| `f32.minPositive`      | the smallest positive normal value, `1.1754944E-38`                         |
| `f32.epsilon`          | the difference between 1.0 and the next larger `f32`, 2⁻²³ (`1.1920929E-7`) |

These are constants, not functions: `i32.max()` is a compile error. *(M4)* They are also patterns, negated or not (8.2):
`i32.max` and `-f32.infinity` match those values. `i32.parse`, `i64.parse` and `f32.parse` read numbers from text
(6.8).
On an `f32` value, `x.isNaN()` returns whether `x` is NaN, and `x.isFinite()` whether it is neither infinite nor NaN.

No operation exposes the sign or payload bits of a NaN: comparisons treat every NaN alike, `string(...)` gives `NaN`,
and there is no bit-level conversion.

### 14.3 Deterministic math *(M1)*

The `math` namespace, called as `math.sqrt(x)`. `math` is not a value, and its functions are not function
values: wrap one in a lambda (6.11). Every function returns the same bits on every machine:

| Function                        | Types                          | Definition and guaranteed precision                                    |
|---------------------------------|--------------------------------|------------------------------------------------------------------------|
| `abs(x)`                        | `i32`, `i64`, `f32`            | `i32`, `i64`: `abs(i32.min)` and `abs(i64.min)` trap with `integer overflow`, as `-x` does (6.2); `f32`: clears the sign bit. Exact |
| `min(a, b)`, `max(a, b)`        | `i32`, `i64`, `f32`            | `f32`: NaN if either is NaN; `-0.0 < 0.0`. Exact                        |
| `clamp(x, low, high)`           | `i32`, `i64`, `f32`            | `max(low, min(x, high))`, so `low` wins if `low > high`. Exact          |
| `sign(x)`                       | `i32`, `i64`, `f32`            | −1, 0, 1 (`f32`: keeps the sign of zero, NaN gives NaN). Exact          |
| `floor`, `ceil`, `trunc`        | `f32`                          | exact                                                                   |
| `round(x)`                      | `f32`                          | to the nearest integer, halves away from zero, `-0.3` gives `-0.0`. Exact |
| `sqrt(x)`                       | `f32`                          | correctly rounded                                                       |
| `pow`, `exp`, `log`, `sin`, `cos`, `tan`, `asin`, `acos`, `atan`, `atan2(y, x)`, `hypot(x, y)` | `f32` | faithfully rounded: less than 1 ulp from the exact result whenever that result is finite in `f32`; a result beyond `f32.max` gives infinity (`math.exp(89.0)`) |
| `lerp(a, b, t)`                 | `f32`                          | exactly `a + (b - a) * t` in `f32` arithmetic (three roundings); `lerp(a, b, 1.0)` need not equal `b` |
| `pow(base, exponent)`           | `i64`, `i32`                   | the exact power `base^exponent`, an `i64`; `pow(x, 0)` is 1. Traps with `invalid argument` if `exponent` is negative, `integer overflow` if the power does not fit |
| `mulDiv(a, b, c)`               | `i64`                          | `a * b / c` from the exact 128-bit product, truncated toward zero        |
| `mulDivRound(a, b, c)`          | `i64`                          | the same, rounded to the nearest integer, halves toward positive infinity: `mulDivRound(5i64, 1i64, 2i64)` is 3, `mulDivRound(-5i64, 1i64, 2i64)` is -2 |
| `mulDivCeil(a, b, c)`           | `i64`                          | the same, rounded toward positive infinity                              |
| `wrappingAdd(a, b)`, `wrappingSub(a, b)`, `wrappingMul(a, b)` | `i32`, `i64` | `a + b`, `a - b`, `a * b` in two's complement: the low 32 or 64 bits of the exact result, never a trap (6.2). Exact |
| `wrappingNeg(a)`                | `i32`, `i64`                   | `-a` in two's complement: `wrappingNeg(i32.min)` is `i32.min`, never a trap. Exact |
| `pi`, `tau`                     | `f32` constants                | the `f32` nearest to π and 2π                                           |

The form of a function defined on several types is chosen by the argument types; mixing `i32`, `i64` and `f32` arguments
is a compile error (no implicit conversion), except for the `i32` exponent of `pow` on `i64`. The basis of the `f32`
functions is `StrictMath` (fdlibm, whose results the Java specification fixes bit for bit) evaluated in double precision
and rounded once to `f32`.

The `i64` functions are exact integer arithmetic. The `mulDiv` functions trap with `integer division by zero` if `c` is
0, and with `integer overflow` if the rounded quotient does not fit in an `i64`; the product itself never overflows, so
they compute a ratio of large amounts without losing precision: `math.mulDiv(price, quantity, 100i64)`.

### 14.4 Vectors and quaternions *(M4)*

`vec2`, `vec3` and `vec4` (fields `x`, `y`, `z`, `w`, in that order) and `quat` (fields `x`, `y`, `z`, `w`) are
built-in structs of `f32` fields. Everything of 5.4 applies to them: their fields are places in a `var`, `==`
compares them with IEEE comparisons, they have struct patterns (`vec2 { x: 0.0, .. }`), they may be fields of other
types and constants. Their names are predeclared types (3.2), and scripts cannot add methods or operators to them.

| Form                                            | Types                              | Result                                    |
|-------------------------------------------------|------------------------------------|-------------------------------------------|
| `vec3(x, y, z)`, `vec3 { x: .., y: .., z: .. }` | `f32` values (likewise each type)  | construction                              |
| `a + b`, `a - b`, `a * b`, `a / b`              | two vectors of one size            | component by component                    |
| `a * s`, `s * a`, `a / s`                       | a vector and an `f32`              | each component times, or divided by, `s`  |
| `-a`                                            | a vector or a `quat`               | each component negated                    |
| `a.dot(b)`                                      | two vectors of one size            | `f32`                                     |
| `a.cross(b)`                                    | two `vec3`                         | `vec3`                                    |
| `a.lengthSquared()`, `a.length()`               | a vector                           | `f32`                                     |
| `a.normalized()`                                | a vector or a `quat`               | the same type                             |
| `a.distance(b)`                                 | two vectors of one size            | `f32`                                     |
| `a.lerp(b, t)`                                  | two vectors of one size, an `f32`  | the same type                             |
| `quat.fromAxisAngle(axis, angle)`               | a `vec3`, an `f32` (radians)       | `quat`                                    |
| `q * r`                                         | two `quat`                         | the Hamilton product                      |
| `q.conjugate()`                                 | a `quat`                           | `quat`                                    |
| `q.rotate(v)`                                   | a `quat`, a `vec3`                 | `vec3`                                    |
| `q.slerp(r, t)`                                 | two `quat`, an `f32`               | `quat`                                    |

The computed members are methods, called with parentheses: `v.length()`, unlike a string's `s.length`, which reads its
stored count (`v.length` alone is a compile error). Compound assignment works for every operator of the table whose
result has the place's type: `position += velocity * dt;`, `v *= 2.0;`, `q *= r;`. No other operator is defined: not
`%`, `<` or `s / a`, and on a `quat` only `-q` and `q * r`. The text form is the type's name and its components,
`vec3(1.0, 2.0, 3.0)` (6.10), so vectors print and interpolate.

```
var position = vec2(1.0, 1.0);
position += vec2(0.5, -1.0) * 2.0;
print(position);                                  // vec2(2.0, -1.0)
print(vec3(3.0, 4.0, 0.0).length());              // 5.0
let quarterTurn = quat.fromAxisAngle(vec3(0.0, 0.0, 1.0), math.pi / 2.0);
print(quarterTurn.rotate(vec3(1.0, 2.0, 3.0)));   // vec3(-1.9999998, 1.0000001, 3.0)
```

**Exact definitions.** Every operation is a sequence of `f32` operations, each rounded once and evaluated left to
right, and calls of the functions of 14.3, so every result is the same, bit for bit, on every machine. Sums associate
to the left: `p + q + r` is `(p + q) + r`. With `ac`, `bc` the components of `a` and `b`:

- `a + b`, `a - b`, `a * b`, `a / b`: per component `ac + bc`, `ac - bc`, `ac * bc`, `ac / bc`; `a * s` is `ac * s`,
  `s * a` is `s * ac`, `a / s` is `ac / s`, and `-a` is `-ac`.
- `dot(b)`: `ax*bx + ay*by` for `vec2`, `ax*bx + ay*by + az*bz` for `vec3`, `ax*bx + ay*by + az*bz + aw*bw` for
  `vec4` (and for the four components of `quat`, in `slerp`).
- `lengthSquared()` is `a.dot(a)`; `length()` is `math.sqrt(a.lengthSquared())`, correctly rounded, with no scaling,
  so it overflows to infinity beyond about `1.8E19`; `distance(b)` is `(a - b).length()`.
- `normalized()`: with `l = a.length()`, `a` itself if `l == 0.0`, else each component divided by `l` (a NaN or
  infinite length gives what the divisions give). For a `quat`, the length is that of its four components.
- `lerp(b, t)`: per component `ac + (bc - ac) * t`, as `math.lerp`.
- `cross(b)`: `(ay*bz - az*by, az*bx - ax*bz, ax*by - ay*bx)`.
- `quat.fromAxisAngle(v, angle)`: `h = angle * 0.5`, `s = math.sin(h)`, then `(vx*s, vy*s, vz*s, math.cos(h))`. The
  axis is used as given, and should have length one.
- `q * r`: `x = qw*rx + qx*rw + qy*rz - qz*ry`, `y = qw*ry - qx*rz + qy*rw + qz*rx`,
  `z = qw*rz + qx*ry - qy*rx + qz*rw`, `w = qw*rw - qx*rx - qy*ry - qz*rz`.
- `conjugate()`: `(-qx, -qy, -qz, qw)`.
- `rotate(v)`, for a unit `q`: `t = ((qy*vz - qz*vy) * 2.0, (qz*vx - qx*vz) * 2.0, (qx*vy - qy*vx) * 2.0)`, then
  `v + t * qw + (qy*tz - qz*ty, qz*tx - qx*tz, qx*ty - qy*tx)`, component by component.
- `slerp(r, t)`: `d` is the four-component dot product of `q` and `r`; if `d < 0.0`, `r` becomes `-r` and `d`
  becomes `-d`; if `d > 0.9995`, the result is the component-wise `lerp` of the four components of `q` and `r`,
  normalized; else `θ = math.acos(d)`, `s = math.sin(θ)`, `a = math.sin((1.0 - t) * θ) / s`,
  `b = math.sin(t * θ) / s`, and each component is `qc*a + rc*b`.

A host keeps its own vector classes: a Java record whose components match a vector type is mapped to it, and crosses
as that vector (10.9).

**Quaternions are included, matrices are not.** Rotating and turning things toward targets is everyday gameplay
logic, and a quaternion is four `f32` that cost no more than a `vec4`. Matrices are left out: composing transforms is
the host engine's work, a `mat4` would be sixteen values in every local, parameter and field, and a host that wants
matrix operations in scripts can expose them as Java methods on its own matrix class.

### 14.5 Randomness *(M2)*

The `random` namespace draws from the VM's deterministic generator:

| Function                 | Result | Meaning                                                                          |
|--------------------------|--------|----------------------------------------------------------------------------------|
| `random.nextI32(bound)`  | `i32`  | uniform in `0..bound` (`bound` excluded); traps with `invalid argument` if `bound <= 0` |
| `random.nextI64(bound)`  | `i64`  | the same over `i64`, for any positive `bound` |
| `random.nextF32()`       | `f32`  | uniform in `[0, 1)`, a multiple of 2⁻²⁴                                          |
| `random.range(min, max)` | `i32`  | uniform in `min..=max` (both included: `random.range(1, 6)` rolls a die); traps with `invalid argument` if `min > max` |
| `random.range(min, max)` | `i64`  | the same over `i64`: `random.range(i64.min, i64.max)` draws any `i64` |
| `random.range(min, max)` | `f32`  | `min + (max - min) * random.nextF32()` in `f32` arithmetic, but at most `max`, so in `[min, max]`; traps with `invalid argument` unless `min <= max` and `max - min` is finite (so if either is NaN) |

The form of `range` is chosen by the argument types, as for `math`; mixing `i32`, `i64` and `f32` is a compile error.
`random` is not a value, and its functions are not function values: wrap one in a lambda (6.11).

The generator is **PCG32** (PCG-XSH-RR with a 64-bit state, on PCG's default stream), with Lemire's method for the
bounded draws ([design 5.14](../design/05-14-determinism.md)): its results are a function of its seed and of the draws
made, in order, the same on every machine and every Java release. Each VM has one generator (unless its engine has
none, below), which scripts and the host share: a host function such as a dice roller draws from the same sequence. A
new VM's generator is seeded with `0`; only the host seeds it (`vm.random().seed(...)`), so a script cannot. *(M7)* A
save holds its state, so a restored VM draws what the saved VM would have; a reload does not change it.

Each draw takes 32-bit outputs of the generator: `nextF32` and the `f32` `range` take one; an `i32` draw takes one per
attempt and an `i64` draw two, the first giving the high half. A bounded draw makes a new attempt only when the last one
fell in the few values that would bias it, with a probability of at most 1/2 and far below it for small bounds, so
`random.range(1, 6)` almost always takes one output; a `range` over every value of its type (`random.range(i32.min,
i32.max)`, `random.range(i64.min, i64.max)`) always takes one attempt.

*(after M10)* **An engine without the generator.** A host that brings randomness of its own builds its engine with
`Engine.builder().builtInRandom(false)`. On such an engine every use of `random` in a module, a snippet or a console
line is a compile error, E0314, and the host passes scripts generators of its own: objects of a declared class whose
methods draw, or host functions. `random` stays a reserved name, so a script cannot declare its own and means the same
on every engine; editor completions and hovers do not offer it. A save of such a VM holds no generator state, and the
host saves its own generators itself ([design 5.14](../design/05-14-determinism.md)).
