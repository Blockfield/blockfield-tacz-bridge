package com.lunares.blockfield.client.sound;

import com.lunares.blockfield.network.packet.DistantShotS2CPacket;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.client.sound.GunSoundInstance;
import com.tacz.guns.init.ModSounds;
import com.tacz.guns.sound.SoundManager;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.phys.Vec3;

/**
 * Beyond-close-range TaCZ shots: the server ships the shooter's eye position, so these play at that
 * exact spot without occlusion muffling or relocation. A tracked shooter inside the native audible
 * radius (TaCZ plays its own packet there) is ignored here, so near audio is unchanged; past the
 * native cutoff the supplement plays even for tracked shooters — tracking reaches further than the
 * native radius, and that ring would otherwise stay silent.
 *
 * <p>The skip boundary is the runtime native radius from the packet (after the silence distance
 * modifier), compared strict like upstream; pre-fix packets without it fall back to 64/16. Reports
 * are capped far below the shared static pool so distant automatic fire cannot mute the listener's
 * own sounds.
 *
 * <p>The sound instance is TaCZ's own, bound to a client-only zero-height marker at the packet eye
 * position, so range falloff and resource lookup match the tracked path exactly. ponytail: drop the
 * marker if TaCZ ever ships a positional (entity-free) play path.
 */
public final class DistantShotPlayer {
    private DistantShotPlayer() {}

    /** Pre-fix native 3p cutoff (tacz-common DefaultGunFireSoundDistance), fallback only. */
    static final double NATIVE_SHOOT_RANGE = 64.0;

    /** Pre-fix silenced cutoff, fallback only. */
    static final double NATIVE_SILENCED_RANGE = 16.0;

    /**
     * Reports stay far below Minecraft 1.21.1's 255 static-source pool: 20 automatic shooters at
     * ~16 rounds/s each would otherwise pin hundreds of sources for the ~3 s tail of every
     * third-person sample.
     */
    static final int MAX_DISTANT = 32;

    private static final ArrayDeque<Active> ACTIVE = new ArrayDeque<>();

    private static long seq;

    private record Active(GunSoundInstance instance, long claimSeq, double distSqr) {}

    /**
     * Audible unless the native packet already covered it: tracked shooter inside the runtime
     * native radius (strict, like upstream). Untracked listeners always play — native never reaches
     * them. Pure for unit coverage of the silent-ring gate.
     */
    static boolean audible(
            boolean shooterTracked, double actualDistance, int nativeRadius, boolean silenced) {
        if (!shooterTracked) {
            return true;
        }
        double cutoff =
                nativeRadius >= 0
                        ? nativeRadius
                        : (silenced ? NATIVE_SILENCED_RANGE : NATIVE_SHOOT_RANGE);
        return actualDistance * actualDistance >= cutoff * cutoff;
    }

    static boolean admit(Active candidate) {
        var manager = Minecraft.getInstance().getSoundManager();
        ACTIVE.removeIf(active -> !manager.isActive(active.instance()));
        var claims = new ArrayList<DistantShotBudget.Claim>(ACTIVE.size() + 1);
        for (var active : ACTIVE) {
            claims.add(new DistantShotBudget.Claim(active.claimSeq(), active.distSqr()));
        }
        var incoming = new DistantShotBudget.Claim(candidate.claimSeq(), candidate.distSqr());
        List<DistantShotBudget.Claim> drop =
                DistantShotBudget.evictFor(claims, incoming, MAX_DISTANT);
        for (var claim : drop) {
            if (claim.equals(incoming)) {
                return false;
            }
            ACTIVE.stream()
                    .filter(active -> active.claimSeq() == claim.seq())
                    .findFirst()
                    .ifPresent(
                            evicted -> {
                                evicted.instance().setStop();
                                ACTIVE.remove(evicted);
                            });
        }
        ACTIVE.addLast(candidate);
        return true;
    }

    public static void play(DistantShotS2CPacket packet) {
        if (packet == null || !packet.valid() || packet.distance <= 0) {
            return;
        }
        var mc = Minecraft.getInstance();
        var level = mc.level;
        var listener = mc.player;
        if (level == null || listener == null) {
            return;
        }
        Vec3 source = new Vec3(packet.x, packet.y, packet.z);
        boolean tracked = level.getEntity(packet.shooterId) instanceof LivingEntity;
        double actual = Math.sqrt(listener.distanceToSqr(source.x, source.y, source.z));
        boolean silenced = SoundManager.SILENCE_3P_SOUND.equals(packet.soundName);
        if (!audible(tracked, actual, packet.nativeDistance, silenced)) {
            return;
        }
        float volume = Mth.clamp(packet.volume, 0f, 2f);
        float pitch = Float.isFinite(packet.pitch) ? Mth.clamp(packet.pitch, 0.5f, 2f) : 1f;
        if (volume <= 0f) {
            return;
        }
        ResourceLocation gunId = ResourceLocation.tryParse(packet.gunId);
        ResourceLocation gunDisplayId = ResourceLocation.tryParse(packet.gunDisplayId);
        if (gunId == null || gunDisplayId == null) {
            return;
        }
        TimelessAPI.getGunDisplay(gunDisplayId, gunId)
                .ifPresent(
                        index -> {
                            ResourceLocation soundId = index.getSounds(packet.soundName);
                            if (soundId == null) {
                                return;
                            }
                            var anchor = new Marker(EntityType.MARKER, level);
                            anchor.setPos(source.x, source.y, source.z);
                            boolean mono =
                                    SoundManager.SHOOT_3P_SOUND.equals(packet.soundName)
                                            || SoundManager.SILENCE_3P_SOUND.equals(
                                                    packet.soundName);
                            var instance =
                                    new GunSoundInstance(
                                            ModSounds.GUN,
                                            SoundSource.PLAYERS,
                                            volume,
                                            pitch,
                                            anchor,
                                            packet.distance,
                                            soundId,
                                            mono);
                            double distSqr = listener.distanceToSqr(source.x, source.y, source.z);
                            if (admit(new Active(instance, ++seq, distSqr))) {
                                mc.getSoundManager().play(instance);
                            }
                        });
    }
}
