package com.lunares.blockfield.client.combat;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.lunares.blockfield.common.bridge.ClientBridgeHost;
import com.lunares.blockfield.common.combat.TaczWeaponReadyGate;
import com.lunares.blockfield.network.packet.WeaponReadyRequestC2SPacket;
import com.lunares.blockfield.network.packet.WeaponReadyS2CPacket;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.entity.ReloadState;
import com.tacz.guns.api.entity.ShootResult;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.gun.FireMode;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import com.tacz.guns.client.resource.index.ClientGunIndex;
import com.tacz.guns.resource.modifier.AttachmentPropertyManager;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import java.util.ArrayDeque;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * Client half of server-authoritative TaCZ fire readiness (protocol 16+):
 *
 * <ul>
 *   <li>Optimistic client prediction: draw/switch, firing, and manual-bolt cycling never wait for a
 *       server ack and never freeze during a 1–3 s network stall.
 *   <li>Cadence runs on a monotonic {@code System.nanoTime()} schedule at the weapon's exact
 *       interval. The server checks it on the shot stamps (T-537), so accepted acks never move it;
 *       rejections, draw, reload, bolt and state syncs still reconcile (anchored to {@code recvNs},
 *       never stale send timestamps and never stretched by unsolicited tick pushes).
 *   <li>In-flight shots track predicted ammo/bolt state without blocking fire on a cap, and
 *       reconcile cleanly when acks resume.
 *   <li>Wire timestamps use a monotonic offset anchored on {@code ServerMessageSyncBaseTimestamp},
 *       resetting on every resync and connection {@code JOIN}.
 * </ul>
 */
public final class TaczWeaponReady {
    /** Past local draw end before re-requesting a missing initial ready (1 s). */
    public static final long RESEND_AFTER_NS = 1_000_000_000L;

    /** At most one resend request per second. */
    public static final long RESEND_EVERY_NS = 1_000_000_000L;

    /** Memory bound for tracked in-flight shots; evicts oldest, never blocks firing. */
    public static final int MAX_IN_FLIGHT_TRACKED = 64;

    /** Expire unacked in-flight records past 5 s so a dropped ack can never pin ammo/bolt state. */
    public static final long STALE_IN_FLIGHT_NS = 5_000_000_000L;

    /**
     * Small wakeup jitter tolerance so ScheduledExecutorService waking 1–3 ms early never drops.
     */
    public static final long EARLY_WAKEUP_TOLERANCE_NS = 3_000_000L;

    /**
     * Max sub-tick park wait on executor thread before committing a slightly-early scheduled shot.
     */
    public static final long MAX_EARLY_PARK_NS = 15_000_000L;

    /** Minimum elapsed time before clearing a server-dropped local bolt flag. */
    public static final long BOLT_DROP_RECOVER_MIN_NS = 350_000_000L;

    /** Maximum time a reload queued during draw/bolt stays pending before expiring. */
    public static final long PENDING_RELOAD_TTL_NS = 5_000_000_000L;

    /** Maximum time a fire-mode switch queued during draw/reload/bolt stays pending. */
    public static final long PENDING_FIRE_SELECT_TTL_NS = 5_000_000_000L;

    /** Grace window protecting a locally predicted FireMode against delayed SetSlotPackets. */
    public static final long PREDICTED_FIRE_MODE_TTL_NS = 5_000_000_000L;

    /** Safety bound on pending scheduled-shot transmission tracking before releasing fireSelect. */
    public static final long SCHEDULED_SHOT_PENDING_TTL_NS = 500_000_000L;

    /** Per-tick reload slowdown when ParCool stamina is exhausted (matches server 50/3 ms). */
    public static final long EXHAUSTED_RELOAD_TICK_NS = 16_666_667L;

    /**
     * Guard window after a multi-round burst commit so trailing slot syncs never look like swaps.
     */
    public static final long BURST_SWAP_GUARD_NS = 600_000_000L;

    /** Non-reloading sentinel returned to TaCZ checks once local reload finishes across a stall. */
    public static final ReloadState NOT_RELOADING_STATE = new ReloadState();

    /** Synthetic reloading state returned while a local reload runs before server sync arrives. */
    public static final ReloadState LOCAL_RELOADING_STATE = createLocalReloadingState();

    private static final int RTT_WINDOW = 8;
    private static final long MAX_RTT_SAMPLE_NS = 2_000_000_000L;
    private static final long MAX_RTT_COMP_NS = 500_000_000L;
    // Covers one TPS-12 server tick (83.3 ms) so cold-start RTT samples never fire early.
    private static final long DRAW_ACK_TICK_MARGIN_NS = 90_000_000L;
    private static final boolean PARCOOL_LOADED = detectMod("parcool");

    private static ReloadState createLocalReloadingState() {
        ReloadState state = new ReloadState();
        state.setStateType(ReloadState.StateType.TACTICAL_RELOAD_FEEDING);
        state.setCountDown(500L);
        return state;
    }

    private static boolean detectMod(String id) {
        try {
            return FabricLoader.getInstance().isModLoaded(id);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final class ParCoolBridge {
        static boolean isExhausted(LocalPlayer player) {
            var stamina = com.alrex.parcool.api.Stamina.get(player);
            return stamina != null && stamina.isExhausted();
        }
    }

    private record InFlightShot(int seq, long sentNs, int ammoCost, boolean manualBolt) {}

    /**
     * Per-scheduled-task shot parameters kept outside the mixin package so overlapping burst/draw
     * tasks never clobber shared mixin fields.
     */
    public record ScheduledShotPlan(
            int gunSeq,
            long intervalMs,
            int rounds,
            int ammoCost,
            boolean manualBolt,
            FireMode fireMode,
            AtomicBoolean aborted,
            AtomicBoolean shotReleased,
            ClientBridgeHost.ShotFrame fireFrame) {
        public ScheduledShotPlan(
                int gunSeq,
                long intervalMs,
                int rounds,
                int ammoCost,
                boolean manualBolt,
                AtomicBoolean aborted) {
            this(
                    gunSeq,
                    intervalMs,
                    rounds,
                    ammoCost,
                    manualBolt,
                    FireMode.UNKNOWN,
                    aborted,
                    new AtomicBoolean(false),
                    null);
        }
    }

    private static Object lifeOwner;
    private static int nextSeq;
    private static int activeGunSeq;
    private static String activeWeaponKey;
    private static boolean hasAcked;
    private static int lastAckedSeq;
    private static long activeGunSentNs;
    private static boolean drawResent;
    private static long resendAfterNs;
    private static long lastResendNs;

    private static boolean hasDrawSchedule;
    private static long drawReadyAtNs;

    private static boolean hasSchedule;
    private static long nextReadyAtNs;
    // Scheduled time of the last committed shot: a wakeup up to 3 ms early still stamps the slot.
    private static boolean hasCommitStamp;
    private static long commitStampNs;

    private static boolean hasServerState;
    private static int serverAmmo = -1;
    private static boolean serverBulletInBarrel;
    private static boolean serverBolting;
    private static boolean serverNeedsBolt;
    private static boolean serverHasAmmo;
    private static boolean serverManualBolt;
    private static boolean serverReloading;

    private static boolean localPredictedNeedsBolt;
    private static boolean localBolting;
    private static long localBoltStartedNs;

    private static boolean localReloadActive;
    private static long localReloadStartedNs;
    private static long localReloadEndAtNs;
    private static boolean localReloadInterruptible;
    private static long localReloadEndingMs;
    private static boolean reloadWaitingForPriorEnd;
    private static boolean reloadServerSeen;
    private static long lastExhaustedReloadTick = Long.MIN_VALUE;

    private static boolean pendingReload;
    private static int pendingReloadGunSeq;
    private static long pendingReloadQueuedNs;

    // Monotonic local ADS tracker (immune to wall-clock steps and idle tick-1 delta jumps).
    private static boolean hasLocalAim;
    private static boolean localAiming;
    private static float localAimProgress;
    private static long localAimUpdatedNs;
    private static boolean hasLocalAimTime;
    private static float lastLocalAimTimeSec;

    // Scheduled-shot transmission guard: defers fireSelect until ClientMessagePlayerShoot is sent.
    private static int pendingScheduledShots;
    private static long pendingScheduledShotAtNs;

    // Queued fire-mode switch during draw/reload/bolt/pending-scheduled-shot.
    private static int pendingFireSelectCount;
    private static int pendingFireSelectGunSeq;
    private static long pendingFireSelectQueuedNs;

    // Predicted FireMode protection against delayed vanilla SetSlotPackets and pre-switch acks.
    private static int serverFireModeCode;
    private static boolean hasPredictedFireMode;
    private static FireMode predictedFireMode;
    private static ItemStack predictedFireModeStack;
    private static boolean fireModePendingConfirm;
    private static int fireModeBaseSeq;
    private static long predictedFireModeAtNs;

    private static long lastBurstCommitNs;
    private static ItemStack lastObservedStack;

    private static final ArrayDeque<InFlightShot> IN_FLIGHT = new ArrayDeque<>();
    private static final ArrayDeque<ScheduledShotPlan> PENDING_SHOT_PLANS = new ArrayDeque<>();
    private static final WeakHashMap<AtomicInteger, ScheduledShotPlan> ACTIVE_SHOT_PLANS =
            new WeakHashMap<>();

    // Sliding window of steady-state RTT samples (kept across switches, cleared on JOIN/reset).
    private static final long[] RTT_SAMPLES = new long[RTT_WINDOW];
    private static int rttCount;
    private static int rttIdx;

    // Monotonic wire timestamp anchor (immune to OS wall-clock steps).
    private static boolean hasBaseSync;
    private static long baseSyncNs;
    private static long lastWireTimestampMs = Long.MIN_VALUE;

    private TaczWeaponReady() {}

    /**
     * True when the connected server accepts {@link WeaponReadyRequestC2SPacket} (protocol 16+).
     */
    public static boolean serverSupportsReady() {
        return ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE);
    }

    /** Sends one ready request / shot tag. Own seam for unit tests. */
    static void sendRequest(int seq, boolean forShot) {
        ClientPlayNetworking.send(new WeaponReadyRequestC2SPacket(seq, forShot));
    }

    private static int mintSeq() {
        nextSeq = TaczWeaponReadyGate.nextSeq(nextSeq);
        return nextSeq;
    }

    /** Binds readiness state to the current living {@code LocalPlayer} (same as KnifeDrawReady). */
    public static synchronized void syncLife(Object owner, boolean alive) {
        if (owner == null || !alive) {
            clearLife();
            return;
        }
        if (owner != lifeOwner) {
            clearLife();
            lifeOwner = owner;
        }
    }

    /** Clears active weapon state across death/respawn while keeping {@code nextSeq} monotonic. */
    public static synchronized void clearLife() {
        lifeOwner = null;
        clearWeaponState();
    }

    /** Disconnect / JOIN: start fresh for the next server session. */
    public static synchronized void reset() {
        nextSeq = 0;
        hasBaseSync = false;
        baseSyncNs = 0L;
        lastWireTimestampMs = Long.MIN_VALUE;
        rttCount = 0;
        rttIdx = 0;
        PENDING_SHOT_PLANS.clear();
        ACTIVE_SHOT_PLANS.clear();
        clearLife();
    }

    /** Queues one scheduled shot plan produced by {@code LocalPlayerShoot.doShoot}. */
    public static synchronized void enqueueScheduledShotPlan(ScheduledShotPlan plan) {
        if (plan == null) return;
        while (PENDING_SHOT_PLANS.size() >= 16) {
            PENDING_SHOT_PLANS.removeFirst();
        }
        PENDING_SHOT_PLANS.addLast(plan);
    }

    /** Binds or fetches the plan associated with a TaCZ scheduled task's {@code count} token. */
    public static synchronized ScheduledShotPlan bindScheduledShotPlan(AtomicInteger count) {
        if (count == null) return null;
        ScheduledShotPlan plan = ACTIVE_SHOT_PLANS.get(count);
        if (plan != null) return plan;
        plan = PENDING_SHOT_PLANS.pollFirst();
        if (plan != null) {
            ACTIVE_SHOT_PLANS.put(count, plan);
        }
        return plan;
    }

    /** Returns the already-bound plan for {@code count}, or {@code null} if none. */
    public static synchronized ScheduledShotPlan activeScheduledShotPlan(AtomicInteger count) {
        return count == null ? null : ACTIVE_SHOT_PLANS.get(count);
    }

    /** Releases the active plan binding for {@code count}. */
    public static synchronized void clearScheduledShotPlan(AtomicInteger count) {
        if (count != null) {
            ACTIVE_SHOT_PLANS.remove(count);
        }
    }

    /** Player no longer holds a TaCZ gun: drop active gun epoch so stale acks cannot land. */
    public static synchronized void onNotHoldingGun() {
        clearWeaponState();
    }

    private static void clearWeaponState() {
        activeGunSeq = 0;
        activeWeaponKey = null;
        hasAcked = false;
        lastAckedSeq = 0;
        activeGunSentNs = 0L;
        drawResent = false;
        resendAfterNs = 0L;
        lastResendNs = 0L;
        hasDrawSchedule = false;
        drawReadyAtNs = 0L;
        hasSchedule = false;
        nextReadyAtNs = 0L;
        hasCommitStamp = false;
        hasServerState = false;
        serverAmmo = -1;
        serverBulletInBarrel = false;
        serverBolting = false;
        serverNeedsBolt = false;
        serverHasAmmo = false;
        serverManualBolt = false;
        serverReloading = false;
        localPredictedNeedsBolt = false;
        localBolting = false;
        localBoltStartedNs = 0L;
        localReloadActive = false;
        localReloadStartedNs = 0L;
        localReloadEndAtNs = 0L;
        localReloadInterruptible = false;
        localReloadEndingMs = 0L;
        reloadWaitingForPriorEnd = false;
        reloadServerSeen = false;
        lastExhaustedReloadTick = Long.MIN_VALUE;
        pendingReload = false;
        pendingReloadGunSeq = 0;
        pendingReloadQueuedNs = 0L;
        hasLocalAim = false;
        localAiming = false;
        localAimProgress = 0f;
        localAimUpdatedNs = 0L;
        hasLocalAimTime = false;
        lastLocalAimTimeSec = 0f;
        pendingScheduledShots = 0;
        pendingScheduledShotAtNs = 0L;
        pendingFireSelectCount = 0;
        pendingFireSelectGunSeq = 0;
        pendingFireSelectQueuedNs = 0L;
        serverFireModeCode = TaczWeaponReadyGate.FIRE_MODE_NONE;
        hasPredictedFireMode = false;
        predictedFireMode = null;
        predictedFireModeStack = null;
        fireModePendingConfirm = false;
        fireModeBaseSeq = 0;
        predictedFireModeAtNs = 0L;
        lastBurstCommitNs = 0L;
        lastObservedStack = null;
        IN_FLIGHT.clear();
        PENDING_SHOT_PLANS.clear();
        // Ownership: drop stale bindings so an old plan's late release cannot decrement the
        // next weapon's counter.
        ACTIVE_SHOT_PLANS.clear();
    }

    /**
     * Local draw to a TaCZ gun started: predict draw completion locally so the client never waits
     * on a server ack, while requesting authoritative state for reconciliation.
     */
    public static synchronized void onDrawToGun(String weaponKey, long drawMs, long nowNs) {
        clearWeaponState();
        if (weaponKey == null || weaponKey.isEmpty()) return;
        activeWeaponKey = weaponKey;
        long clampedDrawMs = Math.max(0L, drawMs);
        hasDrawSchedule = clampedDrawMs > 0L;
        drawReadyAtNs = nowNs + clampedDrawMs * 1_000_000L;
        if (!serverSupportsReady()) return;
        activeGunSeq = mintSeq();
        activeGunSentNs = nowNs;
        drawResent = false;
        resendAfterNs = nowNs + clampedDrawMs * 1_000_000L + RESEND_AFTER_NS;
        lastResendNs = nowNs;
        sendRequest(activeGunSeq, false);
    }

    /**
     * Observes the held gun key on tick/shoot: arms a fresh sequence if the gun arrived without a
     * local {@code draw()} call (e.g. kit grant or command), otherwise runs rate-limited resend.
     */
    public static synchronized void observeGunKey(String weaponKey, long drawMs, long nowNs) {
        if (weaponKey == null || weaponKey.isEmpty()) {
            if (activeGunSeq != 0 || activeWeaponKey != null) onNotHoldingGun();
            return;
        }
        if (!weaponKey.equals(activeWeaponKey) || (serverSupportsReady() && activeGunSeq == 0)) {
            onDrawToGun(weaponKey, drawMs, nowNs);
            return;
        }
        maybeResend(nowNs);
    }

    /** Client tick / shoot entry point with live {@code LocalPlayer}. */
    public static void observeHeldGun(LocalPlayer player, long nowNs) {
        if (player == null || player.isDeadOrDying()) {
            syncLife(player, false);
            return;
        }
        syncLife(player, true);
        ItemStack hand = player.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(hand);
        if (gun == null) {
            onNotHoldingGun();
            return;
        }
        String key = gun.getGunId(hand) + "@" + player.getInventory().selected;
        boolean needsSwitch;
        synchronized (TaczWeaponReady.class) {
            needsSwitch =
                    !key.equals(activeWeaponKey) || (serverSupportsReady() && activeGunSeq == 0);
        }
        if (needsSwitch) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.gameMode != null) {
                BlockfieldClientBridges.host().ensureHasSentCarriedItem(mc);
            }
            // Use the gun's local draw time when a slot switch is observed ahead of
            // LocalPlayerDraw.draw() so an immediate click queues IS_DRAWING instead of sending
            // into the server's previous item; login / already-drawn guns unlock immediately on
            // the first readyDelayMs=0 ack and never wait for an ack past local drawMs.
            long drawMs =
                    TimelessAPI.getClientGunIndex(gun.getGunId(hand))
                            .map(ClientGunIndex::getGunData)
                            .map(gunData -> (long) (gunData.getDrawTime() * 1000f))
                            .orElse(0L);
            observeGunKey(key, drawMs, nowNs);
            synchronized (TaczWeaponReady.class) {
                lastObservedStack = hand;
            }
        } else {
            boolean stackReplaced;
            synchronized (TaczWeaponReady.class) {
                stackReplaced = lastObservedStack != null && hand != lastObservedStack;
                if (lastObservedStack == null) {
                    lastObservedStack = hand;
                }
            }
            if (stackReplaced) {
                boolean useInventoryAmmo = gun.useInventoryAmmo(hand);
                int handAmmo = gun.getCurrentAmmoCount(hand);
                boolean handBarrel = gun.hasBulletInBarrel(hand);
                boolean openBolt =
                        TimelessAPI.getClientGunIndex(gun.getGunId(hand))
                                .map(ClientGunIndex::getGunData)
                                .map(gunData -> gunData.getBolt() == Bolt.OPEN_BOLT)
                                .orElse(false);
                synchronized (TaczWeaponReady.class) {
                    boolean canCheckSwap =
                            key.equals(activeWeaponKey)
                                    && hasServerState
                                    && IN_FLIGHT.isEmpty()
                                    && !isDrawing(nowNs)
                                    && !isLocalReloading(nowNs)
                                    && !localBolting
                                    && !serverBolting
                                    && (lastBurstCommitNs == 0L
                                            || (nowNs - lastBurstCommitNs) >= BURST_SWAP_GUARD_NS);
                    if (canCheckSwap) {
                        if (!useInventoryAmmo
                                && ((serverAmmo >= 0 && handAmmo != serverAmmo)
                                        || (!openBolt && handBarrel != serverBulletInBarrel))) {
                            onSameSlotGunReplaced(key, nowNs);
                        }
                        lastObservedStack = hand;
                    }
                }
            } else {
                maybeResend(nowNs);
            }
        }

        reapplyPredictedFireMode(player, nowNs);

        if (PARCOOL_LOADED && isLocalReloading(nowNs)) {
            tickExhaustedReload(nowNs, player.tickCount, ParCoolBridge.isExhausted(player));
        }

        // Mirror local predicted chamber consumption for manual-bolt guns so tickAutoBolt() can
        // cycle the bolt after shoot cadence without waiting on a stalled server ack, and self-heal
        // if a previous bolt packet was silently dropped by the server during a stall/cadence race.
        boolean mirrorEmptyBarrel;
        synchronized (TaczWeaponReady.class) {
            mirrorEmptyBarrel = localPredictedNeedsBolt && key.equals(activeWeaponKey);
        }
        if (mirrorEmptyBarrel && gun.hasBulletInBarrel(hand)) {
            GunData gunData =
                    TimelessAPI.getClientGunIndex(gun.getGunId(hand))
                            .map(ClientGunIndex::getGunData)
                            .orElse(null);
            if (gunData != null
                    && TaczWeaponReadyGate.isManualBoltActive(
                            gunData.getBolt() == Bolt.MANUAL_ACTION,
                            gun.getFireMode(hand) == FireMode.BURST,
                            gunData.getScript() != null)) {
                gun.setBulletInBarrel(hand, false);
            }
        }
        LocalPlayerDataHolder holder =
                IClientPlayerGunOperator.fromLocalPlayer(player).getDataHolder();
        if (holder != null && (holder.isBolting || isLocalBolting())) {
            boolean recover;
            synchronized (TaczWeaponReady.class) {
                recover = shouldRecoverDroppedBolt(nowNs, holder.clientStateLock);
                if (recover) {
                    localBolting = false;
                    localBoltStartedNs = 0L;
                }
            }
            if (recover) {
                holder.isBolting = false;
            }
        }
    }

    /** Rate-limited resend when the initial ready packet has not arrived within draw + 1 s. */
    public static synchronized void maybeResend(long nowNs) {
        if (activeGunSeq == 0) return;
        if (hasAcked && TaczWeaponReadyGate.seqAtLeast(lastAckedSeq, activeGunSeq)) return;
        if (!serverSupportsReady()) return;
        if (nowNs - resendAfterNs < 0L) return;
        if (nowNs - lastResendNs < RESEND_EVERY_NS) return;
        lastResendNs = nowNs;
        activeGunSentNs = nowNs;
        drawResent = true;
        sendRequest(activeGunSeq, false);
    }

    /** Records that {@code LocalPlayerBolt.bolt()} just sent a bolt packet. */
    public static synchronized void onBoltStarted(long nowNs) {
        localBolting = true;
        localBoltStartedNs = nowNs;
    }

    /**
     * True while shoot cadence or draw is still active, so {@code LocalPlayerBolt.bolt()} defers
     * until the server's {@code LivingEntityBolt} will accept it instead of silently dropping it.
     */
    public static synchronized boolean shouldDeferBolt(long nowNs) {
        if (isDrawing(nowNs)) return true;
        long rem = remainingCadenceMs(nowNs);
        return rem > 0L;
    }

    /**
     * Server ready/ack packet arrived: ignore stale sequences, pop acknowledged in-flight shots,
     * reconcile authoritative cadence and ammo/bolt state.
     */
    public static synchronized void onReady(WeaponReadyS2CPacket packet, long recvNs) {
        if (packet == null || !packet.valid() || packet.seq <= 0) return;
        if (activeGunSeq == 0 || TaczWeaponReadyGate.seqBefore(packet.seq, activeGunSeq)) return;
        if (hasAcked && TaczWeaponReadyGate.seqBefore(packet.seq, lastAckedSeq)) return;

        boolean matchedInFlight = false;
        long matchedSentNs = 0L;
        while (!IN_FLIGHT.isEmpty()
                && TaczWeaponReadyGate.seqAtLeast(packet.seq, IN_FLIGHT.peekFirst().seq())) {
            InFlightShot shot = IN_FLIGHT.removeFirst();
            if (shot.seq() == packet.seq) {
                matchedInFlight = true;
                matchedSentNs = shot.sentNs();
            }
        }

        boolean isDrawAck =
                !matchedInFlight && packet.seq == activeGunSeq && !hasAcked && !packet.stateSync();
        boolean isStateSync =
                packet.stateSync()
                        || (!packet.rejected()
                                && !matchedInFlight
                                && hasAcked
                                && packet.seq == lastAckedSeq);

        if (matchedInFlight) {
            sampleRtt(recvNs - matchedSentNs);
        } else if (isDrawAck && !drawResent) {
            sampleRtt(recvNs - activeGunSentNs);
        }

        if (packet.noSnapshot()
                && !packet.rejected()
                && packet.seq == activeGunSeq
                && !matchedInFlight) {
            return;
        }

        lastAckedSeq = packet.seq;
        hasAcked = true;

        if (!packet.noSnapshot()) {
            boolean wasServerBolting = serverBolting;
            hasServerState = true;
            serverAmmo = packet.ammoCount;
            serverBulletInBarrel = packet.bulletInBarrel();
            serverBolting = packet.bolting();
            serverNeedsBolt = packet.needsBolt();
            serverHasAmmo = packet.hasAmmo();
            serverManualBolt = packet.manualBolt();
            serverReloading = packet.reloading();
            int wireModeCode = packet.fireModeCode();
            if (wireModeCode != TaczWeaponReadyGate.FIRE_MODE_NONE) {
                serverFireModeCode = wireModeCode;
                FireMode serverMode = decodeFireMode(wireModeCode);
                if (fireModePendingConfirm) {
                    boolean causalBarrier =
                            fireModeBaseSeq > 0
                                    && TaczWeaponReadyGate.seqAfter(packet.seq, fireModeBaseSeq);
                    boolean ageOk = (recvNs - predictedFireModeAtNs) >= (minRttNs() / 2L);
                    if (serverMode == predictedFireMode && (ageOk || causalBarrier)) {
                        fireModePendingConfirm = false;
                    } else if (causalBarrier
                            || (recvNs - predictedFireModeAtNs) >= PREDICTED_FIRE_MODE_TTL_NS) {
                        fireModePendingConfirm = false;
                        hasPredictedFireMode = true;
                        predictedFireMode = serverMode;
                    }
                } else if (serverMode != null) {
                    hasPredictedFireMode = true;
                    predictedFireMode = serverMode;
                }
            }
            if (localReloadActive) {
                if (serverReloading) {
                    if (!reloadWaitingForPriorEnd
                            && (recvNs - localReloadStartedNs) >= (minRttNs() / 2L)) {
                        reloadServerSeen = true;
                    }
                } else if (reloadWaitingForPriorEnd) {
                    // Consume Reload #1's delayed completion without collapsing Reload #2's timer.
                    reloadWaitingForPriorEnd = false;
                } else if (reloadServerSeen
                        && (recvNs - localReloadStartedNs) >= Math.max(100_000_000L, minRttNs())) {
                    // Server confirmed this reload finished (e.g. partial shell reload or early
                    // end): release local reload lock immediately.
                    localReloadEndAtNs = minTime(localReloadEndAtNs, recvNs);
                }
            }
            if (serverBolting) {
                localBolting = true;
            } else if (serverBulletInBarrel) {
                localBolting = false;
                localBoltStartedNs = 0L;
                localPredictedNeedsBolt = false;
            } else if (wasServerBolting) {
                localBolting = false;
                localBoltStartedNs = 0L;
            }
        }

        long delayNs = Math.max(0L, packet.readyDelayMs) * 1_000_000L;
        long minRttNs = minRttNs();
        long clampedRttNs = Math.min(MAX_RTT_COMP_NS, minRttNs);
        long drawRttCompNs = clampedRttNs / 2L;
        long drawAckRttCompNs =
                Math.max(drawRttCompNs, Math.max(0L, clampedRttNs - DRAW_ACK_TICK_MARGIN_NS));
        long cadenceRttCompNs = clampedRttNs;

        if (isStateSync) {
            // Unsolicited server tick updates (burst trailing rounds, reload/bolt transitions)
            // reconcile ammo/bolt flags without pushing an already-anchored cadence back by +RTT.
            if (!packet.noSnapshot() && packet.readyDelayMs == 0 && IN_FLIGHT.isEmpty()) {
                if (hasDrawSchedule) {
                    drawReadyAtNs = minTime(drawReadyAtNs, recvNs);
                }
                if (hasSchedule) {
                    nextReadyAtNs = minTime(nextReadyAtNs, recvNs);
                }
            }
            return;
        }

        if (packet.rejected()) {
            long scheduled = recvNs + Math.max(0L, delayNs - drawRttCompNs);
            nextReadyAtNs =
                    (!hasSchedule || IN_FLIGHT.isEmpty())
                            ? scheduled
                            : maxTime(nextReadyAtNs, scheduled);
            hasSchedule = true;
            if (packet.reloading() && delayNs > 0L) {
                localReloadEndAtNs =
                        localReloadActive ? maxTime(localReloadEndAtNs, scheduled) : scheduled;
                localReloadActive = true;
                reloadServerSeen = true;
                reloadWaitingForPriorEnd = false;
            }
            return;
        }

        if (packet.seq == activeGunSeq && !matchedInFlight) {
            if (packet.readyDelayMs == 0) {
                if (IN_FLIGHT.isEmpty()) {
                    drawReadyAtNs = hasDrawSchedule ? minTime(drawReadyAtNs, recvNs) : recvNs;
                    hasDrawSchedule = true;
                    if (hasSchedule) {
                        nextReadyAtNs = minTime(nextReadyAtNs, recvNs);
                    }
                }
            } else if (hasSchedule && !isDrawing(recvNs)) {
                // Same-slot swap reply carrying remaining shoot cadence (not draw): keep cadence
                // reconciled without re-entering IS_DRAWING.
                long serverFloor = recvNs + Math.max(0L, delayNs - cadenceRttCompNs);
                nextReadyAtNs = maxTime(nextReadyAtNs, serverFloor);
            } else {
                // Always anchor to recvNs (never stale activeGunSentNs after a stalled resend).
                // Compensate up to RTT - TPS-12 tick margin so high-RTT clients avoid extra delay
                // past local draw while never firing before server draw completes.
                long serverDrawEnd = recvNs + Math.max(0L, delayNs - drawAckRttCompNs);
                drawReadyAtNs =
                        (!hasDrawSchedule || IN_FLIGHT.isEmpty())
                                ? serverDrawEnd
                                : maxTime(drawReadyAtNs, serverDrawEnd);
                hasDrawSchedule = true;
            }
            return;
        }
        // T-537: the server checks cadence on the shot stamps, so an accepted shot's ack never
        // moves the local schedule; network jitter can no longer stall held fire.
    }

    /**
     * Receiver entry point: reconciles state and updates client ItemStack mirror when caught up.
     */
    public static void onReady(LocalPlayer player, WeaponReadyS2CPacket packet, long recvNs) {
        boolean caughtUp;
        int ammo;
        boolean barrel;
        boolean bolting;
        FireMode reconcileMode;
        boolean noSnapshot = packet != null && packet.noSnapshot();
        synchronized (TaczWeaponReady.class) {
            onReady(packet, recvNs);
            caughtUp =
                    !noSnapshot
                            && hasServerState
                            && activeGunSeq > 0
                            && hasAcked
                            && TaczWeaponReadyGate.seqAtLeast(lastAckedSeq, activeGunSeq)
                            && IN_FLIGHT.isEmpty();
            ammo = serverAmmo;
            barrel = serverBulletInBarrel;
            bolting = serverBolting;
            reconcileMode =
                    (!fireModePendingConfirm
                                    && serverFireModeCode != TaczWeaponReadyGate.FIRE_MODE_NONE)
                            ? decodeFireMode(serverFireModeCode)
                            : null;
        }
        if (!caughtUp || player == null) return;
        ItemStack hand = player.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(hand);
        if (gun == null) return;
        String key = gun.getGunId(hand) + "@" + player.getInventory().selected;
        synchronized (TaczWeaponReady.class) {
            if (!key.equals(activeWeaponKey)) return;
        }
        if (ammo >= 0) {
            gun.setCurrentAmmoCount(hand, ammo);
        }
        if (reconcileMode != null && gun.getFireMode(hand) != reconcileMode) {
            gun.setFireMode(hand, reconcileMode);
            AttachmentPropertyManager.postChangeEvent(player, hand);
        }
        GunData gunData =
                TimelessAPI.getClientGunIndex(gun.getGunId(hand))
                        .map(ClientGunIndex::getGunData)
                        .orElse(null);
        if (gunData != null && gunData.getBolt() != Bolt.OPEN_BOLT) {
            gun.setBulletInBarrel(hand, barrel);
        }
        LocalPlayerDataHolder holder =
                IClientPlayerGunOperator.fromLocalPlayer(player).getDataHolder();
        if (holder != null) {
            boolean recoverDropped;
            synchronized (TaczWeaponReady.class) {
                recoverDropped = shouldRecoverDroppedBolt(recvNs, holder.clientStateLock);
                if (recoverDropped) {
                    localBolting = false;
                    localBoltStartedNs = 0L;
                }
            }
            if ((!bolting && barrel) || recoverDropped) {
                holder.isBolting = false;
            }
        }
    }

    /**
     * Pre-fire gate at {@code LocalPlayerShoot.shoot()} HEAD. Returns {@code null} when allowed to
     * proceed (optimistically predicting without waiting for acks), or the refusal reason.
     */
    public static synchronized ShootResult preFireGate(
            long nowNs, boolean openBolt, boolean useInventoryAmmo, boolean consumesAmmo) {
        pruneStaleInFlight(nowNs);
        if (!serverSupportsReady()) {
            long rem = remainingCadenceMs(nowNs);
            return rem >= 50L ? ShootResult.COOL_DOWN : null;
        }
        maybeResend(nowNs);
        if (isDrawing(nowNs)) {
            return ShootResult.IS_DRAWING;
        }
        if (isLocalReloading(nowNs)) {
            return ShootResult.IS_RELOADING;
        }
        long rem = remainingCadenceMs(nowNs);
        if (rem >= 50L) {
            return ShootResult.COOL_DOWN;
        }
        if (serverBolting || localBolting) {
            return ShootResult.IS_BOLTING;
        }
        if (hasServerState && consumesAmmo) {
            int pendingAmmo = pendingAmmoCost();
            if (!useInventoryAmmo && serverAmmo >= 0) {
                int total = serverAmmo + (!openBolt && serverBulletInBarrel ? 1 : 0);
                if (total - pendingAmmo <= 0) {
                    return pendingAmmo > 0 ? ShootResult.COOL_DOWN : ShootResult.NO_AMMO;
                }
            } else if (!serverHasAmmo) {
                return ShootResult.NO_AMMO;
            }
        }
        boolean needsBolt =
                hasServerState
                        ? (serverNeedsBolt
                                || (serverManualBolt
                                        && (!serverBulletInBarrel || localPredictedNeedsBolt)))
                        : localPredictedNeedsBolt;
        if (needsBolt) {
            // Check shoot cadence before NEED_BOLT so bolt() never fires while server shoot
            // cooldown is still > 0 (LivingEntityBolt silently drops it and deadlocks the gun).
            return rem > 0L ? ShootResult.COOL_DOWN : ShootResult.NEED_BOLT;
        }
        return null;
    }

    /** True while predicted local draw or server-reconciled draw delay has not yet elapsed. */
    public static synchronized boolean isDrawing(long nowNs) {
        return hasDrawSchedule && (drawReadyAtNs - nowNs) > 0L;
    }

    /**
     * Remaining fire or draw cooldown in ceiling ms, or {@code -1} on old servers before first shot
     * (so TaCZ's default calculation applies). Never returns an artificial 1 s wait for acks.
     */
    public static synchronized long remainingCadenceMs(long nowNs) {
        long drawRemNs = hasDrawSchedule ? Math.max(0L, drawReadyAtNs - nowNs) : 0L;
        if (serverSupportsReady()) {
            long shootRemNs = hasSchedule ? Math.max(0L, nextReadyAtNs - nowNs) : 0L;
            long diffNs = Math.max(drawRemNs, shootRemNs);
            return diffNs <= 0L ? 0L : (diffNs + 999_999L) / 1_000_000L;
        }
        if (!hasSchedule) return -1L;
        long diffNs = nextReadyAtNs - nowNs;
        return diffNs <= 0L ? 0L : (diffNs + 999_999L) / 1_000_000L;
    }

    /**
     * Sub-tick wait in ns when the scheduled executor woke slightly early (bounded to {@link
     * #MAX_EARLY_PARK_NS}) so semi-auto clicks and charge progress are not silently dropped.
     */
    public static synchronized long earlyWakeupWaitNs(long nowNs) {
        long drawRem = hasDrawSchedule ? Math.max(0L, drawReadyAtNs - nowNs) : 0L;
        long shootRem = hasSchedule ? Math.max(0L, nextReadyAtNs - nowNs) : 0L;
        long rem = Math.max(drawRem, shootRem);
        return (rem > 0L && rem <= MAX_EARLY_PARK_NS) ? rem : 0L;
    }

    /** Predicted remaining rounds accounting for server ack minus in-flight shots. */
    public static synchronized int predictedAvailableAmmo(boolean openBolt, int fallbackLocalAmmo) {
        if (!serverSupportsReady() || !hasServerState || serverAmmo < 0) {
            return fallbackLocalAmmo;
        }
        int total = serverAmmo + (!openBolt && serverBulletInBarrel ? 1 : 0);
        return Math.max(0, total - pendingAmmoCost());
    }

    /**
     * Commits a scheduled shot immediately before transmitting {@code ClientMessagePlayerShoot}.
     * Re-validates gun epoch, local/server draw, ammo/bolt boundary and monotonic cadence without
     * blocking on unacked packets during a network stall.
     *
     * @return minted {@code shotSeq > 0} on protocol 16+ servers, {@code 0} on older servers, or
     *     {@code -1} when the scheduled shot must be aborted without sending or playing effects.
     */
    public static synchronized int tryCommitScheduledShot(
            long nowNs, int expectedGunSeq, long intervalMs, int ammoCost, boolean manualBolt) {
        pruneStaleInFlight(nowNs);
        long stepNs = Math.max(1L, intervalMs) * 1_000_000L;
        if (!serverSupportsReady()) {
            if (hasSchedule && isTooEarlyToCommit(nowNs)) {
                return -1;
            }
            markCommitStamp(nowNs);
            nextReadyAtNs = hasSchedule ? maxTime(nowNs, nextReadyAtNs) + stepNs : nowNs + stepNs;
            hasSchedule = true;
            return 0;
        }
        if (activeGunSeq == 0 || activeGunSeq != expectedGunSeq) {
            return -1;
        }
        if (isDrawing(nowNs)) return -1;
        if (isLocalReloading(nowNs)) return -1;
        if (serverBolting || localBolting) return -1;
        if (hasServerState && serverNeedsBolt) return -1;
        if (manualBolt || (hasServerState && serverManualBolt)) {
            if (localPredictedNeedsBolt) return -1;
            if (hasServerState && !serverBulletInBarrel) return -1;
        }
        if (hasServerState && ammoCost > 0) {
            if (serverAmmo >= 0) {
                int total = serverAmmo + (serverBulletInBarrel ? 1 : 0);
                if (total - pendingAmmoCost() <= 0) return -1;
            } else if (!serverHasAmmo) {
                return -1;
            }
        }
        if (hasSchedule && isTooEarlyToCommit(nowNs)) {
            return -1;
        }
        int shotSeq = mintSeq();
        while (IN_FLIGHT.size() >= MAX_IN_FLIGHT_TRACKED) {
            IN_FLIGHT.removeFirst();
        }
        IN_FLIGHT.addLast(new InFlightShot(shotSeq, nowNs, Math.max(0, ammoCost), manualBolt));
        pendingReload = false;
        pendingReloadGunSeq = 0;
        pendingReloadQueuedNs = 0L;
        if (ammoCost > 1) {
            lastBurstCommitNs = nowNs;
        }
        if (manualBolt) {
            localPredictedNeedsBolt = true;
        }
        markCommitStamp(nowNs);
        nextReadyAtNs = hasSchedule ? maxTime(nowNs, nextReadyAtNs) + stepNs : nowNs + stepNs;
        hasSchedule = true;
        return shotSeq;
    }

    /**
     * Same-gun replacement in the same slot (e.g. {@code /item replace}, kit refill, inventory
     * swap, unload): drops only stale server ammo/bolt snapshot and mints a fresh seq so firing or
     * reloading reflects the new stack on tick 0 without wiping active draw/cadence/pendingReload.
     */
    static synchronized void onSameSlotGunReplaced(String weaponKey, long nowNs) {
        if (weaponKey == null || weaponKey.isEmpty() || !weaponKey.equals(activeWeaponKey)) return;
        hasAcked = false;
        lastAckedSeq = 0;
        hasServerState = false;
        serverAmmo = -1;
        serverBulletInBarrel = false;
        serverBolting = false;
        serverNeedsBolt = false;
        serverHasAmmo = false;
        serverManualBolt = false;
        serverReloading = false;
        localPredictedNeedsBolt = false;
        localBolting = false;
        localBoltStartedNs = 0L;
        serverFireModeCode = TaczWeaponReadyGate.FIRE_MODE_NONE;
        hasPredictedFireMode = false;
        predictedFireMode = null;
        predictedFireModeStack = null;
        fireModePendingConfirm = false;
        fireModeBaseSeq = 0;
        predictedFireModeAtNs = 0L;
        pendingFireSelectCount = 0;
        pendingFireSelectGunSeq = 0;
        pendingFireSelectQueuedNs = 0L;
        if (!serverSupportsReady()) return;
        activeGunSeq = mintSeq();
        if (pendingReload) {
            pendingReloadGunSeq = activeGunSeq;
        }
        activeGunSentNs = nowNs;
        drawResent = false;
        resendAfterNs = nowNs + RESEND_AFTER_NS;
        lastResendNs = nowNs;
        sendRequest(activeGunSeq, false);
    }

    /** True while draw or bolting is active so pressing {@code R} queues instead of ghosting. */
    public static synchronized boolean shouldQueueReload(long nowNs) {
        return shouldQueueReload(nowNs, false);
    }

    /**
     * True while draw, bolting, or first-person visual sheathe/init is active so pressing {@code R}
     * queues instead of firing reload before the gun's animation state machine is initialized.
     */
    public static synchronized boolean shouldQueueReload(long nowNs, boolean awaitingVisualDraw) {
        return serverSupportsReady()
                && (isDrawing(nowNs) || serverBolting || localBolting || awaitingVisualDraw);
    }

    /** Queues one reload request for the current weapon epoch to fire as soon as draw/bolt ends. */
    public static synchronized void queuePendingReload(long nowNs) {
        if (activeWeaponKey == null) return;
        pendingReload = true;
        pendingReloadGunSeq = activeGunSeq;
        pendingReloadQueuedNs = nowNs;
    }

    /** Clears any queued reload (player shot, switched weapon, opened screen, or cancelled). */
    public static synchronized void clearPendingReload() {
        pendingReload = false;
        pendingReloadGunSeq = 0;
        pendingReloadQueuedNs = 0L;
    }

    public static synchronized boolean hasPendingReload() {
        return pendingReload;
    }

    /**
     * Polls a queued reload once local draw and bolting finish. Consumes the queue on {@code true}
     * so at most one reload triggers per {@code R} press during draw.
     */
    public static synchronized boolean pollPendingReload(long nowNs) {
        return pollPendingReload(nowNs, false);
    }

    /**
     * Polls a queued reload once local draw, bolting, and melee cooldown finish. Retains the queue
     * while {@code synMelee} is active so a melee-switch race does not drop the reload.
     */
    public static synchronized boolean pollPendingReload(long nowNs, boolean synMelee) {
        if (!pendingReload) return false;
        if (activeWeaponKey == null
                || (serverSupportsReady()
                        && (activeGunSeq == 0 || pendingReloadGunSeq != activeGunSeq))
                || (nowNs - pendingReloadQueuedNs) >= PENDING_RELOAD_TTL_NS) {
            clearPendingReload();
            return false;
        }
        if (synMelee
                || isDrawing(nowNs)
                || serverBolting
                || localBolting
                || isLocalReloading(nowNs)) {
            return false;
        }
        clearPendingReload();
        return true;
    }

    /** Local reload started in {@code LocalPlayerReload.doReload}: lock sprint & double-reloads. */
    public static synchronized void onReloadStarted(
            long nowNs, long durationMs, boolean interruptible, long endingMs) {
        clearPendingReload();
        localReloadActive = true;
        localReloadStartedNs = nowNs;
        localReloadEndAtNs = nowNs + Math.max(200L, durationMs) * 1_000_000L;
        localReloadInterruptible = interruptible;
        localReloadEndingMs = Math.max(0L, endingMs);
        reloadWaitingForPriorEnd = serverReloading;
        reloadServerSeen = false;
        lastExhaustedReloadTick = Long.MIN_VALUE;
    }

    /**
     * Local {@code cancelReload} executed: only shell-by-shell interruptible reloads shorten their
     * remaining lock to the ending animation; magazine guns keep their full local duration because
     * the server ignores cancelReload on non-interruptible guns.
     */
    public static synchronized void onLocalReloadCancelled(long nowNs) {
        clearPendingReload();
        if (localReloadActive && localReloadInterruptible && (localReloadEndAtNs - nowNs) > 0L) {
            long cancelEnd = nowNs + Math.max(100L, localReloadEndingMs) * 1_000_000L;
            localReloadEndAtNs = minTime(localReloadEndAtNs, cancelEnd);
        }
    }

    /** Extends local reload deadline by 50/3 ms per client tick while ParCool stamina is empty. */
    public static synchronized void tickExhaustedReload(
            long nowNs, long clientTick, boolean exhausted) {
        if (!exhausted || !isLocalReloading(nowNs)) return;
        if (clientTick == lastExhaustedReloadTick) return;
        lastExhaustedReloadTick = clientTick;
        localReloadEndAtNs += EXHAUSTED_RELOAD_TICK_NS;
    }

    /** True while the local predicted reload window is actively running. */
    public static synchronized boolean isLocalReloading(long nowNs) {
        return localReloadActive && (localReloadEndAtNs - nowNs) > 0L;
    }

    /**
     * Authoritative local sprint-blocking predicate for {@code LocalPlayerReloadSprintMixin},
     * {@code LocalPlayerSprint}, and {@code TickAnimationEventMixin}: locks sprint immediately on
     * reload start (even before S2C sync at RTT 300 ms), unlocks early when the server confirms
     * reload completion, and never stays stuck on frozen {@code synReloadState} across a 2 s stall.
     */
    public static synchronized boolean isReloadingForSprint(long nowNs, boolean synReloading) {
        if (!serverSupportsReady()) return synReloading;
        if (localReloadActive) {
            if ((localReloadEndAtNs - nowNs) > 0L) {
                return true;
            }
            if (!synReloading && !serverReloading) {
                localReloadActive = false;
            }
            return false;
        }
        return hasServerState ? serverReloading : synReloading;
    }

    /**
     * Replacement for TaCZ's {@code LocalPlayerDataHolder.tickStateLock()} on protocol 16+: never
     * times out prematurely at 250 ms during a 900 ms draw at RTT >= 250 ms, and never stays frozen
     * on stale server-synced draw/reload fields across a network stall.
     */
    public static synchronized boolean isStateLocked(long nowNs, boolean synMelee) {
        return isDrawing(nowNs)
                || isLocalReloading(nowNs)
                || serverBolting
                || localBolting
                || remainingCadenceMs(nowNs) > 0L
                || synMelee;
    }

    /**
     * Reload-specific state lock (excludes shoot cooldown so {@code reloadInterruptsShooting} still
     * works) replacing both vanilla {@code clientStateLock} and {@code tacz-tweaks}'s raw synced
     * check on protocol 16+.
     */
    public static synchronized boolean isReloadBlockedByStateLock(long nowNs, boolean synMelee) {
        return isDrawing(nowNs)
                || isLocalReloading(nowNs)
                || serverBolting
                || localBolting
                || synMelee;
    }

    /**
     * Predicted magazine ammo count accounting for in-flight shots so {@code canReload} allows
     * reloading right after shooting during a stall before vanilla {@code SetSlotPacket} arrives.
     * Uses each in-flight shot's own {@code manualBolt} mode so switching fire modes mid-flight on
     * dual-mode shotguns ({@code spas_12}/{@code spaz12}) neither subtracts a chamber-only SEMI
     * shot nor loses an auto-chambered BURST shot.
     */
    public static synchronized int predictedMagAmmo(boolean manualBolt, int fallbackMagAmmo) {
        if (!serverSupportsReady()) return fallbackMagAmmo;
        int base = (hasServerState && serverAmmo >= 0) ? serverAmmo : fallbackMagAmmo;
        return Math.max(0, base - pendingMagAmmoCost());
    }

    /** True when predicted/authoritative state knows the chamber is empty for reload type check. */
    public static synchronized boolean hasPredictedEmptyChamber() {
        if (!serverSupportsReady()) return false;
        if (localPredictedNeedsBolt) return true;
        if (!hasServerState) return false;
        if (!serverBulletInBarrel) return true;
        int magCost = pendingMagAmmoCost();
        return serverAmmo >= 0 && magCost > 0 && (serverAmmo + 1 - magCost) <= 0;
    }

    /**
     * Local reload state view for TaCZ {@code preCheck} and {@code cancelReload} on protocol 16+.
     */
    public static synchronized ReloadState localReloadStateOrFallback(
            long nowNs, ReloadState original) {
        if (!serverSupportsReady()) return original;
        if (isLocalReloading(nowNs)) {
            return (original != null && original.getStateType().isReloading())
                    ? original
                    : LOCAL_RELOADING_STATE;
        }
        return NOT_RELOADING_STATE;
    }

    public static synchronized boolean serverReloading() {
        return serverReloading;
    }

    /**
     * Anchors the monotonic wire timestamp clock when {@code ServerMessageSyncBaseTimestamp} lands,
     * resetting the monotonic high-water mark for the new epoch.
     */
    public static synchronized void onSyncBaseTimestamp(long nowNs) {
        hasBaseSync = true;
        baseSyncNs = nowNs;
        lastWireTimestampMs = Long.MIN_VALUE;
    }

    /**
     * Monotonic relative ms for {@code ClientMessagePlayerShoot}; immune to OS wall-clock steps.
     */
    public static synchronized long monotonicWireTimestamp(long nowNs, long fallbackRelativeMs) {
        if (!hasBaseSync) return fallbackRelativeMs;
        if (hasCommitStamp) nowNs = maxTime(nowNs, commitStampNs);
        long offsetMs = (nowNs - baseSyncNs) / 1_000_000L;
        if (lastWireTimestampMs != Long.MIN_VALUE && offsetMs <= lastWireTimestampMs) {
            offsetMs = lastWireTimestampMs + 1L;
        }
        lastWireTimestampMs = offsetMs;
        return offsetMs;
    }

    private static void markCommitStamp(long nowNs) {
        commitStampNs = hasSchedule ? maxTime(nowNs, nextReadyAtNs) : nowNs;
        hasCommitStamp = true;
    }

    private static boolean isTooEarlyToCommit(long nowNs) {
        return (nextReadyAtNs - EARLY_WAKEUP_TOLERANCE_NS - nowNs) > 0L;
    }

    private static void pruneStaleInFlight(long nowNs) {
        while (!IN_FLIGHT.isEmpty()
                && (nowNs - IN_FLIGHT.peekFirst().sentNs()) >= STALE_IN_FLIGHT_NS) {
            IN_FLIGHT.removeFirst();
        }
    }

    private static boolean shouldRecoverDroppedBolt(long nowNs, boolean clientStateLock) {
        if (!hasServerState || serverBolting) return false;
        if (serverBulletInBarrel) return true;
        // On protocol 16+, LocalPlayerDataHolderMixin drives clientStateLock from isStateLocked,
        // which includes localBolting; exclude localBolting here so a dropped bolt packet can
        // never deadlock its own recovery.
        boolean blocked =
                serverSupportsReady()
                        ? (isDrawing(nowNs)
                                || isLocalReloading(nowNs)
                                || remainingCadenceMs(nowNs) > 0L)
                        : clientStateLock;
        if (!serverNeedsBolt || blocked) return false;
        if (localBoltStartedNs == 0L) return true;
        long timeoutNs = Math.max(BOLT_DROP_RECOVER_MIN_NS, maxRttNs() + 150_000_000L);
        return (nowNs - localBoltStartedNs) >= timeoutNs;
    }

    private static void sampleRtt(long rttNs) {
        if (rttNs < 0L || rttNs > MAX_RTT_SAMPLE_NS) return;
        RTT_SAMPLES[rttIdx] = rttNs;
        rttIdx = (rttIdx + 1) % RTT_WINDOW;
        if (rttCount < RTT_WINDOW) rttCount++;
    }

    private static long minRttNs() {
        if (rttCount == 0) return 0L;
        long min = RTT_SAMPLES[0];
        for (int i = 1; i < rttCount; i++) {
            if (RTT_SAMPLES[i] < min) min = RTT_SAMPLES[i];
        }
        return min;
    }

    private static long maxRttNs() {
        if (rttCount == 0) return 0L;
        long max = RTT_SAMPLES[0];
        for (int i = 1; i < rttCount; i++) {
            if (RTT_SAMPLES[i] > max) max = RTT_SAMPLES[i];
        }
        return max;
    }

    private static int pendingAmmoCost() {
        int sum = 0;
        for (InFlightShot shot : IN_FLIGHT) {
            sum += shot.ammoCost();
        }
        return sum;
    }

    private static int pendingMagAmmoCost() {
        int sum = 0;
        for (InFlightShot shot : IN_FLIGHT) {
            if (!shot.manualBolt()) {
                sum += shot.ammoCost();
            }
        }
        return sum;
    }

    private static long maxTime(long a, long b) {
        return (a - b) >= 0L ? a : b;
    }

    private static long minTime(long a, long b) {
        return (a - b) <= 0L ? a : b;
    }

    public static synchronized int activeGunSeq() {
        return activeGunSeq;
    }

    public static synchronized int lastAckedSeq() {
        return lastAckedSeq;
    }

    public static synchronized int inFlightCount() {
        return IN_FLIGHT.size();
    }

    public static synchronized boolean hasServerState() {
        return hasServerState;
    }

    public static synchronized int serverAmmo() {
        return serverAmmo;
    }

    public static synchronized boolean serverBulletInBarrel() {
        return serverBulletInBarrel;
    }

    public static synchronized boolean serverNeedsBolt() {
        return serverNeedsBolt;
    }

    public static synchronized boolean serverBolting() {
        return serverBolting;
    }

    public static synchronized boolean isLocalBolting() {
        return localBolting;
    }

    public static synchronized boolean isWaitingForInitialReady() {
        return serverSupportsReady()
                && activeGunSeq > 0
                && (!hasAcked || TaczWeaponReadyGate.seqBefore(lastAckedSeq, activeGunSeq));
    }

    public static int encodeFireMode(FireMode fireMode) {
        if (fireMode == null) return TaczWeaponReadyGate.FIRE_MODE_NONE;
        return switch (fireMode) {
            case AUTO -> TaczWeaponReadyGate.FIRE_MODE_AUTO;
            case SEMI -> TaczWeaponReadyGate.FIRE_MODE_SEMI;
            case BURST -> TaczWeaponReadyGate.FIRE_MODE_BURST;
            default -> TaczWeaponReadyGate.FIRE_MODE_NONE;
        };
    }

    public static FireMode decodeFireMode(int code) {
        return switch (code) {
            case TaczWeaponReadyGate.FIRE_MODE_AUTO -> FireMode.AUTO;
            case TaczWeaponReadyGate.FIRE_MODE_SEMI -> FireMode.SEMI;
            case TaczWeaponReadyGate.FIRE_MODE_BURST -> FireMode.BURST;
            default -> null;
        };
    }

    public static int buildShotFlags(FireMode fireMode, boolean aimReady) {
        // NIT 4: C2S fire-mode bits are never read by the server (only HAS_CONTEXT/AIM_READY
        // gate spread); stop sending them so the wire carries no dead field.
        int flags = WeaponReadyRequestC2SPacket.SHOT_FLAG_HAS_CONTEXT;
        if (aimReady) {
            flags |= WeaponReadyRequestC2SPacket.SHOT_FLAG_AIM_READY;
        }
        return flags;
    }

    /** Records an explicit local ADS toggle from {@code LocalPlayerAim.aim(boolean)}. */
    public static synchronized void onLocalAimChanged(boolean isAim, long nowNs) {
        if (!hasLocalAim) {
            hasLocalAim = true;
            localAiming = isAim;
            localAimUpdatedNs = nowNs;
            return;
        }
        if (isAim == localAiming) return;
        if (hasLocalAimTime) {
            localAimProgress = computeLocalAimProgress(nowNs, lastLocalAimTimeSec);
        }
        localAiming = isAim;
        localAimUpdatedNs = nowNs;
    }

    /** Advances monotonic client ADS progress without tick-1 idle delta jumps. */
    public static synchronized float tickLocalAim(boolean isAim, float aimTimeSec, long nowNs) {
        float clampedAimTime = Float.isFinite(aimTimeSec) ? Math.max(0f, aimTimeSec) : 0f;
        if (!hasLocalAim) {
            hasLocalAim = true;
            localAiming = isAim;
            localAimUpdatedNs = nowNs;
            hasLocalAimTime = true;
            lastLocalAimTimeSec = clampedAimTime;
            return localAimProgress;
        }
        if (isAim != localAiming) {
            if (hasLocalAimTime) {
                localAimProgress = computeLocalAimProgress(nowNs, lastLocalAimTimeSec);
            }
            localAiming = isAim;
            localAimUpdatedNs = nowNs;
            hasLocalAimTime = true;
            lastLocalAimTimeSec = clampedAimTime;
            return localAimProgress;
        }
        hasLocalAimTime = true;
        lastLocalAimTimeSec = clampedAimTime;
        localAimProgress = computeLocalAimProgress(nowNs, clampedAimTime);
        localAimUpdatedNs = nowNs;
        return localAimProgress;
    }

    public static synchronized void resetLocalAim() {
        hasLocalAim = false;
        localAiming = false;
        localAimProgress = 0f;
        localAimUpdatedNs = 0L;
        hasLocalAimTime = false;
        lastLocalAimTimeSec = 0f;
    }

    public static synchronized boolean isLocalAimReady(long nowNs) {
        if (!hasLocalAim || !localAiming) return false;
        if (!hasLocalAimTime) return false;
        return computeLocalAimProgress(nowNs, lastLocalAimTimeSec)
                >= TaczWeaponReadyGate.CLIENT_ADS_READY_PROGRESS;
    }

    private static float computeLocalAimProgress(long nowNs, float aimTimeSec) {
        long dtNs = nowNs - localAimUpdatedNs;
        if (dtNs <= 0L) return localAimProgress;
        if (aimTimeSec <= 0f) {
            return localAiming ? 1.0f : 0.0f;
        }
        float delta = (float) (dtNs / (aimTimeSec * 1_000_000_000.0));
        return localAiming
                ? Math.min(1.0f, localAimProgress + delta)
                : Math.max(0.0f, localAimProgress - delta);
    }

    /** Marks a scheduled shot task whose {@code ClientMessagePlayerShoot} is not yet sent. */
    public static synchronized void beginScheduledShot(long nowNs) {
        pendingScheduledShots++;
        pendingScheduledShotAtNs = nowNs;
    }

    /** Idempotently releases a scheduled shot once its shoot packet has been sent or aborted. */
    public static synchronized void releaseScheduledShot(ScheduledShotPlan plan) {
        if (plan == null || plan.shotReleased().compareAndSet(false, true)) {
            if (pendingScheduledShots > 0) {
                pendingScheduledShots--;
            }
        }
    }

    public static synchronized boolean hasPendingScheduledShot(long nowNs) {
        if (pendingScheduledShots <= 0) return false;
        if ((nowNs - pendingScheduledShotAtNs) >= SCHEDULED_SHOT_PENDING_TTL_NS) {
            pendingScheduledShots = 0;
            // Ownership: TTL starts a new generation; old plans must not decrement the next one.
            PENDING_SHOT_PLANS.clear();
            ACTIVE_SHOT_PLANS.clear();
            return false;
        }
        return true;
    }

    /**
     * True when {@code fireSelect()} must queue instead of running immediately: during draw,
     * reload, bolt, melee cooldown, or while a scheduled shot has not yet sent its shoot packet.
     * Shoot cadence cooldown does NOT block {@code fireSelect()}. NIT 6: local bolt state alone
     * gates here; a stale server bolting flag must not hold a switch across a stall (the server
     * defers it authoritatively when still bolting).
     */
    public static synchronized boolean shouldQueueFireSelect(long nowNs, boolean synMelee) {
        return serverSupportsReady()
                && (isDrawing(nowNs)
                        || isLocalReloading(nowNs)
                        || localBolting
                        || synMelee
                        || hasPendingScheduledShot(nowNs));
    }

    public static synchronized void queuePendingFireSelect(long nowNs, int modeCount) {
        if (activeWeaponKey == null || modeCount == 1) return;
        if (pendingFireSelectGunSeq != activeGunSeq
                || (nowNs - pendingFireSelectQueuedNs) >= PENDING_FIRE_SELECT_TTL_NS) {
            pendingFireSelectCount = 0;
        }
        pendingFireSelectGunSeq = activeGunSeq;
        pendingFireSelectQueuedNs = nowNs;
        if (modeCount >= 2) {
            pendingFireSelectCount = (pendingFireSelectCount + 1) % modeCount;
        } else {
            pendingFireSelectCount = Math.min(2, pendingFireSelectCount + 1);
        }
        if (pendingFireSelectCount <= 0) {
            clearPendingFireSelect();
        }
    }

    public static synchronized void clearPendingFireSelect() {
        pendingFireSelectCount = 0;
        pendingFireSelectGunSeq = 0;
        pendingFireSelectQueuedNs = 0L;
    }

    public static synchronized boolean hasPendingFireSelect() {
        return pendingFireSelectCount > 0;
    }

    public static synchronized boolean pollPendingFireSelect(long nowNs, boolean synMelee) {
        if (pendingFireSelectCount <= 0) return false;
        if (activeWeaponKey == null
                || (serverSupportsReady()
                        && (activeGunSeq == 0 || pendingFireSelectGunSeq != activeGunSeq))
                || (nowNs - pendingFireSelectQueuedNs) >= PENDING_FIRE_SELECT_TTL_NS) {
            clearPendingFireSelect();
            return false;
        }
        if (shouldQueueFireSelect(nowNs, synMelee)) {
            return false;
        }
        pendingFireSelectCount--;
        if (pendingFireSelectCount <= 0) {
            clearPendingFireSelect();
        }
        return true;
    }

    /**
     * Re-applies an unconfirmed locally predicted {@link FireMode} onto the held {@link ItemStack}
     * immediately after vanilla container sync packets ({@code SetSlot}/{@code SetContent}) and on
     * tick observation so HUD rendering and follow-up shots never observe a stale pre-switch mode.
     */
    public static void reapplyPredictedFireMode(LocalPlayer player, long nowNs) {
        if (player == null || player.isDeadOrDying()) return;
        ItemStack hand = player.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(hand);
        if (gun == null) return;
        String key = gun.getGunId(hand) + "@" + player.getInventory().selected;
        FireMode restoreFireMode = null;
        synchronized (TaczWeaponReady.class) {
            if (key.equals(activeWeaponKey) && hasPredictedFireMode && fireModePendingConfirm) {
                if ((nowNs - predictedFireModeAtNs) >= PREDICTED_FIRE_MODE_TTL_NS) {
                    fireModePendingConfirm = false;
                    // TTL expiry restores the last known server mode instead of keeping a
                    // rejected local prediction for follow-up shots.
                    if (serverFireModeCode != TaczWeaponReadyGate.FIRE_MODE_NONE) {
                        FireMode serverMode = decodeFireMode(serverFireModeCode);
                        if (serverMode != null) {
                            predictedFireMode = serverMode;
                            restoreFireMode = serverMode;
                        }
                    }
                } else {
                    restoreFireMode = predictedFireMode;
                }
            }
        }
        if (restoreFireMode != null && gun.getFireMode(hand) != restoreFireMode) {
            gun.setFireMode(hand, restoreFireMode);
            AttachmentPropertyManager.postChangeEvent(player, hand);
        }
    }

    /** Records a locally executed fire-mode switch to protect against stale SetSlotPackets. */
    public static synchronized void onLocalFireSelect(FireMode newMode, long nowNs) {
        onLocalFireSelect(newMode, null, nowNs);
    }

    /** Records a locally executed fire-mode switch bound to its stack instance. */
    public static synchronized void onLocalFireSelect(
            FireMode newMode, ItemStack stack, long nowNs) {
        if (newMode == null || newMode == FireMode.UNKNOWN) return;
        hasPredictedFireMode = true;
        predictedFireMode = newMode;
        predictedFireModeStack = stack;
        fireModePendingConfirm = true;
        fireModeBaseSeq = nextSeq;
        predictedFireModeAtNs = nowNs;
    }

    public static synchronized FireMode predictedFireMode() {
        return predictedFireMode;
    }

    public static synchronized boolean isFireModePendingConfirm() {
        return fireModePendingConfirm;
    }
}
