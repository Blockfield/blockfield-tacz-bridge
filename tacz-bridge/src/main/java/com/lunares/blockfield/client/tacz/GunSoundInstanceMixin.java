package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.tacz.guns.client.sound.GunSoundInstance;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.AbstractSoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Upstream {@code GunSoundInstance.<init>} starts {@code y} at {@code entity.getY()} (feet) and
 * hardcodes quadratic distance falloff against {@code mc.player.position()} with {@code
 * Attenuation.NONE}. Start at the shooter's eye height and delegate remote distance attenuation to
 * {@link SoundPipeline#inverseDistanceGain(float, float)} so TaCZ shares one distance curve with
 * the central pipeline while keeping local 1P shots unattenuated.
 */
@Mixin(GunSoundInstance.class)
public abstract class GunSoundInstanceMixin extends AbstractSoundInstance {
    protected GunSoundInstanceMixin(
            SoundEvent soundEvent, SoundSource source, RandomSource random) {
        super(soundEvent, source, random);
    }

    @Inject(
            method =
                    "<init>(Lnet/minecraft/sounds/SoundEvent;"
                            + "Lnet/minecraft/sounds/SoundSource;FF"
                            + "Lnet/minecraft/world/entity/Entity;I"
                            + "Lnet/minecraft/resources/ResourceLocation;ZZ)V",
            at = @At("RETURN"),
            require = 1)
    private void blockfield$startAtEyeAndUnifiedDistance(
            SoundEvent soundEvent,
            SoundSource source,
            float volume,
            float pitch,
            Entity entity,
            int soundDistance,
            ResourceLocation registryName,
            boolean mono,
            boolean relative,
            CallbackInfo ci) {
        if (relative || entity == null) {
            return;
        }
        this.y = entity.getEyeY();
        var mc = Minecraft.getInstance();
        if (mc.player == null || soundDistance <= 0) {
            return;
        }
        if (entity == mc.player) {
            this.volume = volume;
            return;
        }
        Vec3 listenerPos = BlockfieldClientBridges.host().soundCameraPosition(mc);
        float dist = (float) Math.sqrt(listenerPos.distanceToSqr(this.x, this.y, this.z));
        if (BlockfieldClientBridges.host().isSoundPipelineEnabled()) {
            this.volume =
                    volume
                            * BlockfieldClientBridges.host()
                                    .soundInverseDistanceGain(dist, soundDistance);
        } else {
            float attenuated = volume * (1.0f - Math.min(1.0f, dist / soundDistance));
            this.volume = attenuated * attenuated;
        }
    }
}
