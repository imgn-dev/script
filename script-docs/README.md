# Script documentation

The site published at [imgn.dev/script](https://imgn.dev/script/): the guide, whose pages are in
[src/main/markdown](src/main/markdown), and the language reference, whose pages stay in
[docs/language](../docs/language) (with [docs/DIAGNOSTICS.md](../docs/DIAGNOSTICS.md)) and are published under
`reference/`. `SiteGenerator` turns both into HTML in `target/guide` when the module is packaged. This module is not
published.

## Pages

- A guide page is a Markdown file of `src/main/markdown`, listed in `pages.txt` in the order of the navigation, with
  exactly one level-1 heading, its title. `index.md` is the home page.
- The reference's pages are listed in `reference.txt`, relative to the repository; every Markdown file of
  `docs/language` must be listed. A new chapter needs a line there.
- Links: to a page by its relative path, as on GitHub (`modules.md#imports`, or
  `../../../../docs/language/05-declarations.md#53-functions` from the guide); to the API with
  `api:be.imgn.script.Engine`; to the web with `https://`. A link to another file of the repository goes to GitHub.
  A broken link or heading fails the build; so do images and raw HTML.

## Code blocks

Every block of the guide is fenced, and its info string says how the build checks it:

| Fence | Checked by | What the block must be |
|---|---|---|
| `java` | `ExampleBlocksTest` | verbatim (leading indentation aside) in a file of `src/test/java/be/imgn/script/docs/examples/<page>/`, which a test of that package runs, or of `src/test/resources/modules/<page>/` for a module declaration, which a test compiles |
| `script` | `ScriptBlocksTest` | compiles, runs, and prints what its comments say, without error or trap |
| `script invalid` | `ScriptBlocksTest` | reports the errors its comments say, and no other diagnostic; the site marks it "Does not compile" |
| `script trap` | `ScriptBlocksTest` | traps where its comment says; the site marks it "Traps" |
| `xml`, `shell`, `text` | nothing | setup, commands, plain output |

`<page>` is the page's file name without `.md` and hyphens: `java-classes.md` is `javaclasses`.

Script blocks state their outcome with the comments of the script test suite
([script/src/test/scripts/README.md](../script/src/test/scripts/README.md)), of which the guide uses these:

- `// expect: text` on a line that prints `text` (`// expect:` alone for an empty line);
- `// expect error E0210: message` (or `warning W0001`) on the line the diagnostic starts on;
- `// expect trap: description` on the line that traps;
- `// module: name`, alone on its line, to start a module (a dotted name, `monsters.skeleton`, is the script
  `monsters/skeleton.script`); the code before the first is the module `main`. The modules load in order, so a later
  one can import an earlier one.

**Fixtures.** A block runs on a new VM of `Engine.create()`, unless its fence names a fixture:
`script fixture=Heroes` runs it on the fixture `Heroes`, a class of the page's example package that implements
`be.imgn.script.docs.Fixture`: it gives the engine (declared classes, host functions), prepares each VM (globals),
and may run the block once it is loaded (calls, `vm.advance`). What the fixture's calls print counts as the block's
output. The fixture's own code can be what the page's `java` blocks show.

**Scripts the examples load.** A Java example that loads a script file keeps it in
`src/test/resources/be/imgn/script/docs/examples/<page>/`, and the page shows it whole, as a `script` block:
`ScriptBlocksTest` checks that the file is one of the page's blocks.

The reference's blocks are not checked; those without an info string are highlighted as script code.

## Building

```shell
./mvnw verify -pl script-docs -am      # the tests, then the site in script-docs/target/guide
./mvnw test -pl script-docs -Dtest=ScriptBlocksTest   # once script is installed: the script blocks alone
```

To preview the site, serve `target/guide` and open it in a browser; the API links work once the API documentation
is built into it:

```shell
scripts/javadoc.sh . script-docs/target/guide/api/latest
jwebserver -d "$PWD/script-docs/target/guide" -p 8000
```

The site is published by the [API docs workflow](../.github/workflows/docs.yml), which runs
[scripts/docs-site.sh](../scripts/docs-site.sh): with each release, or by hand with its `guide` action.
