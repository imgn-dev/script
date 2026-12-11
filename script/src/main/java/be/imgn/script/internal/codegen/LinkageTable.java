package be.imgn.script.internal.codegen;

import be.imgn.script.internal.compiler.LinkageRequest;
import java.lang.constant.MethodTypeDesc;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Builds the linkage list of the unit being generated (design 2.4): each request gets the next index the first
/// time the code uses it, so the same source always gives the same entries in the same order, and the same
/// bytes. It also records the method type of each call through a function value the unit makes (milestone 6
/// design 2.3), whose shape installation pre-links.
final class LinkageTable {

    private final Map<LinkageRequest, Integer> indices = new LinkedHashMap<>();

    private final Set<MethodTypeDesc> valueCallTypes = new LinkedHashSet<>();

    /// Returns the index of `request`, adding it to the list at its first use.
    int indexOf(LinkageRequest request) {
        var index = indices.get(request);
        if (index == null) {
            index = indices.size();
            indices.put(request, index);
        }
        return index;
    }

    /// Records `type`, the method type of a call through a function value, `(FunctionValue, P...)R`.
    void recordValueCall(MethodTypeDesc type) {
        valueCallTypes.add(type);
    }

    /// Returns the requests in index order.
    List<LinkageRequest> requests() {
        return List.copyOf(indices.keySet());
    }

    /// Returns the method types of the calls through function values, in the order of their first use.
    List<MethodTypeDesc> valueCallTypes() {
        return List.copyOf(valueCallTypes);
    }
}
