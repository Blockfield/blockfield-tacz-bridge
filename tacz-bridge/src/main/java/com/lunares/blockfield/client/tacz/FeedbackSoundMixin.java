package com.lunares.blockfield.client.tacz;

import com.tacz.guns.client.resource.GunDisplayInstance;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Глушит прямые вызовы звуков попаданий/киллов TaCZ: те же звуки TaCZ ({@code tacz:flesh_hit},
 * {@code tacz:head_hit}, {@code tacz:kill}) проигрывает {@code HitFeedbackSound} централизованно
 * для всех источников урона с учётом громкости из настроек звука. Конфиги TaCZ Tweaks не трогаем.
 */
@Mixin(com.tacz.guns.client.sound.SoundPlayManager.class)
public abstract class FeedbackSoundMixin {
    @Inject(method = "playHeadHitSound", at = @At("HEAD"), cancellable = true, remap = false)
    private static void blockfield$suppressHeadHitSound(
            LivingEntity entity, GunDisplayInstance display, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "playFleshHitSound", at = @At("HEAD"), cancellable = true, remap = false)
    private static void blockfield$suppressFleshHitSound(
            LivingEntity entity, GunDisplayInstance display, CallbackInfo ci) {
        ci.cancel();
    }

    @Inject(method = "playKillSound", at = @At("HEAD"), cancellable = true, remap = false)
    private static void blockfield$suppressKillSound(
            LivingEntity entity, GunDisplayInstance display, CallbackInfo ci) {
        ci.cancel();
    }
}
