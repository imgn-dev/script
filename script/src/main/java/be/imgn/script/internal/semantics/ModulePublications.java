package be.imgn.script.internal.semantics;

import be.imgn.script.internal.vm.DefinitionFingerprint;
import be.imgn.script.internal.vm.Signature.CallableSignature;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;

/// What a module publishes into the global scope, and what it uses of what other modules published (milestone 6
/// design 7.2, 7.3).
///
/// @param published the symbols of the declarations it publishes with `export global`, in source order; each
///     is published at the path of its name
/// @param replaced the signature, as it was compiled against, of each function another definer owns that the
///     module replaces with the host's permission, by path, in source order
/// @param uses the fingerprint of each publication of another module it uses, by path, in the order of first
///     use (design 6.5)
public record ModulePublications(
        List<Symbol> published, SequencedMap<String, CallableSignature> replaced, List<DefinitionFingerprint> uses) {

    /// What a snippet, or a module that publishes and uses nothing, has.
    public static final ModulePublications NONE = new ModulePublications(List.of(), new LinkedHashMap<>(), List.of());

    public ModulePublications {
        published = List.copyOf(published);
        replaced = Collections.unmodifiableSequencedMap(new LinkedHashMap<>(replaced));
        uses = List.copyOf(uses);
    }

    /// Returns these publications, with `publicationUses` as the uses.
    ModulePublications withUses(List<DefinitionFingerprint> publicationUses) {
        return new ModulePublications(published, replaced, publicationUses);
    }
}
