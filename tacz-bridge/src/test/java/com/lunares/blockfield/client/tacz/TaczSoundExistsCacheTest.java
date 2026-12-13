package com.lunares.blockfield.client.tacz;

import static org.junit.jupiter.api.Assertions.*;

import com.lunares.blockfield.client.sound.TaczSoundExistsCache;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

class TaczSoundExistsCacheTest {
    @Test
    void transientFalseIsEvictedSoNextShotRetries() {
        Map<ResourceLocation, Boolean> cache = new HashMap<>();
        ResourceLocation sks = ResourceLocation.fromNamespaceAndPath("tacz", "sks/sks_shoot");
        cache.put(sks, false);

        boolean result = TaczSoundExistsCache.evictNegative(cache, sks, false);

        assertFalse(result);
        assertFalse(cache.containsKey(sks), "negative probe must not stick until reload");
    }

    @Test
    void positiveHitStaysCached() {
        Map<ResourceLocation, Boolean> cache = new HashMap<>();
        ResourceLocation ak = ResourceLocation.fromNamespaceAndPath("tacz", "ak47/ak47_shoot");
        cache.put(ak, true);

        boolean result = TaczSoundExistsCache.evictNegative(cache, ak, true);

        assertTrue(result);
        assertEquals(Boolean.TRUE, cache.get(ak));
    }
}
