# The imgn script language

This is the language reference: lexical structure, grammar, types and typing rules, and the runtime semantics a
script can observe. The architecture behind it is in the [design documents](../design/README.md).

**Status of this document.** Milestone 0 drafted the whole language so that every later milestone refined one
coherent design. Each section is tagged with the milestone that implemented it, for example *(M4)*, and each
milestone's design document records what it changed. Milestones 0 to 10 are implemented: every section, *(M10)*
included, describes what works today.

## Contents

One file per chapter, with its subsections listed below it.

- [1. Overview](01-overview.md)
- [2. Source files and modules *(M0, M1; module variables M2, modules M6, restore and reload M7)*](02-source-files-and-modules.md)
- [3. Lexical structure *(M0; additions M1+)*](03-lexical-structure.md)
  - 3.1 Whitespace and comments
  - 3.2 Identifiers and keywords
  - 3.3 Literals
  - 3.4 Operators and punctuation
- [4. Types *(function types and `Subscription` M6, `Coroutine` M10)*](04-types.md)
  - 4.1 Overview
  - 4.2 Type equivalence
  - 4.3 No implicit conversions
  - 4.4 Assignability *(M3)*
- [5. Declarations *(exports M6)*](05-declarations.md)
  - 5.1 Variables *(local M1, module M2, exported M6)*
  - 5.2 Constants *(M1)*
  - 5.3 Functions *(M1; exports M6)*
  - 5.4 Structs *(M4)*
  - 5.5 Sum types *(M4)*
  - 5.6 Option and Result *(M4)*
  - 5.7 Operator definitions *(M4)*
  - 5.8 Event handlers and coroutines *(M6, M10)*
- [6. Expressions](06-expressions.md)
  - 6.1 Precedence
  - 6.2 Arithmetic *(M0)*
  - 6.3 Comparison and equality *(M0, string ordering M1, collections M5)*
  - 6.4 Logic *(M0)*
  - 6.5 Strings *(M0, members M1)*
  - 6.6 Blocks as expressions *(M1)*
  - 6.7 Calls and member access
  - 6.8 Conversions *(M1)*
  - 6.9 String interpolation *(M1)*
  - 6.10 Text form of values *(M0; structs M4, collections M5)*
  - 6.11 Lambdas and function values *(M6, M7)*
  - 6.12 Java objects *(M3)*
- [7. Statements *(M1, unless noted)*](07-statements.md)
- [8. Pattern matching *(M4; the `if let` subset M3)*](08-pattern-matching.md)
  - 8.1 The match expression
  - 8.2 Patterns
  - 8.3 Exhaustiveness and reachability
  - 8.4 `if let` *(M3 subset; M4)*
- [9. Collections *(M5; members that take a function M6; saves M7; limits M8; inspection M9)*](09-collections.md)
  - 9.1 Types
  - 9.2 Literals and creation
  - 9.3 Members and indexing
  - 9.4 Loops
  - 9.5 Value semantics
  - 9.6 Element access and `for var`
  - 9.7 Host arrays
  - 9.8 Cost and limits
  - 9.9 What is not supported
- [10. Java integration *(M3; callbacks M6; saves M7)*](10-java-integration.md)
  - 10.1 Declared classes
  - 10.2 Types
  - 10.3 Members
  - 10.4 Overload resolution
  - 10.5 Java primitives
  - 10.6 Nullness
  - 10.7 Exceptions
  - 10.8 What scripts cannot reach
  - 10.9 Records *(M4)*
  - 10.10 Host arrays *(M5, M7)*
  - 10.11 Functions as Java callbacks *(M6)*
  - 10.12 Java values in saves *(M7)*
  - 10.13 Script content in the host
- [11. Scopes, snippets and modules *(M2; modules and publishing M6; reload M7; console and timing M9)*](11-scopes-snippets-and-modules.md)
  - 11.1 The global scope *(M2; publishing and replacement M6; timing M9)*
  - 11.2 Snippets *(M2, console M9)*
  - 11.3 Modules and imports *(M6, M7, M9; module paths after M10)*
- [12. Events *(M6; restore and reload M7; limits and fault isolation M8)*](12-events.md)
  - 12.1 Declaring events
  - 12.2 Declared handlers
  - 12.3 Subscriptions
  - 12.4 Raising
  - 12.5 Dispatch
- [13. Coroutines *(M10)*](13-coroutines.md)
  - 13.1 Coroutine functions
  - 13.2 Starting
  - 13.3 Suspending
  - 13.4 The handle
  - 13.5 Time
  - 13.6 Saves and changed code
- [14. Standard library](14-standard-library.md)
  - 14.1 Printing *(M0)*
  - 14.2 Numbers *(M1)*
  - 14.3 Deterministic math *(M1)*
  - 14.4 Vectors and quaternions *(M4)*
  - 14.5 Randomness *(M2)*
- [15. Runtime errors *(M0 for division, M1, M2; M3, M4, M5, M6, M7, M8, M9)*](15-runtime-errors.md)
- [16. Grammar summary](16-grammar-summary.md)
  - 16.1 Implemented grammar
