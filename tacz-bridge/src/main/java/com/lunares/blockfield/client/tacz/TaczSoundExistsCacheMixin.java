package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.client.sound.TaczSoundExistsCache;
import com.tacz.guns.client.sound.SoundPlayManager;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Upstream {@code SoundPlayManager.hasSoundResource} caches a {@code false} existence probe via
 * {@code computeIfAbsent} until the next resource reload, so one transient miss (pack not ready at
 * join/first shot, torn read) mutes that gun until reload. Drop negatives so the next shot
 * re-probes while positive hits stay cached.
 */
@Mixin(SoundPlayManager.class)
public abstract class TaczSoundExistsCacheMixin {
    @Shadow(remap = false)
    @Final
    private static Map<ResourceLocation, Boolean> SOUND_RESOURCE_EXISTS_CACHE;

    @Inject(method = "hasSoundResource", at = @At("RETURN"), remap = false)
    private static void blockfield$evictNegativeExistence(
            Minecraft minecraft, ResourceLocation soundId, CallbackInfoReturnable<Boolean> cir) {
        TaczSoundExistsCache.evictNegative(
                SOUND_RESOURCE_EXISTS_CACHE, soundId, cir.getReturnValue());
    }
}
