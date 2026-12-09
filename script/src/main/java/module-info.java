/// imgn script: a statically typed game scripting language for Java hosts, compiled to JVM bytecode with the
/// Class-File API and run against a persistent VM.
///
/// JSpecify is required statically only: its annotations document the exported API's nullness and are not needed at
/// run time. The requirement is transitive, so that a host compiled against the API reads the annotations its
/// signatures carry.
module be.imgn.script {
    requires static transitive org.jspecify;

    exports be.imgn.script;
}
