## 14. Standard library

### 14.1 Printing *(M0)*

`print(value)` writes the text form of an `i32`, `f32`, `bool` or `string` value (6.10) to the VM's print sink, which
the host provides, as one call of the sink. The text may itself contain line breaks (`print("a\nb")`). Java
references and `string?` values have no text form and cannot be printed (6.10). From M4 `print` also accepts any type
with a `toString` method.

### 14.2 Numbers *(M1)*

| Name                   | Value                                                                       |
|------------------------|-----------------------------------------------------------------------------|
| `i32.min`, `i32.max`   | −2147483648, 2147483647                                                     |
| `f32.nan`              | NaN                                                                         |
| `f32.infinity`         | positive infinity (`-f32.infinity` is negative infinity)                   |
| `f32.max`              | the largest finite value, `3.4028235E38`                                    |
| `f32.min`              | the most negative finite value, `-3.4028235E38`                             |
| `f32.minPositive`      | the smallest positive normal value, `1.1754944E-38`                         |
| `f32.epsilon`          | the difference between 1.0 and the next larger `f32`, 2⁻²³ (`1.1920929E-7`) |

These are constants, not functions: `i32.max()` is a compile error. On an `f32` value, `x.isNaN()` returns whether `x`
is NaN, and `x.isFinite()` whether it is neither infinite nor NaN.

No operation exposes the sign or payload bits of a NaN: comparisons treat every NaN alike, `string(...)` gives `NaN`,
and there is no bit-level conversion.

### 14.3 Deterministic math *(M1)*

The `math` namespace, called as `math.sqrt(x)`. `math` is not a value, and its functions are not function values
(M6). Every function returns the same bits on every machine:

| Function                        | Types                          | Definition and guaranteed precision                                    |
|---------------------------------|--------------------------------|------------------------------------------------------------------------|
| `abs(x)`                        | `i32`, `f32`                   | `i32`: `abs(i32.min)` is `i32.min` (wraps); `f32`: clears the sign bit. Exact |
| `min(a, b)`, `max(a, b)`        | `i32`, `f32`                   | `f32`: NaN if either is NaN; `-0.0 < 0.0`. Exact                        |
| `clamp(x, low, high)`           | `i32`, `f32`                   | `max(low, min(x, high))`, so `low` wins if `low > high`. Exact          |
| `sign(x)`                       | `i32`, `f32`                   | −1, 0, 1 (`f32`: keeps the sign of zero, NaN gives NaN). Exact          |
| `floor`, `ceil`, `trunc`        | `f32`                          | exact                                                                   |
| `round(x)`                      | `f32`                          | to the nearest integer, halves away from zero, `-0.3` gives `-0.0`. Exact |
| `sqrt(x)`                       | `f32`                          | correctly rounded                                                       |
| `pow`, `exp`, `log`, `sin`, `cos`, `tan`, `asin`, `acos`, `atan`, `atan2(y, x)`, `hypot(x, y)` | `f32` | faithfully rounded: less than 1 ulp from the exact result whenever that result is finite in `f32`; a result beyond `f32.max` gives infinity (`math.exp(89.0)`) |
| `lerp(a, b, t)`                 | `f32`                          | exactly `a + (b - a) * t` in `f32` arithmetic (three roundings); `lerp(a, b, 1.0)` need not equal `b` |
| `pi`, `tau`                     | `f32` constants                | the `f32` nearest to π and 2π                                           |

The form of a function defined on both types is chosen by the argument types; mixing `i32` and `f32` arguments is a
compile error (no implicit conversion). The basis is `StrictMath` (fdlibm, whose results the Java specification fixes
bit for bit) evaluated in double precision and rounded once to `f32`.

### 14.4 Vectors and quaternions *(M4)*

`vec2`, `vec3`, `vec4` are built-in structs of `f32` fields `x`, `y`, `z`, `w`. Construction `vec3(1.0, 2.0, 3.0)`;
component-wise `+ - * /`, scaling by `f32` on either side, unary `-`, `dot`, `cross` (`vec3`), `length`,
`lengthSquared`, `normalized`, `distance`, `lerp`.

**Quaternions are included, matrices are not.** `quat` (fields `x`, `y`, `z`, `w`) is a built-in struct with
construction from an axis and angle, multiplication, `conjugate`, `normalized`, rotation of a `vec3`, and `slerp`:
rotating and turning things toward targets is everyday gameplay logic, and a quaternion is four `f32` that scalarise
as cheaply as a `vec4`. Matrices are left out: composing transforms is the host engine's work, a `mat4` would be
sixteen scalars in every local, parameter and column, and a host that wants matrix operations in scripts can expose
them as Java methods on its own matrix class.

### 14.5 Randomness *(M2)*

The `random` namespace draws from the VM's deterministic generator:

| Function                 | Result | Meaning                                                                          |
|--------------------------|--------|----------------------------------------------------------------------------------|
| `random.nextI32(bound)`  | `i32`  | uniform in `0..bound` (`bound` excluded); traps with `invalid argument` if `bound <= 0` |
| `random.nextF32()`       | `f32`  | uniform in `[0, 1)`, a multiple of 2⁻²⁴                                          |
| `random.range(min, max)` | `i32`  | uniform in `min..=max` (both included: `random.range(1, 6)` rolls a die); traps with `invalid argument` if `min > max` |
| `random.range(min, max)` | `f32`  | `min + (max - min) * random.nextF32()` in `f32` arithmetic, but at most `max`, so in `[min, max]`; traps with `invalid argument` unless `min <= max` and `max - min` is finite (so if either is NaN) |

The form of `range` is chosen by the argument types, as for `math`; mixing `i32` and `f32` is a compile error. `random`
is not a value, and its functions are not function values (M6).

The generator is **PCG32** (PCG-XSH-RR with a 64-bit state, on PCG's default stream), with Lemire's method for the
bounded draws ([design 5.14](../design/05-14-determinism.md)): its results are a function of its seed and of the draws made, in order, the same on
every machine and every Java release. Each VM has one generator, which scripts and the host share: a host function
such as a dice roller draws from the same sequence. A new VM's generator is seeded with `0`; only the host seeds it
(`vm.random().seed(...)`), so a script cannot. Its state is part of the saved VM state (M7).
