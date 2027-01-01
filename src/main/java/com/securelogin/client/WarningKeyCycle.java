package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.KeyModifier;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Ordered snapshot for the Key Binds screen. The bindings themselves can be reassigned in place. */
record WarningKeyCycle(InputConstants.Key key, List<KeyMapping> owners) {
    static WarningKeyCycle find(KeyMapping selector, KeyMapping[] mappings,
                                KeyMapping screenshot, KeyMapping fullscreen) {
        int code = WarningKeyConflict.plainKey(selector);
        if (!CodeWarningShortcut.supported(code)) return null;
        var owners = new ArrayList<KeyMapping>();
        // These global actions run before the GUI, even outside their normal context.
        if (screenshot != selector && WarningKeyConflict.plainKey(screenshot) == code) owners.add(screenshot);
        if (fullscreen != selector && fullscreen != screenshot && WarningKeyConflict.plainKey(fullscreen) == code) {
            owners.add(fullscreen);
        }
        var scope = selector.getKeyConflictContext();
        IdentityHashMap<KeyMapping, Boolean> seen = null;
        for (var candidate : mappings) {
            if (candidate == selector || candidate == screenshot || candidate == fullscreen
                    || WarningKeyConflict.plainKey(candidate) != code) continue;
            // Two different mod actions can have the same translation key.
            if (seen == null) seen = new IdentityHashMap<>(4);
            if (seen.put(candidate, Boolean.TRUE) == null && WarningKeyConflict.overlaps(scope, candidate)) {
                owners.add(candidate);
            }
        }
        return owners.isEmpty() ? null : new WarningKeyCycle(selector.getKey(), List.copyOf(owners));
    }

    int size() {
        return owners.size();
    }

    WarningKeyConflict at(int index) {
        return new WarningKeyConflict(owners.get(index), size() - 1, key, KeyModifier.NONE);
    }

    boolean sameOrder(WarningKeyCycle previous) {
        if (previous == null || !key.equals(previous.key) || size() != previous.size()) return false;
        for (int i = 0; i < size(); i++) {
            if (owners.get(i) != previous.owners.get(i)) return false;
        }
        return true;
    }

    int retainedIndex(WarningKeyCycle previous, int index) {
        return index >= 0 && index < size() && sameOrder(previous) ? index : -1;
    }

    int nextIndex(int current) {
        return current >= 0 && current < size() - 1 ? current + 1 : 0;
    }
}
