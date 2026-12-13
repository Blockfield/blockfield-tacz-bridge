package com.lunares.blockfield.taczbridge;

import cn.sh1rocu.tacz.api.LogicalSide;
import com.lunares.blockfield.client.animation.RemoteLrAssets;
import com.lunares.blockfield.client.animation.RemoteTaczAssets;
import com.lunares.blockfield.client.balance.GunBalanceClient;
import com.lunares.blockfield.client.combat.FirstPersonDrawReady;
import com.lunares.blockfield.client.combat.FirstShotDrawGuard;
import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.lunares.blockfield.client.sound.DistantShotPlayer;
import com.lunares.blockfield.client.tacz.AnimationControllerAccessor;
import com.lunares.blockfield.client.tacz.GunHudCache;
import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.lunares.blockfield.common.bridge.ClientTaczBridge;
import com.lunares.blockfield.common.combat.AnimationResources;
import com.lunares.blockfield.common.combat.LrAssets;
import com.lunares.blockfield.common.combat.TaczAssets;
import com.lunares.blockfield.network.packet.DistantShotS2CPacket;
import com.lunares.blockfield.network.packet.WeaponReadyS2CPacket;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.tacz.guns.api.DefaultAssets;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.client.animation.ObjectAnimation;
import com.tacz.guns.api.client.animation.ObjectAnimationRunner;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.entity.ShootResult;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.api.event.common.EntityKillByGunEvent;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import com.tacz.guns.api.item.gun.FireMode;
import com.tacz.guns.client.input.AimKey;
import com.tacz.guns.client.input.InteractKey;
import com.tacz.guns.client.input.ShootKey;
import com.tacz.guns.client.model.BedrockGunModel;
import com.tacz.guns.client.model.bedrock.BedrockPart;
import com.tacz.guns.client.renderer.crosshair.CrosshairType;
import com.tacz.guns.client.renderer.item.GunItemRendererWrapper;
import com.tacz.guns.client.resource.ClientAssetsManager;
import com.tacz.guns.client.resource.GunDisplayInstance;
import com.tacz.guns.client.resource.InternalAssetLoader;
import com.tacz.guns.client.resource.index.ClientGunIndex;
import com.tacz.guns.client.resource.pojo.display.gun.GunDisplay;
import com.tacz.guns.client.sound.GunSoundInstance;
import com.tacz.guns.config.client.RenderConfig;
import com.tacz.guns.init.ModSounds;
import com.tacz.guns.network.message.ClientMessagePlayerShoot;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.util.RenderDistance;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Environment(EnvType.CLIENT)
public final class ClientTaczBridgeImpl implements ClientTaczBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientTaczBridgeImpl.class);
    private static final int RELATIVE_SOUND_DISTANCE = 64;
    private static final boolean TACZ_LOADED = FabricLoader.getInstance().isModLoaded("tacz");

    private record NativeCapsule(StreamCodec<RegistryFriendlyByteBuf, ?> codec, Method body) {}

    private static Map<String, NativeCapsule> nativeCapsules;

    @Override
    public void initGunBalance() {
        GunBalanceClient.init();
    }

    @Override
    public void playDistantShot(DistantShotS2CPacket packet) {
        DistantShotPlayer.play(packet);
    }

    @Override
    public void onWeaponReady(LocalPlayer player, WeaponReadyS2CPacket packet, long nowNs) {
        TaczWeaponReady.onReady(player, packet, nowNs);
    }

    @Override
    public void resetWeaponReady() {
        TaczWeaponReady.reset();
    }

    @Override
    public void syncWeaponReadyLife(LocalPlayer player, boolean alive) {
        TaczWeaponReady.syncLife(player, alive);
    }

    @Override
    public void onGuardPlayerReset() {
        FirstShotDrawGuard.reset();
    }

    @Override
    public void onGuardScreenChanged() {
        FirstShotDrawGuard.dropQueuedTap();
        TaczWeaponReady.clearPendingReload();
    }

    @Override
    public void resetFirstShotDrawGuard() {
        FirstShotDrawGuard.reset();
    }

    @Override
    public void onClientTick(Minecraft mc, long nowNs) {
        TaczWeaponReady.observeHeldGun(mc.player, nowNs);
        FirstShotDrawGuard.samplePlayerTick();
        replayQueuedFireSelect(mc, nowNs);
        replayQueuedReload(mc, nowNs);
        replayQueuedTap(mc, nowNs);
    }

    private static void replayQueuedFireSelect(Minecraft mc, long nowNs) {
        if (mc.player == null) return;
        if (mc.screen != null || BlockfieldClientBridges.host().isTabletOpen()) {
            TaczWeaponReady.clearPendingFireSelect();
            return;
        }
        if (IGun.getIGunOrNull(mc.player.getMainHandItem()) == null) {
            TaczWeaponReady.clearPendingFireSelect();
            return;
        }
        boolean synMelee = IGunOperator.fromLivingEntity(mc.player).getSynMeleeCoolDown() > 0L;
        if (TaczWeaponReady.pollPendingFireSelect(nowNs, synMelee)) {
            IClientPlayerGunOperator.fromLocalPlayer(mc.player).fireSelect();
        }
    }

    private static void replayQueuedReload(Minecraft mc, long nowNs) {
        if (mc.player == null) return;
        if (mc.screen != null || BlockfieldClientBridges.host().isTabletOpen()) {
            TaczWeaponReady.clearPendingReload();
            return;
        }
        if (IGun.getIGunOrNull(mc.player.getMainHandItem()) == null) {
            TaczWeaponReady.clearPendingReload();
            return;
        }
        boolean deferReload =
                IGunOperator.fromLivingEntity(mc.player).getSynMeleeCoolDown() > 0L
                        || FirstPersonDrawReady.isAwaitingVisualDraw(mc.player);
        if (TaczWeaponReady.pollPendingReload(nowNs, deferReload)) {
            IClientPlayerGunOperator.fromLocalPlayer(mc.player).reload();
        }
    }

    private static void replayQueuedTap(Minecraft mc, long nowNs) {
        if (mc.screen != null || BlockfieldClientBridges.host().attacksBlocked(mc.player)) {
            FirstShotDrawGuard.noteAttacksBlocked();
            return;
        }
        if (IGun.getIGunOrNull(mc.player.getMainHandItem()) == null) {
            FirstShotDrawGuard.dropQueuedTap();
            return;
        }
        boolean triggerDown = ShootKey.SHOOT_KEY.isDown();
        boolean readyToReplay;
        if (TaczWeaponReady.serverSupportsReady()) {
            readyToReplay =
                    FirstShotDrawGuard.pollPendingShotReady(
                            TaczWeaponReady.isDrawing(nowNs), triggerDown);
        } else {
            long synDrawCoolDown = IGunOperator.fromLivingEntity(mc.player).getSynDrawCoolDown();
            readyToReplay = FirstShotDrawGuard.pollPendingShot(nowNs, synDrawCoolDown, triggerDown);
        }
        if (!readyToReplay) return;
        var operator = IClientPlayerGunOperator.fromLocalPlayer(mc.player);
        boolean charged = operator.chargeShoot(true);
        ShootResult res = charged ? operator.shoot() : ShootResult.IS_DRAWING;
        if (!charged
                || res == ShootResult.IS_DRAWING
                || res == ShootResult.COOL_DOWN
                || res == ShootResult.IS_BOLTING
                || res == ShootResult.IS_MELEE) {
            FirstShotDrawGuard.noteReplayMissed();
        }
    }

    @Override
    public void reapplyPredictedFireMode(LocalPlayer player, long nowNs) {
        TaczWeaponReady.reapplyPredictedFireMode(player, nowNs);
    }

    @Override
    public boolean isGun(ItemStack stack) {
        return TACZ_LOADED && IGun.getIGunOrNull(stack) != null;
    }

    @Override
    public boolean isMainHandGun(LocalPlayer player) {
        return TACZ_LOADED && player != null && IGun.mainHandHoldGun(player);
    }

    @Override
    public ResourceLocation gunId(ItemStack stack) {
        if (!TACZ_LOADED) return null;
        IGun gun = IGun.getIGunOrNull(stack);
        return gun == null ? null : gun.getGunId(stack);
    }

    @Override
    public ResourceLocation killfeedGunId(ItemStack stack) {
        if (!TACZ_LOADED || stack == null || stack.isEmpty()) return null;
        IGun gun = IGun.getIGunOrNull(stack);
        if (gun == null) return null;
        ResourceLocation id = gun.getGunId(stack);
        return id == null || id.equals(DefaultAssets.EMPTY_GUN_ID) ? null : id;
    }

    @Override
    public ItemStack matchHandGunForKillfeed(
            ItemStack hand, ResourceLocation weapon, ResourceLocation modernKineticGun) {
        if (!TACZ_LOADED || hand == null || hand.isEmpty()) return null;
        IGun handGun = IGun.getIGunOrNull(hand);
        if (handGun == null) return null;
        ResourceLocation handId = handGun.getGunId(hand);
        if (weapon.equals(handId)
                || (modernKineticGun.equals(weapon)
                        && !DefaultAssets.EMPTY_GUN_ID.equals(handId))) {
            return hand.copy();
        }
        return null;
    }

    @Override
    public ItemStack syntheticGunStackForKillfeed(
            ResourceLocation weapon, ResourceLocation modernKineticGun) {
        if (!TACZ_LOADED || weapon == null || DefaultAssets.EMPTY_GUN_ID.equals(weapon))
            return null;
        if (BuiltInRegistries.ITEM.get(modernKineticGun) instanceof IGun gun) {
            ItemStack stack = new ItemStack((net.minecraft.world.item.Item) gun);
            gun.setGunId(stack, weapon);
            return stack;
        }
        return null;
    }

    @Override
    public boolean isAiming(LocalPlayer player) {
        if (!TACZ_LOADED || player == null) return false;
        try {
            return IClientPlayerGunOperator.fromLocalPlayer(player).isAim();
        } catch (LinkageError e) {
            return false;
        }
    }

    @Override
    public ShotDebugState shotDebugState(LocalPlayer player) {
        if (!TACZ_LOADED || player == null) return new ShotDebugState(false, 0f, 0f);
        var op = IClientPlayerGunOperator.fromLocalPlayer(player);
        return new ShotDebugState(
                AimKey.AIM_KEY.isDown(),
                op.getClientAimingProgress(1),
                IGunOperator.fromLivingEntity(player).getSynAimingProgress());
    }

    @Override
    public long extractShootTimestamp(Object payload) {
        if (TACZ_LOADED && payload instanceof ClientMessagePlayerShoot shot) {
            return shot.timestamp();
        }
        return -1L;
    }

    @Override
    public KeyMapping shootKey() {
        return TACZ_LOADED ? ShootKey.SHOOT_KEY : null;
    }

    @Override
    public KeyMapping interactKey() {
        return TACZ_LOADED ? InteractKey.INTERACT_KEY : null;
    }

    @Override
    public void registerGunHitCallbacks(GunHitCallback onHurt, GunKillCallback onKill) {
        if (!TACZ_LOADED) return;
        try {
            EntityHurtByGunEvent.POST.register(
                    event -> {
                        if (event.getLogicalSide() != LogicalSide.CLIENT) return;
                        onHurt.onHit(
                                event.getHurtEntity(),
                                event.getAttacker(),
                                event.isHeadShot(),
                                event.getBaseAmount());
                    });
            EntityKillByGunEvent.CALLBACK.register(
                    event -> {
                        if (event.getLogicalSide() != LogicalSide.CLIENT) return;
                        onKill.onKill(
                                event.getKilledEntity(), event.getAttacker(), event.isHeadShot());
                    });
        } catch (LinkageError e) {
            LOGGER.debug("[HitFeedback] TaCZ API unavailable, prediction disabled", e);
        }
    }

    @Override
    public void playRelativeGunSound(ResourceLocation id, float volume, float pitch) {
        if (!TACZ_LOADED) return;
        try {
            var mc = Minecraft.getInstance();
            if (mc == null || mc.player == null) return;
            var sounds = mc.getSoundManager();
            var resources = mc.getResourceManager();
            if (sounds == null || resources == null) return;
            ResourceLocation file =
                    ResourceLocation.fromNamespaceAndPath(
                            id.getNamespace(), "tacz_sounds/" + id.getPath() + ".ogg");
            if (resources.getResource(file).isEmpty()) return;
            sounds.play(
                    new GunSoundInstance(
                            ModSounds.GUN,
                            SoundSource.PLAYERS,
                            volume,
                            pitch,
                            mc.player,
                            RELATIVE_SOUND_DISTANCE,
                            id,
                            false,
                            true));
        } catch (LinkageError ignored) {
        }
    }

    @Override
    public Vec3 muzzleRenderOffset() {
        if (!TACZ_LOADED) return null;
        var off = GunItemRendererWrapper.muzzleRenderOffset;
        return new Vec3(off.x(), off.y(), off.z());
    }

    @Override
    public float[] tracerColor(
            ResourceLocation displayId, ResourceLocation gunId, ResourceLocation ammoId) {
        if (!TACZ_LOADED) return null;
        try {
            if (displayId != null && gunId != null) {
                var display = TimelessAPI.getGunDisplay(displayId, gunId);
                if (display.isPresent() && display.get().getTracerColor() != null) {
                    return display.get().getTracerColor();
                }
            }
            if (ammoId != null) {
                var ammo = TimelessAPI.getClientAmmoIndex(ammoId);
                if (ammo.isPresent() && ammo.get().getTracerColor() != null) {
                    return ammo.get().getTracerColor();
                }
            }
        } catch (LinkageError ignored) {
        }
        return null;
    }

    @Override
    public boolean isFirstPersonTracerEnabled() {
        return !TACZ_LOADED || RenderConfig.FIRST_PERSON_BULLET_TRACER_ENABLE.get();
    }

    @Override
    public ResourceLocation defaultBulletTexture() {
        return TACZ_LOADED
                ? InternalAssetLoader.DEFAULT_BULLET_TEXTURE
                : ClientTaczBridge.super.defaultBulletTexture();
    }

    @Override
    public String gunSilhouetteKey(ItemStack stack) {
        if (!TACZ_LOADED) return null;
        IGun gun = IGun.getIGunOrNull(stack);
        if (gun == null) return null;
        var key = new StringBuilder(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
        key.append(':').append(gun.getGunId(stack)).append(':').append(gun.getGunDisplayId(stack));
        for (AttachmentType type : AttachmentType.values()) {
            if (type != AttachmentType.NONE) {
                key.append(':').append(gun.getAttachmentId(stack, type));
            }
        }
        return key.toString();
    }

    @Override
    public GunSilhouetteResult gunSilhouetteDrawer(ItemStack stack) {
        if (!TACZ_LOADED) return GunSilhouetteResult.NOT_GUN;
        IGun gun = IGun.getIGunOrNull(stack);
        if (gun == null) return GunSilhouetteResult.NOT_GUN;
        GunDisplayInstance display = TimelessAPI.getGunDisplay(stack).orElse(null);
        BedrockGunModel model = display == null ? null : display.getGunModel();
        if (model == null) return GunSilhouetteResult.MODEL_UNAVAILABLE;
        Consumer<PoseStack> draw =
                pose -> {
                    pose.mulPose(Axis.YP.rotationDegrees(90));
                    pose.mulPose(Axis.ZP.rotationDegrees(180));
                    restPose(
                            model.getShouldRender(),
                            () ->
                                    model.render(
                                            pose,
                                            stack,
                                            ItemDisplayContext.FIXED,
                                            RenderType.entityCutout(display.getModelTexture()),
                                            LightTexture.FULL_BRIGHT,
                                            OverlayTexture.NO_OVERLAY));
                };
        return GunSilhouetteResult.ready(draw);
    }

    @Override
    public void markGuiRenderTimestamp() {
        if (TACZ_LOADED) RenderDistance.markGuiRenderTimestamp();
    }

    @Override
    public GunHudSnapshot gunHudSnapshot(ItemStack held, Player player) {
        if (!TACZ_LOADED || !RenderConfig.GUN_HUD_ENABLE.get()) return null;
        IGun gun = IGun.getIGunOrNull(held);
        if (gun == null) return null;
        var data =
                TimelessAPI.getClientGunIndex(gun.getGunId(held))
                        .map(ClientGunIndex::getGunData)
                        .orElse(null);
        if (data == null) return null;
        boolean inventory = gun.useInventoryAmmo(held);
        int reserve = GunHudCache.reserve();
        int chamber = data.getBolt() == Bolt.OPEN_BOLT ? -1 : gun.hasBulletInBarrel(held) ? 1 : 0;
        int loaded = (inventory ? reserve : gun.getCurrentAmmoCount(held)) + Math.max(0, chamber);
        int magazine = GunHudCache.magazine();
        var reload = reloadRunner(held);
        float progress = reloadProgress(reload);
        boolean reloading =
                reload != null
                        || IGunOperator.fromLivingEntity(player)
                                .getSynReloadState()
                                .getStateType()
                                .isReloading();
        boolean infinite = !gun.useDummyAmmo(held) && data.getReloadData().isInfinite();
        boolean overheatLocked = data.hasHeatData() && gun.isOverheatLocked(held);
        FireMode mode = gun.getFireMode(held);
        String fireModeKey =
                mode == FireMode.UNKNOWN
                        ? null
                        : "hud.blockfield.fire_mode." + mode.name().toLowerCase(Locale.ROOT);
        String ammoId = data.getAmmoId() == null ? null : data.getAmmoId().toString();
        return new GunHudSnapshot(
                inventory,
                reserve,
                chamber,
                loaded,
                magazine,
                progress,
                reloading,
                infinite,
                overheatLocked,
                fireModeKey,
                ammoId);
    }

    @Override
    public Map<ResourceLocation, Object> taczGunDisplays() {
        if (!TACZ_LOADED) return Map.of();
        var raw = ClientAssetsManager.INSTANCE.getGunDisplays();
        if (raw == null || raw.isEmpty()) return Map.of();
        var out = new LinkedHashMap<ResourceLocation, Object>(raw.size());
        for (var entry : raw) {
            out.put(entry.getKey(), entry.getValue());
        }
        return out;
    }

    @Override
    public AnimationResources.Digest retainTaczDisplay(TaczAssets assets, String id, Object pojo) {
        return RemoteTaczAssets.retain(assets, id, (GunDisplay) pojo).ref().dependencyDigest();
    }

    @Override
    public AnimationResources.Digest retainLrDisplay(LrAssets assets, String id, Object display) {
        return RemoteLrAssets.retain(assets, id, display).ref().dependencyDigest();
    }

    @Override
    public boolean isKnownNativeCapsule(String id) {
        return nativeCapsuleRegistry().containsKey(id);
    }

    @Override
    public boolean dispatchNativeCapsule(String id, RegistryFriendlyByteBuf buf) {
        var target = nativeCapsuleRegistry().get(id);
        if (target == null) return false;
        try {
            Object payload = target.codec().decode(buf);
            target.body().invoke(null, payload);
            return true;
        } catch (ReflectiveOperationException | RuntimeException failed) {
            LOGGER.warn("Native {} payload of a capsule failed: {}", id, failed.toString());
            return false;
        }
    }

    @Override
    public List<ForgeSettingSpec> taczForgeSettings() {
        String t = "com.tacz.guns.config.client.";
        String r = t + "RenderConfig";
        return List.of(
                new ForgeSettingSpec(
                        "tacz",
                        t + "ZoomConfig",
                        "ZOOM_SENSITIVITY_BASE_MULTIPLIER",
                        "tacz_ads",
                        0,
                        2,
                        0.01,
                        false),
                new ForgeSettingSpec(
                        "tacz",
                        t + "ZoomConfig",
                        "SCREEN_DISTANCE_COEFFICIENT",
                        "tacz_distance",
                        0,
                        3,
                        0.01,
                        false),
                new ForgeSettingSpec(
                        "tacz", t + "KeyConfig", "HOLD_TO_AIM", "tacz_hold_aim", 0, 0, 0, false),
                new ForgeSettingSpec(
                        "tacz", t + "KeyConfig", "AUTO_RELOAD", "tacz_auto_reload", 0, 0, 0, false),
                new ForgeSettingSpec("tacz", r, "CROSSHAIR_TYPE", "tacz_crosshair", 0, 0, 0, true),
                new ForgeSettingSpec("tacz", r, "GUN_HUD_ENABLE", "tacz_gun_hud", 0, 0, 0, false),
                new ForgeSettingSpec(
                        "tacz", r, "KILL_AMOUNT_ENABLE", "tacz_kill_amount", 0, 0, 0, false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "FIRST_PERSON_BULLET_TRACER_ENABLE",
                        "tacz_tracer",
                        0,
                        0,
                        0,
                        false),
                new ForgeSettingSpec(
                        "tacz", r, "DISABLE_INTERACT_HUD_TEXT", "tacz_hide_hint", 0, 0, 0, false),
                new ForgeSettingSpec(
                        "tacz", r, "ENABLE_LASER_FADE_OUT", "tacz_laser_fade", 0, 0, 0, false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "GUN_LOD_RENDER_DISTANCE",
                        "tacz_lod",
                        0,
                        Integer.MAX_VALUE,
                        0,
                        false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "BULLET_HOLE_PARTICLE_LIFE",
                        "tacz_hole_life",
                        0,
                        Integer.MAX_VALUE,
                        0,
                        false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "BULLET_HOLE_PARTICLE_FADE_THRESHOLD",
                        "tacz_hole_fade",
                        0,
                        1,
                        0.01,
                        false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "HIT_MARKET_START_POSITION",
                        "tacz_hit_position",
                        -1024,
                        1024,
                        1,
                        false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "KILL_AMOUNT_DURATION_SECOND",
                        "tacz_kill_duration",
                        0,
                        Double.MAX_VALUE,
                        0,
                        false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "TARGET_RENDER_DISTANCE",
                        "tacz_target_distance",
                        0,
                        Integer.MAX_VALUE,
                        0,
                        false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "DAMAGE_COUNTER_RESET_TIME",
                        "tacz_damage_reset",
                        10,
                        Integer.MAX_VALUE,
                        0,
                        false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "AUTO_SELECT_GUN_SMITH_TABLE_FILTER",
                        "tacz_smith_filter",
                        0,
                        0,
                        0,
                        false),
                new ForgeSettingSpec(
                        "tacz",
                        r,
                        "DISABLE_MOVEMENT_ATTRIBUTE_FOV",
                        "tacz_movement_fov",
                        0,
                        0,
                        0,
                        false),
                new ForgeSettingSpec(
                        "tacz", r, "BLOCK_ENTITY_TRANSLUCENT", "tacz_translucent", 0, 0, 0, false),
                new ForgeSettingSpec(
                        "tacz",
                        t + "SoundConfig",
                        "FIRST_PERSON_ANIMATION_SOUND_TRACKING",
                        "tacz_sound_tracking",
                        0,
                        0,
                        0,
                        false));
    }

    @Override
    public Object taczEmptyCrosshairValue() {
        return TACZ_LOADED ? CrosshairType.EMPTY : null;
    }

    @Override
    public String cameraOverhaulConfigClassName() {
        return "mirsario.cameraoverhaul.configuration.Configuration";
    }

    private static synchronized Map<String, NativeCapsule> nativeCapsuleRegistry() {
        if (nativeCapsules != null) return nativeCapsules;
        var result = new LinkedHashMap<String, NativeCapsule>();
        for (String[] entry :
                new String[][] {
                    {"com.tacz.guns.network.message.event.ServerMessageGunShoot", "doClientEvent"},
                    {"com.tacz.guns.network.message.event.ServerMessageGunReload", "doClientEvent"},
                    {"com.tacz.guns.network.message.event.ServerMessageGunMelee", "doClientEvent"},
                    {"com.tacz.guns.network.message.event.ServerMessageGunDraw", "doClientEvent"},
                }) {
            try {
                Class<?> type = Class.forName(entry[0]);
                var id = ((CustomPacketPayload.Type<?>) type.getField("TYPE").get(null)).id();
                @SuppressWarnings("unchecked")
                var codec =
                        (StreamCodec<RegistryFriendlyByteBuf, ?>)
                                type.getField("STREAM_CODEC").get(null);
                Method body = type.getDeclaredMethod(entry[1], type);
                body.setAccessible(true);
                result.put(id.toString(), new NativeCapsule(codec, body));
            } catch (ReflectiveOperationException | LinkageError absent) {
                LOGGER.warn(
                        "Native capsule payload {} unavailable: {}", entry[0], absent.toString());
            }
        }
        return nativeCapsules = Map.copyOf(result);
    }

    private static ObjectAnimationRunner reloadRunner(ItemStack held) {
        var machine =
                TimelessAPI.getGunDisplay(held)
                        .map(GunDisplayInstance::getAnimationStateMachine)
                        .orElse(null);
        if (machine == null || !machine.isInitialized()) return null;
        var controller = machine.getAnimationController();
        if (controller == null) return null;
        Iterable<Integer> tracks = controller.getUpdatingTrackArray();
        if (tracks == null) {
            int count =
                    ((AnimationControllerAccessor) controller)
                            .blockfield$getCurrentRunners()
                            .size();
            tracks = () -> java.util.stream.IntStream.range(0, count).iterator();
        }
        for (int track : tracks) {
            ObjectAnimationRunner found = reloadRunner(controller.getAnimation(track));
            if (found != null) return found;
        }
        return null;
    }

    static boolean activeReloadClip(ObjectAnimationRunner runner) {
        return reloadRunner(runner) != null;
    }

    static ObjectAnimationRunner reloadRunner(ObjectAnimationRunner runner) {
        if (runner == null) return null;
        if (runner.isTransitioning()) {
            ObjectAnimationRunner target = reloadRunner(runner.getTransitionTo());
            if (target != null) return target;
        }
        boolean active =
                runner.getAnimation() != null
                        && runner.getAnimation().name.contains("reload")
                        && !runner.isHolding()
                        && !runner.isStopped()
                        && (runner.isRunning() || runner.isPausing() || runner.isTransitioning());
        return active ? runner : null;
    }

    static float reloadProgress(ObjectAnimationRunner runner) {
        runner = reloadRunner(runner);
        if (runner == null || runner.getAnimation() == null) return -1;
        String name = runner.getAnimation().name;
        if (runner.getAnimation().playType == ObjectAnimation.PlayType.LOOP
                || name.contains("_intro")
                || name.contains("_start")
                || name.contains("_loop")
                || name.contains("_end")
                || name.contains("_finish")) return -1;
        float duration = runner.getAnimation().getMaxEndTimeS();
        return duration > 0
                ? Math.max(0f, Math.min(1f, runner.getProgressNs() / (duration * 1e9f)))
                : 0f;
    }

    static void restPose(List<BedrockPart> roots, Runnable render) {
        var saved = new ArrayList<PartPose>();
        for (BedrockPart root : roots) savePose(root, saved);
        try {
            for (PartPose pose : saved) {
                BedrockPart part = pose.part();
                part.offsetX = part.offsetY = part.offsetZ = 0;
                part.additionalQuaternion.identity();
                part.xScale = part.yScale = part.zScale = 1;
                if ("additional_magazine".equals(part.name)) part.visible = false;
            }
            render.run();
        } finally {
            for (PartPose pose : saved) pose.restore();
        }
    }

    @Override
    public void registerSpectatorHooks() {
        if (!TACZ_LOADED) return;
        SpectatorTaczBridge.register();
    }

    @Override
    public void tickSpectator(Minecraft mc) {
        if (!TACZ_LOADED) return;
        SpectatorTaczBridge.onClientTick(mc);
    }

    @Override
    public int spectatorGunKey(ItemStack stack) {
        return TACZ_LOADED ? SpectatorTaczBridge.gunKey(stack) : 0;
    }

    @Override
    public boolean isSpectatorTargetAiming(
            net.minecraft.client.player.AbstractClientPlayer target) {
        return TACZ_LOADED && SpectatorTaczBridge.isTargetAiming(target);
    }

    @Override
    public float spectatorTargetAimProgress(
            net.minecraft.client.player.AbstractClientPlayer target) {
        return TACZ_LOADED ? SpectatorTaczBridge.targetAimProgress(target) : 0f;
    }

    @Override
    public SpectatorGunAmmo readSpectatorGunAmmo(
            net.minecraft.client.player.AbstractClientPlayer target, int reserveFromServer) {
        return TACZ_LOADED ? SpectatorTaczBridge.readGunAmmo(target, reserveFromServer) : null;
    }

    private static void savePose(BedrockPart part, List<PartPose> saved) {
        saved.add(
                new PartPose(
                        part,
                        part.offsetX,
                        part.offsetY,
                        part.offsetZ,
                        new Quaternionf(part.additionalQuaternion),
                        part.xScale,
                        part.yScale,
                        part.zScale,
                        part.visible));
        for (BedrockPart child : part.children) savePose(child, saved);
    }

    private record PartPose(
            BedrockPart part,
            float x,
            float y,
            float z,
            Quaternionf rotation,
            float scaleX,
            float scaleY,
            float scaleZ,
            boolean visible) {
        void restore() {
            part.offsetX = x;
            part.offsetY = y;
            part.offsetZ = z;
            part.additionalQuaternion.set(rotation);
            part.xScale = scaleX;
            part.yScale = scaleY;
            part.zScale = scaleZ;
            part.visible = visible;
        }
    }
}
