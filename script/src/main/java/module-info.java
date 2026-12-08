/// imgn script: a statically typed game scripting language for Java hosts, compiled to JVM bytecode with the
/// Class-File API and run against a persistent VM.
///
/// JSpecify is required statically only: its annotations document the exported API's nullness and are not needed at
/// run time.
module be.imgn.script {
    requires static org.jspecify;

    exports be.imgn.script;
}
