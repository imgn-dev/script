package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/// Builds the linkage list of the unit being generated (design 2.4): each request gets the next index the first time
/// the code uses it, so the same source always gives the same entries in the same order, and the same bytes.
final class LinkageTable {

    private final Map<LinkageRequest, Integer> indices = new LinkedHashMap<>();

    /// Returns the index of `request`, adding it to the list at its first use.
    int indexOf(LinkageRequest request) {
        var index = indices.get(request);
        if (index == null) {
            index = indices.size();
            indices.put(request, index);
        }
        return index;
    }

    /// Returns the requests in index order.
    List<LinkageRequest> requests() {
        return List.copyOf(indices.keySet());
    }
}
