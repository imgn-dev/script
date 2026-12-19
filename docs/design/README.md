# Design

The architecture of imgn script: how the project is built, how the compiler is structured, how compiled code runs
against a VM, and the strategies chosen for the hard problems of the brief. The language itself is specified in the
[language reference](../language/README.md); requirements are in [PROJECT_BRIEF.md](../PROJECT_BRIEF.md).

**Status of this document.** Milestone 0 drafted the whole architecture. Sections are tagged with the milestones
that implemented them, for example *(M2)*; each implementing milestone refined its sections, and its design document
says what changed and why. Milestones 0 to 10 are implemented: every section, *(M10)* included, describes the code as
it is. Each milestone's own design, plan and reviews are in `docs/milestones/`.

## Contents

One file per chapter, with its subsections listed below it. Chapters 3 and 5, the longest, have one file per
subsection instead; the introduction of each is in the file of its first subsection, and 3.1 and 3.2 share one file.

- [1. Project and build *(M0)*](01-project-and-build.md)
  - 1.1 Repository layout
  - 1.2 Maven
  - 1.3 Consequences of the parent's static analysis for compiler code
  - 1.4 Benchmarks and examples
- [2. Public API *(M0 subset, M2, M3, M4, M5, M6, M7, M8, M9, M10; shape for all milestones)*](02-public-api.md)
- [3. Compiler pipeline](03-01-pipeline-lexer-and-parser.md)
  - [3.1 Lexer *(M0, comment spans M9)*](03-01-pipeline-lexer-and-parser.md)
  - [3.2 Parser *(M0, syntax tree exposed M9, stable after M10)*](03-01-pipeline-lexer-and-parser.md)
  - [3.3 Binder and checker *(M0, grows every milestone)*](03-03-binder-and-checker.md)
  - [3.4 Lowering *(M1, M4, M5, M10)*](03-04-lowering.md)
  - [3.5 Emitter *(M0, functions and locals M1, Java calls M3, data types M4, collections M5, metering M8, coroutines M10)*](03-05-emitter.md)
  - [3.6 Diagnostics *(M0, rendering M1, source order M2)*](03-06-diagnostics.md)
  - [3.7 Pattern analysis *(M4)*](03-07-pattern-analysis.md)
  - [3.8 Editor API *(M9, M10; stable tree and compiled sources after M10)*](03-08-editor-api.md)
- [4. Data layout *(M4, M5, M6, M8, M9, M10)*](04-data-layout.md)
  - 4.1 Scalarisation of structs and sum types *(M4)*
  - 4.2 Structure-of-arrays storage *(M5, M6, M8, M9)*
  - 4.3 Value semantics, pins and loans *(M5, M6, M8, M10)*
  - 4.4 Match compilation *(M4)*
- [5. Runtime model](05-01-engine-and-vm.md)
  - [5.1 Engine and VM *(M0 minimal, M2, M3, M4, M5, M6, M7)*](05-01-engine-and-vm.md)
  - [5.2 How generated code reaches VM state *(M0, M2, M3, M4, M5, M6, M7, M9, M10)*](05-02-generated-code-and-vm-state.md)
  - [5.3 Class definition, loading and unloading *(M0, M2, M3, M4, M6, M7, M9, M10)*](05-03-class-loading.md)
  - [5.4 The compiler-runtime allowlist *(M0, grows; enforced from M0)*](05-04-compiler-runtime-allowlist.md)
  - [5.5 Calls *(M1, M2, M3, M4, M5, M6, M9)*](05-05-calls.md)
  - [5.6 Traps *(M0 minimal, M1, M2, M3, M4, M5, M6, M8, M9, M10)*](05-06-traps.md)
  - [5.7 Resource limits *(M8, M10, after M10)*](05-07-resource-limits.md)
  - [5.8 Modules, global scope, attribution *(M2, M6, M7, M9, M10, after M10)*](05-08-modules-and-global-scope.md)
  - [5.9 Incremental definition and redefinition *(M2, M4, M6, M7)*](05-09-redefinition.md)
  - [5.10 Snippets *(M2, M4, M5, M6, M9, after M10)*](05-10-snippets.md)
  - [5.11 Threading, snapshots and installation *(M2, M4, M5, M6)*](05-11-threading-and-snapshots.md)
  - [5.12 Function values, events, coroutines *(M6, M7, M8, M10, after M10)*](05-12-function-values-events-coroutines.md)
  - [5.13 Serialization and hot reload *(M7, M8, M9, M10)*](05-13-serialization-and-hot-reload.md)
    - 5.13.1 Code handling
    - 5.13.2 What is saved, and when
    - 5.13.3 The binary format
    - 5.13.4 Writing
    - 5.13.5 Reading untrusted input
    - 5.13.6 Function identity and binding
    - 5.13.7 Codecs for Java values
    - 5.13.8 Schema evolution
    - 5.13.9 Restore
    - 5.13.10 Hot reload
    - 5.13.11 Determinism across the boundary
    - 5.13.12 Public API and exceptions
    - 5.13.13 Sandbox
    - 5.13.14 Known limits
    - 5.13.15 Performance
    - 5.13.16 Questions for the owner
    - 5.13.17 Later milestones
  - [5.14 Determinism](05-14-determinism.md)
  - [5.15 Declared Java classes *(M3, M4, M7; deny by default and listing after M10)*](05-15-declared-java-classes.md)
  - [5.16 Struct records *(M4)*](05-16-struct-records.md)
  - [5.17 Host arrays *(M5, M7)*](05-17-host-arrays.md)
  - [5.18 Tooling *(M9, M10)*](05-18-tooling.md)
  - [5.19 Values at the host boundary](05-19-host-values.md)
  - [5.20 Allocation and preparation *(after M10)*](05-20-allocation-and-preparation.md)
    - 5.20.1 What allocates
    - 5.20.2 Counting what scripts allocate
    - 5.20.3 Measuring the heap
    - 5.20.4 Preparation
- [6. Testing *(M0, grows every milestone)*](06-testing.md)
