## 1. Overview

imgn script is a small, statically and strongly typed language for game logic, embedded in a Java host. It reads like
a C-family language with Rust- or Swift-style declarations:

```
struct Particle {
    position: vec2,
    velocity: vec2,
    life: f32,
}

var particles: List<Particle> = [];

export fn update(dt: f32) {
    for var particle in particles {
        particle.position += particle.velocity * dt;
        particle.life -= dt;
    }
    particles.removeWhere(fn(particle) => particle.life <= 0.0);
}
```

Design principles:

- **Every type is known at compile time.** No dynamic type, no implicit conversion that loses information, no null
  outside Java values. Type errors are compile errors.
- **Values, not objects.** Structs, sum types and vectors are values without identity: assignment copies, equality
  compares fields. The compiler keeps them in JVM locals and primitive columns, so game arithmetic does not allocate.
- **Faults are not exceptions.** Expected failures are `Option` and `Result` values handled with `match`; faults such as
  division by zero are traps that end the call from the host. There is no `try`/`catch`.
- **The host decides what scripts can reach.** Scripts see only the Java classes the host declares on the engine.
