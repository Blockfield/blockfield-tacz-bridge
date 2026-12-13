package com.lunares.blockfield.client.mixin.lrtactical;

import com.alrex.parcool.api.Stamina;
import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.lunares.blockfield.common.combat.KnifeDrawGate;
import com.lunares.blockfield.common.item.KitKnife;
import com.lunares.blockfield.network.packet.KnifeAimC2SPacket;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The client half of the server's exhaustion and draw gates ({@code KnifeCombat.swing}). Every LR
 * swing, pressed or auto-repeated, animates only after {@code preAttack} returns true and sends its
 * packet from inside it, so refusing here drops the animation, the sound, stamina and both packets
 * together.
 *
 * <p>On protocol 14+ servers, after switching to the knife the client flushes vanilla's slot switch
 * packet, notifies the server of its monotonic switch sequence id, and reconciles with the server's
 * ready schedule ({@link KnifeDrawReady}) while never hard-locking past its own predicted draw time
 * during network stalls (the server stays authoritative and rejects early swings). Older servers
 * use the plain local time gate.
 *
 * <p>A knife swing that passes also sends the crosshair target first ({@link KnifeAimC2SPacket}),
 * so it reaches the server before LR's packet.
 */
@Pseudo
@Mixin(targets = "me.xjqsh.lrtactical.capability.CombatProperties")
public abstract class KnifeExhaustedSwingMixin {
    @Shadow(remap = false)
    @Final
    private Player player;

    @Unique private final KnifeDrawGate.Tracker blockfield$drawGate = new KnifeDrawGate.Tracker();

    @Unique
    private void blockfield$observeDraw(Minecraft mc, LocalPlayer local, long now) {
        BlockfieldClientBridges.host().syncKnifeDrawLife(local, !local.isDeadOrDying());
        if (local.isDeadOrDying()) return;
        ItemStack hand = local.getMainHandItem();
        boolean knifeHeld = KitKnife.is(hand);
        boolean firstSeen = !blockfield$drawGate.hasSeen();
        boolean realSwitch =
                blockfield$drawGate.observe(
                        knifeHeld,
                        local.getInventory().selected,
                        hand,
                        now,
                        BlockfieldClientBridges.host().isTabletFreshDeploy(System.nanoTime()));
        if (!knifeHeld) {
            BlockfieldClientBridges.host().onNotHoldingKnife();
            return;
        }
        if (realSwitch || firstSeen || BlockfieldClientBridges.host().activeKnifeDrawSeq() == 0) {
            // Flush vanilla's SetCarriedItemPacket first so it precedes KnifeReadyRequest on TCP.
            BlockfieldClientBridges.host().ensureHasSentCarriedItem(mc);
            long resendAfter =
                    (realSwitch ? blockfield$drawGate.drawUntilTick() : now)
                            + BlockfieldClientBridges.host().knifeResendAfterTicks();
            BlockfieldClientBridges.host().onSwitchToKnife(now, resendAfter);
        } else {
            BlockfieldClientBridges.host().maybeRequestKnifeReady(blockfield$drawGate, now);
        }
    }

    // The equip switch is observed every client tick, mirroring the server authority
    // (KnifeCombat.tick): observing only inside preAttack would miss the gun held between two
    // attacks and never arm the gate. Uses local.tickCount so ClientboundSetTimePacket jitter
    // cannot shift the unlock clock forward or backward.
    @Inject(method = "tick", remap = false, at = @At("HEAD"))
    private void blockfield$trackDrawSwitch(CallbackInfo ci) {
        if (!(player instanceof LocalPlayer local)) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        blockfield$observeDraw(mc, local, local.tickCount);
    }

    @Inject(method = "preAttack", remap = false, at = @At("HEAD"), cancellable = true)
    private void blockfield$noSwingWhenExhausted(
            @Coerce Object action,
            Vec3 origin,
            Vec3 direction,
            CallbackInfoReturnable<Boolean> cir) {
        if (player instanceof LocalPlayer local && KitKnife.is(local.getMainHandItem())) {
            Minecraft mc = Minecraft.getInstance();
            long now = local.tickCount;
            blockfield$observeDraw(mc, local, now);
            if (BlockfieldClientBridges.host().shouldBlockKnifeSwing(blockfield$drawGate, now)) {
                cir.setReturnValue(false);
                return;
            }
        }
        if (player instanceof LocalPlayer
                && (BlockfieldClientBridges.host().isPreMatchNoAttacks()
                        || (KitKnife.is(player.getMainHandItem())
                                && Stamina.get(player).isExhausted()))) {
            cir.setReturnValue(false);
        } else if (player instanceof LocalPlayer
                && KitKnife.is(player.getMainHandItem())
                && ClientPlayNetworking.canSend(KnifeAimC2SPacket.TYPE)) {
            ClientPlayNetworking.send(
                    new KnifeAimC2SPacket(
                            Minecraft.getInstance().hitResult instanceof EntityHitResult hit
                                            && hit.getEntity() instanceof LivingEntity
                                    ? hit.getEntity().getId()
                                    : KnifeAimC2SPacket.NONE));
        }
    }
}
