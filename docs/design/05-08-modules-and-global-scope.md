### 5.8 Modules, global scope, attribution *(M2, M6)*

Each module has its own namespace and its own cells. The VM's global scope ([language 11.1](../language/11-scopes-snippets-and-modules.md)) holds, in M2, the
definitions the host makes, on the VM or on its engine, under dotted paths whose proper prefixes are namespaces;
`GlobalPaths` checks a path's syntax and `DefinitionTable` the conflicts between definitions and namespaces. Name lookup
goes through local scopes, the module's top-level names, then the global scope, so a module's own name hides a global
silently. M6 adds imports, resolved at compile time against a definitions snapshot of the VM (5.11), between the module
and the global scope (an import cycle is a load error); and modules publishing into the global scope with `export
global`: such definitions carry their defining module, which the VM uses for attribution (inspection, trap reporting,
timing, fault counts), and replacing one owned by another module requires a host permission.
