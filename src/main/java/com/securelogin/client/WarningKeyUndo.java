package com.securelogin.client;

import net.minecraft.client.KeyMapping;

/** One successful recommendation per game session. Do not retain screens or write history to disk. */
final class WarningKeyUndo {
    private WarningKeyRecommendation latest;

    void remember(WarningKeyRecommendation applied) {
        latest = applied;
    }

    void clear() {
        latest = null;
    }

    WarningKeyRecommendation current(KeyMapping selector) {
        // A manual edit supersedes the recommendation, even if that key becomes available again.
        if (latest != null && (latest.binding() != selector || WarningKeyConflict.plainKey(selector) != latest.key())) {
            clear();
        }
        return latest;
    }

    boolean canRestore(WarningKeyRecommendation change, KeyMapping selector, KeyMapping[] mappings,
                       KeyMapping screenshot, KeyMapping fullscreen) {
        return change != null && current(selector) == change
                && change.conflict(mappings, screenshot, fullscreen) == null;
    }
}
