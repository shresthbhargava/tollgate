package dev.tollgate.cache;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Decides whether a semantically similar question may reuse a cached answer. Embedding models see
 * "refund order 4812" and "refund order 4813" as almost identical, but they need different answers.
 */
public final class SafetyGuard {

    private final Set<GuardCheck> enabled;

    public SafetyGuard(Collection<GuardCheck> enabled) {
        this.enabled = enabled == null || enabled.isEmpty()
                ? EnumSet.noneOf(GuardCheck.class)
                : EnumSet.copyOf(enabled);
    }

    /** The checks the two questions fail. Empty means the cached answer may be reused. */
    public List<GuardCheck> differences(String question, String cachedQuestion) {
        List<GuardCheck> failed = new ArrayList<>();
        for (GuardCheck check : enabled) {
            if (check.differs(question, cachedQuestion)) {
                failed.add(check);
            }
        }
        return failed;
    }
}
