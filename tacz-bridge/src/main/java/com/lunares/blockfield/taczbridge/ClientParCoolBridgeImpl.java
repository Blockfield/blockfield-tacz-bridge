package com.lunares.blockfield.taczbridge;

import com.alrex.parcool.api.Stamina;
import com.alrex.parcool.api.client.gui.ParCoolHUDEvent;
import com.alrex.parcool.client.input.KeyBindings;
import com.alrex.parcool.common.action.impl.Crawl;
import com.alrex.parcool.common.action.impl.FastRun;
import com.alrex.parcool.common.attachment.Attachments;
import com.alrex.parcool.common.attachment.common.Parkourability;
import com.alrex.parcool.common.network.payload.ActionStateBroadcastPayload;
import com.alrex.parcool.config.ParCoolConfig;
import com.alrex.parcool.fabric.ParCoolEvents;
import com.lunares.blockfield.client.animation.RemoteParCoolPresentation;
import com.lunares.blockfield.common.bridge.ClientParCoolBridge;
import com.lunares.blockfield.common.combat.AnimationPolicy;
import com.lunares.blockfield.common.combat.CombatStamina;
import com.lunares.blockfield.common.combat.ObserverReducer;
import com.lunares.blockfield.common.combat.ParCoolFrame;
import com.lunares.blockfield.network.packet.ParCoolIntentC2SPacket;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;

@Environment(EnvType.CLIENT)
public final class ClientParCoolBridgeImpl implements ClientParCoolBridge {
    private static final boolean PARCOOL_LOADED = FabricLoader.getInstance().isModLoaded("parcool");

    private static Object fastRunControl;
    private static Method fastRunGet;
    private static Method fastRunSet;
    private static boolean fastRunResolved;

    @Override
    public void resetStaminaForNewLife(LocalPlayer player) {
        if (!PARCOOL_LOADED || player == null) return;
        var stamina = player.getAttachedOrCreate(Attachments.STAMINA);
        var parkour = Parkourability.get(player);
        if (parkour != null && !parkour.limitationIsNotSynced()) {
            stamina = stamina.updateMax(player);
        }
        if (parkour != null) {
            var crawl = parkour.get(Crawl.class);
            if (crawl != null) crawl.toggleStatus = false;
        }
        var fresh = CombatStamina.newLife(stamina);
        player.setAttached(Attachments.STAMINA, fresh);
        var speed = player.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null) {
            speed.removeModifier(
                    ResourceLocation.fromNamespaceAndPath("parcool", "exhausted.speed"));
        }
        fresh.sync(player);
    }

    @Override
    public void cancelCrawl(LocalPlayer player) {
        if (!PARCOOL_LOADED || player == null) return;
        var parkour = Parkourability.get(player);
        if (parkour == null) return;
        var crawl = parkour.get(Crawl.class);
        if (crawl == null) return;
        crawl.toggleStatus = false;
        if (crawl.isDoing()) crawl.finish(player);
    }

    @Override
    public void consumeStamina(LocalPlayer player, int amount) {
        if (!PARCOOL_LOADED || player == null) return;
        Stamina.get(player).consume(amount);
    }

    @Override
    public StaminaSnapshot stamina(Player player) {
        if (!PARCOOL_LOADED || player == null) return StaminaSnapshot.EMPTY;
        var s = Stamina.get(player);
        return new StaminaSnapshot(s.getValue(), s.getMaxValue(), s.isExhausted());
    }

    @Override
    public void registerHudHider(Runnable onRender, BooleanSupplier shouldCancel) {
        if (!PARCOOL_LOADED) return;
        ParCoolEvents.register(
                event -> {
                    if (event instanceof ParCoolHUDEvent.RenderEvent render) {
                        if (onRender != null) onRender.run();
                        if (shouldCancel != null && shouldCancel.getAsBoolean()) {
                            render.setCanceled(true);
                        }
                    }
                });
    }

    @Override
    public void forceFastRunAuto() {
        if (!PARCOOL_LOADED) return;
        try {
            if (!fastRunResolved) {
                fastRunResolved = true;
                fastRunControl =
                        ParCoolConfig.Client.class
                                .getField("FastRunControl")
                                .get(ParCoolConfig.Client.getInstance());
                fastRunGet = fastRunControl.getClass().getMethod("get");
                fastRunSet = fastRunControl.getClass().getMethod("set", Object.class);
            }
            if (fastRunControl != null
                    && fastRunGet.invoke(fastRunControl) != FastRun.ControlType.Auto) {
                fastRunSet.invoke(fastRunControl, FastRun.ControlType.Auto);
            }
        } catch (ReflectiveOperationException | LinkageError ignored) {
        }
    }

    @Override
    public int leanIntentMask() {
        if (!PARCOOL_LOADED) return 0;
        return (KeyBindings.isKeyForwardDown() ? ParCoolIntentC2SPacket.FORWARD : 0)
                | (KeyBindings.isKeyBackDown() ? ParCoolIntentC2SPacket.BACK : 0)
                | (KeyBindings.isKeyLeftDown() ? ParCoolIntentC2SPacket.LEFT : 0)
                | (KeyBindings.isKeyRightDown() ? ParCoolIntentC2SPacket.RIGHT : 0);
    }

    @Override
    public boolean dispatchActionStateBroadcast(byte[] bytes) {
        if (!PARCOOL_LOADED) return true;
        var buf = Unpooled.wrappedBuffer(bytes);
        ActionStateBroadcastPayload batch;
        try {
            batch = ActionStateBroadcastPayload.CODEC.decode(buf);
        } catch (RuntimeException bad) {
            return false;
        } finally {
            buf.release();
        }
        var level = Minecraft.getInstance().level;
        if (level == null) return true;
        for (var state : batch.payloads()) {
            var player = level.getPlayerByUUID(state.playerID());
            if (player == null || player.isLocalPlayer()) continue;
            state.processPlayer(player);
        }
        return true;
    }

    @Override
    public void installRemotePresentation(
            AbstractClientPlayer player,
            ObserverReducer.Result reduced,
            AnimationPolicy policy,
            float fractionA,
            float fractionR) {
        RemoteParCoolPresentation.install(
                player,
                new RemoteParCoolPresentation.Frame(
                        ParCoolFrame.of(reduced), policy, fractionA, fractionR));
    }

    @Override
    public boolean isRemoteDriven(AbstractClientPlayer player) {
        return RemoteParCoolPresentation.driven(player);
    }

    @Override
    public void clearRemotePresentation(AbstractClientPlayer player) {
        RemoteParCoolPresentation.clear(player);
    }

    @Override
    public void clearAllRemotePresentations() {
        RemoteParCoolPresentation.clearAll();
    }

    @Override
    public void runInRemotePresentationScope(AbstractClientPlayer target, Runnable action) {
        if (PARCOOL_LOADED && RemoteParCoolPresentation.driven(target)) {
            try (var ignored = RemoteParCoolPresentation.scope(target)) {
                action.run();
            }
            return;
        }
        action.run();
    }
}
