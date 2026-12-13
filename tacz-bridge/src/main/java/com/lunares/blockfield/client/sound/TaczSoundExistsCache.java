package com.lunares.blockfield.client.sound;

import java.util.Map;
import net.minecraft.resources.ResourceLocation;

/**
 * TaCZ caches "sound resource missing" until the next resource reload. A transient lookup failure
 * (pack not ready at join/first use, torn read) then mutes that gun until reload. Keep positive
 * hits cached, never retain a negative.
 */
public final class TaczSoundExistsCache {
    private TaczSoundExistsCache() {}

    public static boolean evictNegative(
            Map<ResourceLocation, Boolean> cache, ResourceLocation id, boolean exists) {
        if (!exists) {
            cache.remove(id);
        }
        return exists;
    }
}
