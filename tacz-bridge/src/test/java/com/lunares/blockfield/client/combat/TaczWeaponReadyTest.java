package com.lunares.blockfield.client.combat;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.lunares.blockfield.common.combat.TaczWeaponReadyGate;
import com.lunares.blockfield.network.packet.WeaponReadyRequestC2SPacket;
import com.lunares.blockfield.network.packet.WeaponReadyS2CPacket;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.entity.ShootResult;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.client.gameplay.LocalPlayerDataHolder;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.SharedConstants;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Behavioral tests for client-side TaCZ WeaponReady(seq) fire readiness: (a) cadence & seq ready
 * authority, (b) ammo/bolt boundary reconciliation without ghost shots, (c) monotonic wire clock.
 */
class TaczWeaponReadyTest {
    private static final long MS = 1_000_000L;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void reset() {
        TaczWeaponReady.reset();
    }

    private static int flags(
            boolean accepted,
            boolean rejected,
            boolean barrel,
            boolean bolting,
            boolean needsBolt,
            boolean hasAmmo,
            boolean manualBolt) {
        int f = 0;
        if (accepted) f |= WeaponReadyS2CPacket.FLAG_ACCEPTED;
        if (rejected) f |= WeaponReadyS2CPacket.FLAG_REJECTED;
        if (barrel) f |= WeaponReadyS2CPacket.FLAG_BULLET_IN_BARREL;
        if (bolting) f |= WeaponReadyS2CPacket.FLAG_BOLTING;
        if (needsBolt) f |= WeaponReadyS2CPacket.FLAG_NEEDS_BOLT;
        if (hasAmmo) f |= WeaponReadyS2CPacket.FLAG_HAS_AMMO;
        if (manualBolt) f |= WeaponReadyS2CPacket.FLAG_MANUAL_BOLT;
        return f;
    }

    @Test
    void holdsShotUntilServerAcksCurrentWeaponSeqAndCadenceElapses() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 900L, 1_000L * MS);
            ArgumentCaptor<WeaponReadyRequestC2SPacket> sent =
                    ArgumentCaptor.forClass(WeaponReadyRequestC2SPacket.class);
            network.verify(() -> ClientPlayNetworking.send(sent.capture()));
            assertEquals(1, sent.getValue().seq);
            assertFalse(sent.getValue().forShot);
            assertEquals(1, TaczWeaponReady.activeGunSeq());

            // Before server ack: client must NOT show a shot.
            assertEquals(
                    ShootResult.IS_DRAWING,
                    TaczWeaponReady.preFireGate(1_050L * MS, false, false, true));

            // Server acks seq=1 with 200 ms draw remaining, 30 rounds ready (80 ms RTT -> 40 ms
            // half-RTT comp -> server draw ends at 1_080 + 200 - 40 = 1_240 ms).
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 200, 30, flags(true, false, true, false, false, true, false)),
                    1_080L * MS);
            assertEquals(1, TaczWeaponReady.lastAckedSeq());

            // At 1_100 ms (142 ms left): still drawing, no ghost shot.
            assertEquals(
                    ShootResult.IS_DRAWING,
                    TaczWeaponReady.preFireGate(1_100L * MS, false, false, true));
            assertEquals(140L, TaczWeaponReady.remainingCadenceMs(1_100L * MS));

            // At 1_242 ms: draw schedule elapsed -> allowed.
            assertNull(TaczWeaponReady.preFireGate(1_242L * MS, false, false, true));
            assertEquals(0L, TaczWeaponReady.remainingCadenceMs(1_242L * MS));

            // Commit shot 1 (63 ms interval): next ready moves to exactly 1_305 ms.
            int shotSeq = TaczWeaponReady.tryCommitScheduledShot(1_242L * MS, 1, 63L, 1, false);
            assertEquals(2, shotSeq);
            assertEquals(1, TaczWeaponReady.inFlightCount());
            assertTrue(TaczWeaponReady.remainingCadenceMs(1_242L * MS) >= 63L);
            // At +10 ms (55 ms remaining >= 50 ms): blocked before scheduling.
            assertEquals(
                    ShootResult.COOL_DOWN,
                    TaczWeaponReady.preFireGate(1_252L * MS, false, false, true));
            // At +20 ms (45 ms remaining < 50 ms): allowed to schedule, but scheduled lambda cannot
            // commit early if timer wakes up 25 ms ahead of schedule.
            assertNull(TaczWeaponReady.preFireGate(1_262L * MS, false, false, true));
            assertEquals(-1, TaczWeaponReady.tryCommitScheduledShot(1_282L * MS, 1, 63L, 1, false));
            // At 1_307 ms: commits cleanly with seq=3.
            assertEquals(3, TaczWeaponReady.tryCommitScheduledShot(1_307L * MS, 1, 63L, 1, false));
        }
    }

    @Test
    void lastRoundAmmoBoundaryBlocksGhostShotBeforeVanillaSlotSyncArrives() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:ak47@0", 0L, 100L * MS);
            // Server confirms 1 round left (ammo=0, bulletInBarrel=true -> total 1).
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 0, flags(true, false, true, false, false, true, false)),
                    150L * MS);

            // Shot 1 consumes the last round and is still in flight (150 ms RTT).
            assertNull(TaczWeaponReady.preFireGate(200L * MS, false, false, true));
            int seq1 = TaczWeaponReady.tryCommitScheduledShot(200L * MS, 1, 96L, 1, false);
            assertEquals(2, seq1);

            // At 300 ms (cadence elapsed, but server slot sync STILL hasn't arrived and ItemStack
            // would still look like 1 bullet): client must block instead of ghost-banging!
            assertEquals(0, TaczWeaponReady.predictedAvailableAmmo(false, 1));
            ShootResult blocked = TaczWeaponReady.preFireGate(300L * MS, false, false, true);
            assertNotNull(blocked, "must block ghost shot while last round is in flight");
            assertEquals(-1, TaczWeaponReady.tryCommitScheduledShot(300L * MS, 1, 96L, 1, false));

            // Server ack arrives confirming ammo=0, barrel=false, hasAmmo=false.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq1, 96, 0, flags(true, false, false, false, false, false, false)),
                    350L * MS);
            assertEquals(0, TaczWeaponReady.inFlightCount());
            assertEquals(
                    ShootResult.NO_AMMO,
                    TaczWeaponReady.preFireGate(450L * MS, false, false, true));

            // Reload finishes on server -> unsolicited push restores ammo=30, barrel=true.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq1, 0, 30, flags(true, false, true, false, false, true, false)),
                    2_500L * MS);
            assertNull(TaczWeaponReady.preFireGate(2_500L * MS, false, false, true));
        }
    }

    @Test
    void manualBoltBoundaryBlocksGhostShotUntilServerConfirmsBoltComplete() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 100L * MS);
            // Manual-action gun: 4 in mag + 1 in barrel, ready to fire.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, true, false, false, true, true)),
                    150L * MS);

            // Shot 1 fires (manualBolt=true) and is in flight across 150 ms RTT.
            assertNull(TaczWeaponReady.preFireGate(200L * MS, false, false, true));
            int seq1 = TaczWeaponReady.tryCommitScheduledShot(200L * MS, 1, 200L, 1, true);
            assertEquals(2, seq1);

            // Before server ack arrives, stale client ItemStack still has bulletInBarrel=true:
            // client blocks during shoot cadence (COOL_DOWN) and switches to NEED_BOLT once
            // shoot cadence elapses, never firing a second ghost shot.
            assertEquals(
                    ShootResult.COOL_DOWN,
                    TaczWeaponReady.preFireGate(250L * MS, false, false, true));
            assertEquals(-1, TaczWeaponReady.tryCommitScheduledShot(450L * MS, 1, 200L, 1, true));

            // Server acks shot 1: barrel=false, needsBolt=true -> client reconciles to NEED_BOLT.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq1, 200, 4, flags(true, false, false, false, true, true, true)),
                    350L * MS);
            assertTrue(TaczWeaponReady.serverNeedsBolt());
            assertFalse(TaczWeaponReady.serverBulletInBarrel());
            assertEquals(
                    ShootResult.NEED_BOLT,
                    TaczWeaponReady.preFireGate(600L * MS, false, false, true));

            // Server finishes bolting -> pushes barrel=true, needsBolt=false, bolting=false,
            // ammo=3.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq1, 0, 3, flags(true, false, true, false, false, true, true)),
                    1_200L * MS);
            assertFalse(TaczWeaponReady.serverNeedsBolt());
            assertTrue(TaczWeaponReady.serverBulletInBarrel());
            assertEquals(3, TaczWeaponReady.serverAmmo());
            assertNull(TaczWeaponReady.preFireGate(1_200L * MS, false, false, true));
        }
    }

    @Test
    void serverRejectionPushesCadenceBackAndPreventsCascadingGhostShots() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 30, flags(true, false, true, false, false, true, false)),
                    50L * MS);

            int seq1 = TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 63L, 1, false);
            assertEquals(2, seq1);

            // Server rejects seq1 (e.g., COOL_DOWN with 250 ms remaining at recv=180 ms,
            // minRtt=50 ms -> halfRtt=25 ms -> ready at 180 + 250 - 25 + 2 = 407 ms).
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq1, 250, 30, flags(false, true, true, false, false, true, false)),
                    180L * MS);
            assertEquals(
                    ShootResult.COOL_DOWN,
                    TaczWeaponReady.preFireGate(300L * MS, false, false, true));
            assertEquals(31, TaczWeaponReady.predictedAvailableAmmo(false, 31));
            assertNull(TaczWeaponReady.preFireGate(410L * MS, false, false, true));
        }
    }

    @Test
    void staleSeqFromPreviousGunOrPreDeathLifeNeverUnlocks() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            Object life1 = new Object();
            Object life2 = new Object();
            TaczWeaponReady.syncLife(life1, true);
            TaczWeaponReady.onDrawToGun("tacz:ak47@0", 500L, 0L);
            assertEquals(1, TaczWeaponReady.activeGunSeq());

            // Switch to another gun before ack 1 arrives -> active seq becomes 2.
            TaczWeaponReady.onDrawToGun("tacz:hk416d@1", 500L, 100L * MS);
            assertEquals(2, TaczWeaponReady.activeGunSeq());

            // Stale ack for seq=1 must be ignored.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 30, flags(true, false, true, false, false, true, false)),
                    150L * MS);
            assertEquals(
                    ShootResult.IS_DRAWING,
                    TaczWeaponReady.preFireGate(150L * MS, false, false, true));

            // Death + respawn keeps nextSeq monotonic so pre-death ack seq=2 cannot unlock seq=3.
            TaczWeaponReady.syncLife(life2, true);
            TaczWeaponReady.onDrawToGun("tacz:hk416d@1", 500L, 200L * MS);
            assertEquals(3, TaczWeaponReady.activeGunSeq());
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            2, 0, 30, flags(true, false, true, false, false, true, false)),
                    250L * MS);
            assertEquals(
                    ShootResult.IS_DRAWING,
                    TaczWeaponReady.preFireGate(250L * MS, false, false, true));
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            3, 0, 30, flags(true, false, true, false, false, true, false)),
                    260L * MS);
            assertNull(TaczWeaponReady.preFireGate(260L * MS, false, false, true));
        }
    }

    @Test
    void monotonicWireTimestampIgnoresWallClockJump() {
        TaczWeaponReady.onSyncBaseTimestamp(1_000L * MS);
        long t1 = TaczWeaponReady.monotonicWireTimestamp(1_100L * MS, -9_999L);
        long t2 = TaczWeaponReady.monotonicWireTimestamp(1_200L * MS, 999_999L);
        assertEquals(100L, t1);
        assertEquals(200L, t2);
    }

    @Test
    void oldServerWithoutWeaponReadyChannelFallsBackGracefully() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(false);

            TaczWeaponReady.onDrawToGun("tacz:ak47@0", 500L, 0L);
            network.verify(() -> ClientPlayNetworking.send(any()), never());
            assertNull(TaczWeaponReady.preFireGate(600L * MS, false, false, true));
        }
    }

    @Test
    void drawCompletesLocallyWithoutWaitingForServerAck() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 900L, 1_000L * MS);
            assertEquals(
                    ShootResult.IS_DRAWING,
                    TaczWeaponReady.preFireGate(1_500L * MS, false, false, true));

            // 2.5 s network stall: local draw finished at 1_900 ms with NO server ack yet.
            // Client must predict and fire immediately instead of freezing on IS_DRAWING.
            assertNull(
                    TaczWeaponReady.preFireGate(1_950L * MS, false, false, true),
                    "client must not freeze waiting for draw ack after local draw completes");
            assertEquals(0L, TaczWeaponReady.remainingCadenceMs(1_950L * MS));
            assertTrue(
                    TaczWeaponReady.tryCommitScheduledShot(1_950L * MS, 1, 63L, 1, false) > 0,
                    "client must commit predicted shot during draw-ack stall");
        }
    }

    @Test
    void nullSnapshotAckDoesNotLockClientInPermanentNoAmmo() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 100L * MS);
            // Server replied before its held slot had the gun (snapshot == null -> NO_SNAPSHOT).
            int noSnapFlags = WeaponReadyS2CPacket.FLAG_ACCEPTED | (1 << 8);
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, -1, noSnapFlags), 150L * MS);
            assertNull(
                    TaczWeaponReady.preFireGate(150L * MS, false, false, true),
                    "null server snapshot must keep local fallback instead of locking NO_AMMO");
        }
    }

    @Test
    void lateAckForEarlierShotDoesNotDelayHeldFire() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);
            int accepted = flags(true, false, true, false, false, true, false);
            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, 30, accepted), 20L * MS);

            int first = TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 63L, 1, false);
            assertEquals(2, first);
            assertEquals(3, TaczWeaponReady.tryCommitScheduledShot(165L * MS, 1, 63L, 1, false));

            // The first ack arrives just as the third shot is due. Shot two is still in flight.
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(first, 63, 29, accepted), 230L * MS);
            assertEquals(first, TaczWeaponReady.lastAckedSeq());
            assertEquals(4, TaczWeaponReady.tryCommitScheduledShot(230L * MS, 1, 63L, 1, false));
        }
    }

    @Test
    void stallDoesNotFreezeFiringAfterEightInFlightShots() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 30, flags(true, false, true, false, false, true, false)),
                    50L * MS);

            // 2 s network stall mid-spray: 15 consecutive shots at 65 ms cadence with zero acks.
            for (int i = 0; i < 15; i++) {
                long t = (200L + i * 65L) * MS;
                assertNull(
                        TaczWeaponReady.preFireGate(t, false, false, true),
                        "shot " + (i + 1) + " must not freeze on in-flight cap during stall");
                int seq = TaczWeaponReady.tryCommitScheduledShot(t, 1, 63L, 1, false);
                assertTrue(seq > 0, "shot " + (i + 1) + " must commit optimistically during stall");
            }
        }
    }

    @Test
    void manualBoltChecksShootCadenceBeforeNeedBolt() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, true, false, false, true, true)),
                    50L * MS);

            int seq1 = TaczWeaponReady.tryCommitScheduledShot(1_000L * MS, 1, 500L, 1, true);
            assertTrue(seq1 > 0);

            // Server acks shot 1 at 1_150 ms with 350 ms shoot cooldown still running + needsBolt.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq1, 350, 4, flags(true, false, false, false, true, true, true)),
                    1_150L * MS);

            // At 1_250 ms (250 ms shoot cadence still left): MUST return COOL_DOWN, never
            // NEED_BOLT (which triggers bolt() that the server silently drops, deadlocking m700).
            assertEquals(
                    ShootResult.COOL_DOWN,
                    TaczWeaponReady.preFireGate(1_250L * MS, false, false, true));

            // Once shoot cadence elapses at 1_510 ms: NEED_BOLT is allowed.
            assertEquals(
                    ShootResult.NEED_BOLT,
                    TaczWeaponReady.preFireGate(1_510L * MS, false, false, true));
        }
    }

    @Test
    void syncBaseTimestampResetsMonotonicWireHighWaterMark() {
        TaczWeaponReady.onSyncBaseTimestamp(1_000L * MS);
        assertEquals(60_000L, TaczWeaponReady.monotonicWireTimestamp(61_000L * MS, 0L));

        // Mid-session ServerMessageSyncBaseTimestamp (or Velocity switch): offset restarts near 0.
        TaczWeaponReady.onSyncBaseTimestamp(61_500L * MS);
        assertEquals(
                100L,
                TaczWeaponReady.monotonicWireTimestamp(61_600L * MS, 0L),
                "resync must reset lastWireTimestampMs so offset does not stay stuck at 60_001");
    }

    @Test
    void sequenceWraparoundPastIntMaxDoesNotLockClient() throws Exception {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            var nextSeqField = TaczWeaponReady.class.getDeclaredField("nextSeq");
            nextSeqField.setAccessible(true);
            nextSeqField.setInt(null, Integer.MAX_VALUE - 1);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 100L * MS);
            assertEquals(Integer.MAX_VALUE, TaczWeaponReady.activeGunSeq());
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            Integer.MAX_VALUE,
                            0,
                            30,
                            flags(true, false, true, false, false, true, false)),
                    150L * MS);

            int seq1 =
                    TaczWeaponReady.tryCommitScheduledShot(
                            200L * MS, Integer.MAX_VALUE, 63L, 1, false);
            int seq2 =
                    TaczWeaponReady.tryCommitScheduledShot(
                            265L * MS, Integer.MAX_VALUE, 63L, 1, false);
            assertEquals(1, seq1);
            assertEquals(2, seq2);

            // Wraparound must NOT lock preFireGate in IS_DRAWING or drop ack for wrapped seq=1.
            assertNull(TaczWeaponReady.preFireGate(330L * MS, false, false, true));
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq1, 63, 29, flags(true, false, true, false, false, true, false)),
                    350L * MS);
            assertEquals(1, TaczWeaponReady.inFlightCount());
        }
    }

    @Test
    void unsolicitedTickPushDoesNotStretchBurstCadenceByRtt() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:ro635v3@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 30, flags(true, false, true, false, false, true, false)),
                    150L * MS);

            // Commit 3-round burst (300 ms min_interval) at t=200 ms.
            int seq = TaczWeaponReady.tryCommitScheduledShot(200L * MS, 1, 300L, 3, false);
            assertEquals(2, seq);

            // Shot ack lands at 350 ms (150 ms RTT).
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq, 300, 27, flags(true, false, true, false, false, true, false)),
                    350L * MS);

            // Unsolicited tick push for burst round 2 lands at 400 ms with 250 ms left.
            int pushFlags = flags(true, false, true, false, false, true, false) | (1 << 7);
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(seq, 250, 28, pushFlags), 400L * MS);

            // At 505 ms (305 ms after commit): burst cadence MUST be ready, not pushed to 652 ms!
            assertEquals(0L, TaczWeaponReady.remainingCadenceMs(505L * MS));
            assertNull(TaczWeaponReady.preFireGate(505L * MS, false, false, true));
        }
    }

    @Test
    void stalledDrawResendDoesNotUnlockPrematurelyIntoServerDraw() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 900L, 0L);
            TaczWeaponReady.maybeResend(1_950L * MS);

            // Server received draw at t=2_000 ms, replies 900 ms draw remaining at recv=2_075 ms.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 900, 30, flags(true, false, true, false, false, true, false)),
                    2_075L * MS);

            // Must NOT anchor to stale activeGunSentNs=0 (0+900=900 ms) and unlock early!
            assertNotNull(TaczWeaponReady.preFireGate(2_100L * MS, false, false, true));
            assertTrue(
                    TaczWeaponReady.remainingCadenceMs(2_100L * MS) >= 500L,
                    "stalled draw ack must keep remaining server draw delay instead of unlocking");
        }
    }

    @Test
    void earlyExecutorWakeupByTwoMsDoesNotSwallowScheduledShot() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 30, flags(true, false, true, false, false, true, false)),
                    50L * MS);

            TaczWeaponReady.onSyncBaseTimestamp(0L);
            int seq1 = TaczWeaponReady.tryCommitScheduledShot(1_000L * MS, 1, 63L, 1, false);
            assertEquals(2, seq1);
            assertEquals(1_000L, TaczWeaponReady.monotonicWireTimestamp(1_000L * MS, -1L));
            // Next ready is 1_063 ms; executor wakes 3 ms early at 1_060 ms -> must NOT abort.
            int seq2 = TaczWeaponReady.tryCommitScheduledShot(1_060L * MS, 1, 63L, 1, false);
            assertEquals(3, seq2);
            // The server checks cadence on stamps with 1 ms tolerance: stamp the scheduled slot.
            assertEquals(1_063L, TaczWeaponReady.monotonicWireTimestamp(1_060L * MS, -1L));
            // Genuinely early (25+ ms before 1_126 ms) must still abort.
            assertEquals(-1, TaczWeaponReady.tryCommitScheduledShot(1_090L * MS, 1, 63L, 1, false));
        }
    }

    @Test
    void repeatedDrawAckDoesNotShortenScheduleWhileShotInFlight() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, true, false, false, true, false)),
                    50L * MS);

            int seq2 = TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 500L, 1, false);
            assertEquals(2, seq2);
            // Duplicate ack for activeGunSeq=1 with delay=0 while seq=2 is in flight.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, true, false, false, true, false)),
                    150L * MS);
            assertTrue(
                    TaczWeaponReady.remainingCadenceMs(150L * MS) >= 400L,
                    "duplicate activeGunSeq ack must not shorten schedule while shot is in flight");
        }
    }

    @Test
    void acceptedAckWithServerProcessingDelayDoesNotFireEarly() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, true, false, false, true, false)),
                    20L * MS);

            // Shot sent at t=100 ms (500 ms interval), server Netty receives at 110 ms,
            // tick processes late at 220 ms (remaining=390 ms), client receives ack at 230 ms.
            int seq2 = TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 500L, 1, false);
            assertEquals(2, seq2);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq2, 390, 3, flags(true, false, true, false, false, true, false)),
                    230L * MS);
            // At t=500 ms, server still has ~100 ms left -> must NOT schedule at 100+390=490 ms.
            assertTrue(TaczWeaponReady.remainingCadenceMs(500L * MS) >= 90L);
            assertEquals(
                    ShootResult.COOL_DOWN,
                    TaczWeaponReady.preFireGate(500L * MS, false, false, true));
        }
    }

    @Test
    void boltDeferralBlocksDuringShootCadenceAndClearsOnceReady() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, true, false, false, true, true)),
                    50L * MS);
            int seq1 = TaczWeaponReady.tryCommitScheduledShot(1_000L * MS, 1, 500L, 1, true);
            assertTrue(seq1 > 0);
            assertTrue(TaczWeaponReady.shouldDeferBolt(1_250L * MS));
            assertTrue(TaczWeaponReady.shouldDeferBolt(1_490L * MS));
            assertFalse(TaczWeaponReady.shouldDeferBolt(1_505L * MS));

            // Starting bolt blocks shots as IS_BOLTING until server confirms completion.
            TaczWeaponReady.onBoltStarted(1_505L * MS);
            assertTrue(TaczWeaponReady.isLocalBolting());
            assertEquals(
                    ShootResult.IS_BOLTING,
                    TaczWeaponReady.preFireGate(1_600L * MS, false, false, true));
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq1, 0, 3, flags(true, false, true, false, false, true, true)),
                    2_600L * MS);
            assertFalse(TaczWeaponReady.isLocalBolting());
            assertNull(TaczWeaponReady.preFireGate(2_600L * MS, false, false, true));
        }
    }

    @Test
    void overlappingScheduledShotPlansBindPerTaskWithoutClobbering() {
        var planA =
                new TaczWeaponReady.ScheduledShotPlan(
                        1, 200L, 3, 3, false, new java.util.concurrent.atomic.AtomicBoolean(false));
        var planB =
                new TaczWeaponReady.ScheduledShotPlan(
                        2, 100L, 1, 1, true, new java.util.concurrent.atomic.AtomicBoolean(false));
        TaczWeaponReady.enqueueScheduledShotPlan(planA);
        TaczWeaponReady.enqueueScheduledShotPlan(planB);
        var tokenA = new java.util.concurrent.atomic.AtomicInteger(0);
        var tokenB = new java.util.concurrent.atomic.AtomicInteger(0);
        assertEquals(planA, TaczWeaponReady.bindScheduledShotPlan(tokenA));
        assertEquals(planB, TaczWeaponReady.bindScheduledShotPlan(tokenB));
        assertEquals(planA, TaczWeaponReady.activeScheduledShotPlan(tokenA));
        assertEquals(planB, TaczWeaponReady.activeScheduledShotPlan(tokenB));
        TaczWeaponReady.clearScheduledShotPlan(tokenA);
        assertNull(TaczWeaponReady.activeScheduledShotPlan(tokenA));
        assertEquals(planB, TaczWeaponReady.activeScheduledShotPlan(tokenB));
    }

    @Test
    void loginZeroDelayAckClearsInitialDrawScheduleImmediately() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.observeGunKey("tacz:hk416d@0", 900L, 0L);
            assertEquals(
                    ShootResult.IS_DRAWING,
                    TaczWeaponReady.preFireGate(50L * MS, false, false, true));

            // Server confirms already-drawn gun (readyDelayMs=0) -> unlocks immediately at 60 ms.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 30, flags(true, false, true, false, false, true, false)),
                    60L * MS);
            assertFalse(TaczWeaponReady.isDrawing(60L * MS));
            assertNull(TaczWeaponReady.preFireGate(60L * MS, false, false, true));
        }
    }

    @Test
    void noSnapshotDrawAckPreservesLocalDrawAndAllowsResend() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 900L, 100L * MS);
            // Server slot did not hold the gun yet -> replies readyDelayMs=0 + FLAG_NO_SNAPSHOT.
            int noSnapFlags =
                    WeaponReadyS2CPacket.FLAG_ACCEPTED | WeaponReadyS2CPacket.FLAG_NO_SNAPSHOT;
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, -1, noSnapFlags), 150L * MS);

            // Must keep local 900 ms draw protection instead of collapsing drawReadyAtNs to 150 ms.
            assertTrue(
                    TaczWeaponReady.isDrawing(200L * MS),
                    "FLAG_NO_SNAPSHOT ack must not collapse local drawReadyAtNs");
            assertEquals(
                    ShootResult.IS_DRAWING,
                    TaczWeaponReady.preFireGate(200L * MS, false, false, true));
            assertTrue(
                    TaczWeaponReady.isWaitingForInitialReady(),
                    "FLAG_NO_SNAPSHOT ack must leave initial draw unacked so maybeResend retries");

            // Past draw + RESEND_AFTER_NS (2_000 ms), maybeResend must send a retry request.
            TaczWeaponReady.maybeResend(2_100L * MS);
            network.verify(() -> ClientPlayNetworking.send(any()), times(2));

            // Real snapshot ack later reconciles and clears waiting state.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 30, flags(true, false, true, false, false, true, false)),
                    2_150L * MS);
            assertFalse(TaczWeaponReady.isWaitingForInitialReady());
            assertTrue(TaczWeaponReady.hasServerState());
        }
    }

    @Test
    void serverBoltingStopWithoutChamberingClearsLocalBolting() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, false, true, true, true, true)),
                    100L * MS);
            assertTrue(TaczWeaponReady.isLocalBolting());
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, false, false, true, true, true)),
                    200L * MS);
            assertFalse(
                    TaczWeaponReady.isLocalBolting(),
                    "serverBolting true->false transition must clear localBolting");
            assertEquals(
                    ShootResult.NEED_BOLT,
                    TaczWeaponReady.preFireGate(200L * MS, false, false, true));
        }
    }

    @Test
    void observeHeldGunRecoversDroppedBoltWhenHolderNotBolting() {
        try (var network = mockStatic(ClientPlayNetworking.class);
                var igunStatic = mockStatic(IGun.class);
                var opStatic = mockStatic(IClientPlayerGunOperator.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            LocalPlayer player = mock(LocalPlayer.class);
            IClientPlayerGunOperator op = mock(IClientPlayerGunOperator.class);
            Inventory inventory = mock(Inventory.class);
            inventory.selected = 0;
            ItemStack hand = mock(ItemStack.class);
            IGun gun = mock(IGun.class);
            LocalPlayerDataHolder holder = new LocalPlayerDataHolder(player);
            holder.isBolting = false;
            holder.clientStateLock = false;
            when(player.isDeadOrDying()).thenReturn(false);
            when(player.getMainHandItem()).thenReturn(hand);
            when(player.getInventory()).thenReturn(inventory);
            opStatic.when(() -> IClientPlayerGunOperator.fromLocalPlayer(player)).thenReturn(op);
            when(op.getDataHolder()).thenReturn(holder);
            igunStatic.when(() -> IGun.getIGunOrNull(hand)).thenReturn(gun);
            when(gun.getGunId(hand))
                    .thenReturn(ResourceLocation.fromNamespaceAndPath("tacz", "m700"));

            TaczWeaponReady.syncLife(player, true);
            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, false, false, true, true, true)),
                    100L * MS);
            TaczWeaponReady.onBoltStarted(200L * MS);
            assertTrue(TaczWeaponReady.isLocalBolting());

            TaczWeaponReady.observeHeldGun(player, 800L * MS);
            assertFalse(
                    TaczWeaponReady.isLocalBolting(),
                    "observeHeldGun must recover dropped localBolting even when holder.isBolting is"
                            + " false");
            assertEquals(
                    ShootResult.NEED_BOLT,
                    TaczWeaponReady.preFireGate(800L * MS, false, false, true));
        }
    }

    @Test
    void acceptedAckAfterUplinkStallDoesNotDelayNextShot() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, true, false, false, true, false)),
                    20L * MS);

            // Shot 1 committed at 100 ms (500 ms interval -> local nextReadyAtNs = 600 ms).
            int seq2 = TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 500L, 1, false);
            assertEquals(2, seq2);

            // 300 ms uplink stall: the server saw the shot late and reports 500 ms on its arrival
            // clock. It checks cadence on the shot stamps (T-537), so the client keeps its own
            // schedule instead of waiting until 892 ms.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq2, 500, 3, flags(true, false, true, false, false, true, false)),
                    410L * MS);

            assertEquals(
                    ShootResult.COOL_DOWN,
                    TaczWeaponReady.preFireGate(540L * MS, false, false, true));
            assertNull(
                    TaczWeaponReady.preFireGate(600L * MS, false, false, true),
                    "an accepted ack must not push held fire past the weapon interval");
        }
    }

    @Test
    void weaponSwitchClearsPendingShotPlansAndPreventsCrossGunMisbinding() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            int seq1 = TaczWeaponReady.activeGunSeq();
            var planA =
                    new TaczWeaponReady.ScheduledShotPlan(
                            seq1, 63L, 1, 1, false, new AtomicBoolean(false));
            TaczWeaponReady.enqueueScheduledShotPlan(planA);

            // Player switches weapon before Task A runs -> pending plans from weapon 1 must clear.
            TaczWeaponReady.onDrawToGun("tacz:ak47@1", 0L, 20L * MS);
            int seq2 = TaczWeaponReady.activeGunSeq();
            var planB =
                    new TaczWeaponReady.ScheduledShotPlan(
                            seq2, 96L, 1, 1, false, new AtomicBoolean(false));
            TaczWeaponReady.enqueueScheduledShotPlan(planB);

            var tokenB = new AtomicInteger(0);
            var tokenA = new AtomicInteger(0);
            assertEquals(
                    planB,
                    TaczWeaponReady.bindScheduledShotPlan(tokenB),
                    "new weapon task must bind its own plan instead of stale pre-switch plan");
            assertNull(
                    TaczWeaponReady.bindScheduledShotPlan(tokenA),
                    "stale pre-switch task must not steal new weapon plan");
        }
    }

    @Test
    void sameSlotSameGunReplacementClearsStaleAmmoImmediately() {
        try (var network = mockStatic(ClientPlayNetworking.class);
                var igunStatic = mockStatic(IGun.class);
                var opStatic = mockStatic(IClientPlayerGunOperator.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            LocalPlayer player = mock(LocalPlayer.class);
            IClientPlayerGunOperator op = mock(IClientPlayerGunOperator.class);
            Inventory inventory = mock(Inventory.class);
            inventory.selected = 0;
            ItemStack emptyStack = mock(ItemStack.class);
            ItemStack fullStack = mock(ItemStack.class);
            IGun gun = mock(IGun.class);
            LocalPlayerDataHolder holder = new LocalPlayerDataHolder(player);
            ResourceLocation gunId = ResourceLocation.fromNamespaceAndPath("tacz", "hk416d");
            when(player.isDeadOrDying()).thenReturn(false);
            when(player.getInventory()).thenReturn(inventory);
            when(player.getMainHandItem()).thenReturn(emptyStack);
            opStatic.when(() -> IClientPlayerGunOperator.fromLocalPlayer(player)).thenReturn(op);
            when(op.getDataHolder()).thenReturn(holder);
            igunStatic.when(() -> IGun.getIGunOrNull(emptyStack)).thenReturn(gun);
            igunStatic.when(() -> IGun.getIGunOrNull(fullStack)).thenReturn(gun);
            when(gun.getGunId(emptyStack)).thenReturn(gunId);
            when(gun.getGunId(fullStack)).thenReturn(gunId);
            when(gun.getCurrentAmmoCount(emptyStack)).thenReturn(0);
            when(gun.hasBulletInBarrel(emptyStack)).thenReturn(false);
            when(gun.getCurrentAmmoCount(fullStack)).thenReturn(30);
            when(gun.hasBulletInBarrel(fullStack)).thenReturn(true);

            TaczWeaponReady.observeHeldGun(player, 0L);
            int seqBefore = TaczWeaponReady.activeGunSeq();
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seqBefore, 0, 0, flags(true, false, false, false, false, false, false)),
                    50L * MS);
            assertEquals(
                    ShootResult.NO_AMMO,
                    TaczWeaponReady.preFireGate(100L * MS, false, false, true));

            // Server replaces slot 0 in place with a fresh full stack of the exact same gunId.
            when(player.getMainHandItem()).thenReturn(fullStack);
            TaczWeaponReady.observeHeldGun(player, 200L * MS);

            assertNull(
                    TaczWeaponReady.preFireGate(200L * MS, false, false, true),
                    "same-slot same-gun replacement must allow shooting immediately without 1-RTT"
                            + " NO_AMMO wait (R2 #8 / R1 #14)");
            assertFalse(
                    TaczWeaponReady.isDrawing(200L * MS),
                    "same-slot replacement must not impose a fresh draw wait");
            assertTrue(
                    TaczWeaponReady.activeGunSeq() > seqBefore,
                    "same-slot replacement must mint a fresh seq so pre-swap acks are ignored");
        }
    }

    @Test
    void highRttDrawAckCompensatesFullRttMinusTickMargin() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            // Seed steady-state 300 ms RTT.
            TaczWeaponReady.onDrawToGun("tacz:ak47@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 30, flags(true, false, true, false, false, true, false)),
                    300L * MS);

            // Switch to HK416D (900 ms draw) at t=1_000 ms. Server starts draw at 1_150 ms
            // (readyDelayMs=900), ack lands at 1_300 ms (300 ms RTT). With 90 ms TPS-12 tick
            // margin, client unlocks at 1_300 + 900 - 210 + 2 = 1_992 ms (60 ms faster than
            // half-RTT 2_052 ms, while staying safe across TPS-12 tick waits).
            TaczWeaponReady.onDrawToGun("tacz:hk416d@1", 900L, 1_000L * MS);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            2, 900, 30, flags(true, false, true, false, false, true, false)),
                    1_300L * MS);

            assertFalse(
                    TaczWeaponReady.isDrawing(2_000L * MS),
                    "at 300 ms RTT draw ack must compensate past RTT/2 (2_052 ms)");
            assertNull(TaczWeaponReady.preFireGate(2_000L * MS, false, false, true));
        }
    }

    @Test
    void reloadQueuedDuringDrawFiresOnceAtLocalDrawEndAndNeverGhostsPast250ms() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 900L, 1_000L * MS);
            // At +100 ms and +300 ms (past TaCZ's 250 ms lock timeout at RTT 300 ms): draw is
            // still active so R queues instead of sending a ghost reload to the server.
            assertTrue(TaczWeaponReady.shouldQueueReload(1_100L * MS));
            assertTrue(TaczWeaponReady.isReloadBlockedByStateLock(1_300L * MS, false));
            TaczWeaponReady.queuePendingReload(1_100L * MS);
            assertTrue(TaczWeaponReady.hasPendingReload());
            assertFalse(TaczWeaponReady.pollPendingReload(1_300L * MS));
            assertFalse(TaczWeaponReady.pollPendingReload(1_850L * MS));

            // At local draw end (1_900 ms): queued reload polls true exactly once.
            assertTrue(TaczWeaponReady.pollPendingReload(1_900L * MS));
            assertFalse(TaczWeaponReady.pollPendingReload(1_950L * MS));

            // Switching weapon drops an unconsumed queued reload so the new gun never reloads.
            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 900L, 3_000L * MS);
            TaczWeaponReady.queuePendingReload(3_100L * MS);
            TaczWeaponReady.onDrawToGun("tacz:ak47@1", 900L, 3_200L * MS);
            assertFalse(TaczWeaponReady.hasPendingReload());
            assertFalse(TaczWeaponReady.pollPendingReload(4_500L * MS));
        }
    }

    @Test
    void sprintUnlocksImmediatelyAtLocalReloadEndAcrossStallAndEarlyOnServerCompletion() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 15, flags(true, false, true, false, false, true, false)),
                    50L * MS);

            // Start 2_000 ms tactical reload at t=100 ms: sprint locks immediately before S2C sync!
            TaczWeaponReady.onReloadStarted(100L * MS, 2_000L, false, 0L);
            assertTrue(TaczWeaponReady.isLocalReloading(150L * MS));
            assertTrue(
                    TaczWeaponReady.isReloadingForSprint(150L * MS, false),
                    "sprint must lock immediately on reload start even before synReloadState"
                            + " arrives");
            assertEquals(
                    ShootResult.IS_RELOADING,
                    TaczWeaponReady.preFireGate(150L * MS, false, false, true));

            // 2 s stall overlaps reload end: synReloading stays frozen true at t=2_150 ms.
            // Sprint and firing must unlock immediately at 2_100 ms instead of locking for 2 s!
            assertFalse(TaczWeaponReady.isLocalReloading(2_150L * MS));
            assertFalse(
                    TaczWeaponReady.isReloadingForSprint(2_150L * MS, true),
                    "stale synReloading during a 2 s stall must not lock sprint past local reload");
            assertNull(TaczWeaponReady.preFireGate(2_150L * MS, false, false, true));
            assertSame(
                    TaczWeaponReady.NOT_RELOADING_STATE,
                    TaczWeaponReady.localReloadStateOrFallback(2_150L * MS, null));

            // Early server completion: server pushes FLAG_RELOADING true -> false early.
            TaczWeaponReady.onReloadStarted(5_000L * MS, 3_000L, false, 0L);
            int reloadFlags =
                    flags(false, false, false, false, false, true, false)
                            | WeaponReadyS2CPacket.FLAG_STATE_SYNC
                            | WeaponReadyS2CPacket.FLAG_RELOADING;
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, 15, reloadFlags), 5_200L * MS);
            assertTrue(TaczWeaponReady.isReloadingForSprint(5_300L * MS, true));

            int doneFlags =
                    flags(true, false, true, false, false, true, false)
                            | WeaponReadyS2CPacket.FLAG_STATE_SYNC;
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, 30, doneFlags), 6_000L * MS);
            assertFalse(
                    TaczWeaponReady.isLocalReloading(6_000L * MS),
                    "server FLAG_RELOADING true->false must unlock local reload immediately");
            assertFalse(TaczWeaponReady.isReloadingForSprint(6_000L * MS, true));
        }
    }

    @Test
    void interruptibleCancelShortensLockWhileMagazineCancelDoesNotAndExhaustedExtendsOncePerTick() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            // Magazine gun: cancelReload must NOT shorten local reload duration.
            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            TaczWeaponReady.onReloadStarted(100L * MS, 2_000L, false, 0L);
            TaczWeaponReady.onLocalReloadCancelled(500L * MS);
            assertTrue(TaczWeaponReady.isLocalReloading(1_500L * MS));

            // ParCool exhausted adds 50/3 ms at most once per client tick.
            TaczWeaponReady.tickExhaustedReload(1_500L * MS, 10L, true);
            TaczWeaponReady.tickExhaustedReload(1_510L * MS, 10L, true);
            assertTrue(TaczWeaponReady.isLocalReloading(2_110L * MS));
            assertFalse(TaczWeaponReady.isLocalReloading(2_120L * MS));

            // Shell-by-shell gun: cancelReload shortens remaining lock to endingMs (520 ms).
            TaczWeaponReady.onDrawToGun("tacz:benelli_super@1", 0L, 3_000L * MS);
            TaczWeaponReady.onReloadStarted(3_100L * MS, 5_500L, true, 520L);
            TaczWeaponReady.onLocalReloadCancelled(3_600L * MS);
            assertTrue(TaczWeaponReady.isLocalReloading(4_000L * MS));
            assertFalse(TaczWeaponReady.isLocalReloading(4_150L * MS));
        }
    }

    @Test
    void droppedBoltRecoversEvenWhenLocalPlayerDataHolderTickSetsClientStateLock() {
        try (var network = mockStatic(ClientPlayNetworking.class);
                var igunStatic = mockStatic(IGun.class);
                var opStatic = mockStatic(IClientPlayerGunOperator.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            LocalPlayer player = mock(LocalPlayer.class);
            IClientPlayerGunOperator op = mock(IClientPlayerGunOperator.class);
            Inventory inventory = mock(Inventory.class);
            inventory.selected = 0;
            ItemStack hand = mock(ItemStack.class);
            IGun gun = mock(IGun.class);
            LocalPlayerDataHolder holder = new LocalPlayerDataHolder(player);
            holder.isBolting = true;
            when(player.isDeadOrDying()).thenReturn(false);
            when(player.getMainHandItem()).thenReturn(hand);
            when(player.getInventory()).thenReturn(inventory);
            opStatic.when(() -> IClientPlayerGunOperator.fromLocalPlayer(player)).thenReturn(op);
            when(op.getDataHolder()).thenReturn(holder);
            igunStatic.when(() -> IGun.getIGunOrNull(hand)).thenReturn(gun);
            when(gun.getGunId(hand))
                    .thenReturn(ResourceLocation.fromNamespaceAndPath("tacz", "m700"));

            TaczWeaponReady.syncLife(player, true);
            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 4, flags(true, false, false, false, true, true, true)),
                    100L * MS);
            TaczWeaponReady.onBoltStarted(200L * MS);
            // LocalPlayerDataHolderMixin.tickStateLock() sets clientStateLock = isStateLocked(...),
            // which is true while localBolting is true.
            holder.clientStateLock = TaczWeaponReady.isStateLocked(800L * MS, false);
            assertTrue(holder.clientStateLock);

            TaczWeaponReady.observeHeldGun(player, 800L * MS);
            assertFalse(
                    TaczWeaponReady.isLocalBolting(),
                    "localBolting must not deadlock its own dropped-bolt recovery via"
                            + " clientStateLock");
            assertFalse(holder.isBolting, "holder.isBolting must clear on dropped-bolt recovery");
            assertFalse(TaczWeaponReady.isStateLocked(800L * MS, false));
            assertEquals(
                    ShootResult.NEED_BOLT,
                    TaczWeaponReady.preFireGate(800L * MS, false, false, true));
        }
    }

    @Test
    void repeatedReloadWhileServerReloadingStillTrueDoesNotCollapseSecondReloadTimer() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 15, flags(true, false, true, false, false, true, false)),
                    200L * MS);

            // Reload #1 starts at 300 ms (2_000 ms), server confirms reloading=true at 550 ms.
            TaczWeaponReady.onReloadStarted(300L * MS, 2_000L, false, 0L);
            int reloadingFlags =
                    flags(false, false, true, false, false, true, false)
                            | WeaponReadyS2CPacket.FLAG_STATE_SYNC
                            | WeaponReadyS2CPacket.FLAG_RELOADING;
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, 15, reloadingFlags), 550L * MS);

            // Reload #1 ends locally at 2_300 ms while delayed FLAG_RELOADING=false is still in
            // flight. Player starts Reload #2 at 2_350 ms (2_500 ms).
            assertFalse(TaczWeaponReady.isLocalReloading(2_350L * MS));
            assertTrue(TaczWeaponReady.serverReloading());
            TaczWeaponReady.onReloadStarted(2_350L * MS, 2_500L, false, 0L);

            // Reload #1's delayed completion lands at 2_420 ms: MUST NOT kill Reload #2's timer!
            int doneFlags =
                    flags(true, false, true, false, false, true, false)
                            | WeaponReadyS2CPacket.FLAG_STATE_SYNC;
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, 30, doneFlags), 2_420L * MS);
            assertTrue(
                    TaczWeaponReady.isLocalReloading(2_450L * MS),
                    "delayed completion from Reload #1 must not prematurely end Reload #2");
            assertTrue(TaczWeaponReady.isReloadingForSprint(2_450L * MS, false));
            assertEquals(
                    ShootResult.IS_RELOADING,
                    TaczWeaponReady.preFireGate(2_450L * MS, false, false, true));

            // Reload #2's own server cycle (false -> true at 2_700 ms, then true -> false at
            // 3_400 ms) still unlocks Reload #2 early.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(1, 0, 29, reloadingFlags), 2_700L * MS);
            assertTrue(TaczWeaponReady.isLocalReloading(2_800L * MS));
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, 30, doneFlags), 3_400L * MS);
            assertFalse(
                    TaczWeaponReady.isLocalReloading(3_400L * MS),
                    "Reload #2's own server completion must still unlock early");
        }
    }

    @Test
    void sameSlotSameGunReplacementPreservesActiveDrawCadenceAndPendingReload() {
        try (var network = mockStatic(ClientPlayNetworking.class);
                var igunStatic = mockStatic(IGun.class);
                var opStatic = mockStatic(IClientPlayerGunOperator.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            LocalPlayer player = mock(LocalPlayer.class);
            IClientPlayerGunOperator op = mock(IClientPlayerGunOperator.class);
            Inventory inventory = mock(Inventory.class);
            inventory.selected = 0;
            ItemStack stackA = mock(ItemStack.class);
            ItemStack stackB = mock(ItemStack.class);
            IGun gun = mock(IGun.class);
            LocalPlayerDataHolder holder = new LocalPlayerDataHolder(player);
            ResourceLocation gunId = ResourceLocation.fromNamespaceAndPath("tacz", "m700");
            when(player.isDeadOrDying()).thenReturn(false);
            when(player.getInventory()).thenReturn(inventory);
            when(player.getMainHandItem()).thenReturn(stackA);
            opStatic.when(() -> IClientPlayerGunOperator.fromLocalPlayer(player)).thenReturn(op);
            when(op.getDataHolder()).thenReturn(holder);
            igunStatic.when(() -> IGun.getIGunOrNull(stackA)).thenReturn(gun);
            igunStatic.when(() -> IGun.getIGunOrNull(stackB)).thenReturn(gun);
            when(gun.getGunId(stackA)).thenReturn(gunId);
            when(gun.getGunId(stackB)).thenReturn(gunId);
            when(gun.getCurrentAmmoCount(stackA)).thenReturn(4);
            when(gun.hasBulletInBarrel(stackA)).thenReturn(true);
            when(gun.getCurrentAmmoCount(stackB)).thenReturn(0);
            when(gun.hasBulletInBarrel(stackB)).thenReturn(false);

            // Part 1: slow-RPM cooldown active when gun is unloaded / swapped in place.
            TaczWeaponReady.observeHeldGun(player, 0L);
            int seq1 = TaczWeaponReady.activeGunSeq();
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seq1, 0, 4, flags(true, false, true, false, false, true, false)),
                    50L * MS);
            int shotSeq = TaczWeaponReady.tryCommitScheduledShot(100L * MS, seq1, 500L, 1, false);
            assertTrue(shotSeq > 0);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            shotSeq, 450, 3, flags(true, false, true, false, false, true, false)),
                    150L * MS);
            assertEquals(0, TaczWeaponReady.inFlightCount());
            assertTrue(TaczWeaponReady.remainingCadenceMs(200L * MS) >= 350L);

            when(player.getMainHandItem()).thenReturn(stackB);
            TaczWeaponReady.observeHeldGun(player, 200L * MS);
            assertTrue(
                    TaczWeaponReady.remainingCadenceMs(200L * MS) >= 350L,
                    "same-slot replacement must preserve active shoot cadence");
            assertEquals(
                    ShootResult.COOL_DOWN,
                    TaczWeaponReady.preFireGate(200L * MS, false, false, true));

            // Part 2: active draw + pendingReload survive direct onSameSlotGunReplaced.
            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 900L, 2_000L * MS);
            TaczWeaponReady.queuePendingReload(2_100L * MS);
            TaczWeaponReady.onSameSlotGunReplaced("tacz:hk416d@0", 2_200L * MS);
            assertTrue(
                    TaczWeaponReady.isDrawing(2_300L * MS),
                    "same-slot replacement must preserve active draw schedule");
            assertTrue(
                    TaczWeaponReady.hasPendingReload(),
                    "same-slot replacement must preserve queued reload");
            assertTrue(
                    TaczWeaponReady.pollPendingReload(2_950L * MS),
                    "queued reload must still fire once preserved draw ends");
        }
    }

    @Test
    void predictedMagAmmoDoesNotDecrementManualActionChamberShot() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 5, flags(true, false, true, false, false, true, true)),
                    50L * MS);
            assertTrue(TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 500L, 1, true) > 0);
            assertEquals(
                    5,
                    TaczWeaponReady.predictedMagAmmo(true, 5),
                    "manual-action chamber shot must not decrement magazine count before bolt");
        }
    }

    @Test
    void isReloadingRejectionExtendsLocalReloadTimer() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 15, flags(true, false, true, false, false, true, false)),
                    50L * MS);
            TaczWeaponReady.onReloadStarted(100L * MS, 1_000L, false, 0L);
            assertFalse(TaczWeaponReady.isLocalReloading(1_150L * MS));

            // Local estimate ended early; server rejects shot with IS_RELOADING + 800 ms left.
            int rejReloadFlags =
                    flags(false, true, false, false, false, true, false)
                            | WeaponReadyS2CPacket.FLAG_RELOADING;
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(1, 800, 15, rejReloadFlags), 1_200L * MS);
            assertTrue(
                    TaczWeaponReady.isLocalReloading(1_400L * MS),
                    "IS_RELOADING rejection must extend local reload lock to avoid ghost reloads");
            assertTrue(TaczWeaponReady.isReloadingForSprint(1_400L * MS, false));
        }
    }

    @Test
    void coldTps12DrawAckDoesNotFireBeforeServerDrawEnds() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            // Fresh login (no prior RTT samples): one-way L=108 ms + TPS-12 tick wait W=84 ms
            // -> measured RTT = 300 ms. Server starts 900 ms draw at 1_192 ms (ends 2_092 ms).
            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 900L, 1_000L * MS);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 900, 30, flags(true, false, true, false, false, true, false)),
                    1_300L * MS);

            // Firing at 1_980 ms arrives at server Netty at 2_088 ms (< 2_092 ms draw end!): must
            // stay blocked as IS_DRAWING.
            assertTrue(
                    TaczWeaponReady.isDrawing(1_980L * MS),
                    "cold TPS-12 draw ack must not fire before server draw completes");
        }
    }

    @Test
    void sameSlotSwapDuringLocalReloadIsReevaluatedOnceReloadEnds() {
        try (var network = mockStatic(ClientPlayNetworking.class);
                var igunStatic = mockStatic(IGun.class);
                var opStatic = mockStatic(IClientPlayerGunOperator.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            LocalPlayer player = mock(LocalPlayer.class);
            IClientPlayerGunOperator op = mock(IClientPlayerGunOperator.class);
            Inventory inventory = mock(Inventory.class);
            inventory.selected = 0;
            ItemStack emptyStack = mock(ItemStack.class);
            ItemStack fullStack = mock(ItemStack.class);
            IGun gun = mock(IGun.class);
            LocalPlayerDataHolder holder = new LocalPlayerDataHolder(player);
            ResourceLocation gunId = ResourceLocation.fromNamespaceAndPath("tacz", "hk416d");
            when(player.isDeadOrDying()).thenReturn(false);
            when(player.getInventory()).thenReturn(inventory);
            when(player.getMainHandItem()).thenReturn(emptyStack);
            opStatic.when(() -> IClientPlayerGunOperator.fromLocalPlayer(player)).thenReturn(op);
            when(op.getDataHolder()).thenReturn(holder);
            igunStatic.when(() -> IGun.getIGunOrNull(emptyStack)).thenReturn(gun);
            igunStatic.when(() -> IGun.getIGunOrNull(fullStack)).thenReturn(gun);
            when(gun.getGunId(emptyStack)).thenReturn(gunId);
            when(gun.getGunId(fullStack)).thenReturn(gunId);
            when(gun.getCurrentAmmoCount(emptyStack)).thenReturn(0);
            when(gun.hasBulletInBarrel(emptyStack)).thenReturn(false);
            when(gun.getCurrentAmmoCount(fullStack)).thenReturn(30);
            when(gun.hasBulletInBarrel(fullStack)).thenReturn(true);

            TaczWeaponReady.observeHeldGun(player, 0L);
            int seqBefore = TaczWeaponReady.activeGunSeq();
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            seqBefore, 0, 0, flags(true, false, false, false, false, false, false)),
                    50L * MS);
            TaczWeaponReady.onReloadStarted(100L * MS, 400L, false, 0L);

            // Replacement lands while local reload is still active (guarded).
            when(player.getMainHandItem()).thenReturn(fullStack);
            TaczWeaponReady.observeHeldGun(player, 200L * MS);

            // Once local reload finishes at 600 ms, the pending replacement must still be detected!
            TaczWeaponReady.observeHeldGun(player, 600L * MS);
            assertNull(
                    TaczWeaponReady.preFireGate(600L * MS, false, false, true),
                    "guarded same-slot swap must be re-evaluated after local reload ends");
        }
    }

    @Test
    void pollPendingReloadDefersWhileSynMeleeActiveAndFiresOnceClear() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 500L, 1_000L * MS);
            TaczWeaponReady.queuePendingReload(1_100L * MS);
            assertTrue(TaczWeaponReady.hasPendingReload());

            // Draw ended at 1_500 ms, but melee cooldown is still active: must retain queue!
            assertFalse(TaczWeaponReady.pollPendingReload(1_600L * MS, true));
            assertTrue(
                    TaczWeaponReady.hasPendingReload(),
                    "synMelee must defer pending reload without dropping it");

            // Once melee cooldown ends, queued reload fires once.
            assertTrue(TaczWeaponReady.pollPendingReload(1_750L * MS, false));
            assertFalse(TaczWeaponReady.hasPendingReload());
        }
    }

    @Test
    void closedBoltLastRoundInStallReportsEmptyChamber() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            // 1 round left in mag + 1 in chamber (total 2).
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 1, flags(true, false, true, false, false, true, false)),
                    50L * MS);
            assertFalse(TaczWeaponReady.hasPredictedEmptyChamber());

            // Shoot 1 round in stall -> 1 round still left in chamber (not empty).
            assertTrue(TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 63L, 1, false) > 0);
            assertFalse(TaczWeaponReady.hasPredictedEmptyChamber());

            // Shoot final round in stall -> predicted available ammo == 0 -> empty chamber!
            assertTrue(TaczWeaponReady.tryCommitScheduledShot(200L * MS, 1, 63L, 1, false) > 0);
            assertTrue(
                    TaczWeaponReady.hasPredictedEmptyChamber(),
                    "closed-bolt gun emptied during stall must detect empty chamber for reload");
        }
    }

    @Test
    void localAimPredictsMonotonicallyWithoutTickOneJumpAndTagsAimReady() {
        TaczWeaponReady.onLocalAimChanged(true, 1_000L * MS);
        assertEquals(
                0.0f,
                TaczWeaponReady.tickLocalAim(true, 0.15f, 1_000L * MS),
                1e-4f,
                "tick at same ns as aim(true) must start at 0 without idle-delta jump");
        assertFalse(TaczWeaponReady.isLocalAimReady(1_050L * MS));

        float mid = TaczWeaponReady.tickLocalAim(true, 0.15f, 1_075L * MS);
        assertEquals(0.5f, mid, 1e-3f);
        assertFalse(TaczWeaponReady.isLocalAimReady(1_100L * MS));

        // At 1_150 ms (150 ms elapsed), client ADS is ready even before the next tick runs!
        assertTrue(TaczWeaponReady.isLocalAimReady(1_150L * MS));
        assertEquals(1.0f, TaczWeaponReady.tickLocalAim(true, 0.15f, 1_150L * MS), 1e-4f);

        // Releasing ADS immediately drops isLocalAimReady and ramps down monotonically.
        TaczWeaponReady.onLocalAimChanged(false, 1_200L * MS);
        assertFalse(TaczWeaponReady.isLocalAimReady(1_200L * MS));
        float down = TaczWeaponReady.tickLocalAim(false, 0.15f, 1_275L * MS);
        assertEquals(0.5f, down, 1e-3f);

        // Shot flags carry HAS_CONTEXT and AIM_READY; reserved bits 0..1 stay 0.
        int readyFlags =
                TaczWeaponReady.buildShotFlags(com.tacz.guns.api.item.gun.FireMode.BURST, true);
        assertTrue(WeaponReadyRequestC2SPacket.hasShotContext(readyFlags));
        assertTrue(WeaponReadyRequestC2SPacket.aimReady(readyFlags));
        assertEquals(0, readyFlags & 0x03);
        int hipFlags =
                TaczWeaponReady.buildShotFlags(com.tacz.guns.api.item.gun.FireMode.SEMI, false);
        assertTrue(WeaponReadyRequestC2SPacket.hasShotContext(hipFlags));
        assertFalse(WeaponReadyRequestC2SPacket.aimReady(hipFlags));
        assertEquals(0, hipFlags & 0x03);
    }

    @Test
    void fireSelectDefersAcrossScheduledShotAndDrawAndSurvivesStalePreSwitchAck() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:spr15hb@0", 500L, 1_000L * MS);
            // Queues during draw and replays once draw ends.
            assertTrue(TaczWeaponReady.shouldQueueFireSelect(1_100L * MS, false));
            TaczWeaponReady.queuePendingFireSelect(1_100L * MS, 2);
            assertTrue(TaczWeaponReady.hasPendingFireSelect());
            assertFalse(TaczWeaponReady.pollPendingFireSelect(1_200L * MS, false));
            assertTrue(TaczWeaponReady.pollPendingFireSelect(1_500L * MS, false));
            assertFalse(TaczWeaponReady.hasPendingFireSelect());

            // Defers while a scheduled shot has not yet sent ClientMessagePlayerShoot.
            var plan =
                    new TaczWeaponReady.ScheduledShotPlan(
                            1,
                            500L,
                            2,
                            2,
                            false,
                            com.tacz.guns.api.item.gun.FireMode.BURST,
                            new AtomicBoolean(false),
                            new AtomicBoolean(false),
                            null);
            TaczWeaponReady.beginScheduledShot(2_000L * MS);
            assertTrue(TaczWeaponReady.shouldQueueFireSelect(2_010L * MS, false));
            TaczWeaponReady.queuePendingFireSelect(2_010L * MS, 2);
            assertFalse(TaczWeaponReady.pollPendingFireSelect(2_015L * MS, false));

            // Releasing the scheduled shot unblocks queued fireSelect even while 500 ms cadence
            // lock is active!
            int shotSeq1 = TaczWeaponReady.tryCommitScheduledShot(2_020L * MS, 1, 500L, 2, false);
            assertEquals(2, shotSeq1);
            TaczWeaponReady.releaseScheduledShot(plan);
            assertTrue(TaczWeaponReady.remainingCadenceMs(2_030L * MS) > 0L);
            assertFalse(TaczWeaponReady.shouldQueueFireSelect(2_030L * MS, false));
            assertTrue(TaczWeaponReady.pollPendingFireSelect(2_030L * MS, false));

            // Record predicted switch BURST -> SEMI at t=2_030 ms (fireModeBaseSeq = 2).
            TaczWeaponReady.onLocalFireSelect(
                    com.tacz.guns.api.item.gun.FireMode.SEMI, 2_030L * MS);
            assertTrue(TaczWeaponReady.isFireModePendingConfirm());
            assertEquals(
                    com.tacz.guns.api.item.gun.FireMode.SEMI, TaczWeaponReady.predictedFireMode());

            // Stale ack from pre-switch shot (seq=2, BURST) must NOT revert predicted SEMI!
            int burstAckFlags =
                    TaczWeaponReadyGate.packFlags(
                            true,
                            false,
                            true,
                            false,
                            false,
                            true,
                            false,
                            false,
                            false,
                            false,
                            TaczWeaponReadyGate.FIRE_MODE_BURST);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(shotSeq1, 400, 18, burstAckFlags), 2_200L * MS);
            assertTrue(
                    TaczWeaponReady.isFireModePendingConfirm(),
                    "pre-switch shot ack must keep predicted fireMode pending");
            assertEquals(
                    com.tacz.guns.api.item.gun.FireMode.SEMI, TaczWeaponReady.predictedFireMode());

            // Server stateSync confirming SEMI clears pending flag.
            int semiSyncFlags =
                    TaczWeaponReadyGate.packFlags(
                            false,
                            false,
                            true,
                            false,
                            false,
                            true,
                            false,
                            true,
                            false,
                            false,
                            TaczWeaponReadyGate.FIRE_MODE_SEMI);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(shotSeq1, 200, 18, semiSyncFlags), 2_350L * MS);
            assertFalse(TaczWeaponReady.isFireModePendingConfirm());
            assertEquals(
                    com.tacz.guns.api.item.gun.FireMode.SEMI, TaczWeaponReady.predictedFireMode());

            // If server rejects a later switch, a post-switch shot ack (seq > baseSeq) reconciles!
            TaczWeaponReady.onLocalFireSelect(
                    com.tacz.guns.api.item.gun.FireMode.BURST, 2_600L * MS);
            int shotSeq2 = TaczWeaponReady.tryCommitScheduledShot(2_650L * MS, 1, 200L, 1, false);
            assertTrue(shotSeq2 > shotSeq1);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(shotSeq2, 200, 17, semiSyncFlags), 2_800L * MS);
            assertFalse(
                    TaczWeaponReady.isFireModePendingConfirm(),
                    "post-switch shot ack (causal barrier) must reconcile rejected mode switch");
            assertEquals(
                    com.tacz.guns.api.item.gun.FireMode.SEMI, TaczWeaponReady.predictedFireMode());
        }
    }

    @Test
    void oldScheduledShotReleaseDoesNotDecrementNewWeaponCounter() {
        var planOld =
                new TaczWeaponReady.ScheduledShotPlan(
                        1, 100L, 1, 1, false, new AtomicBoolean(false));
        TaczWeaponReady.enqueueScheduledShotPlan(planOld);
        var tokenOld = new AtomicInteger(0);
        assertEquals(planOld, TaczWeaponReady.bindScheduledShotPlan(tokenOld));
        TaczWeaponReady.beginScheduledShot(1_000L * MS);
        assertTrue(TaczWeaponReady.hasPendingScheduledShot(1_100L * MS));

        // Weapon switch starts a new generation; old bindings are dropped.
        TaczWeaponReady.onNotHoldingGun();
        assertNull(
                TaczWeaponReady.activeScheduledShotPlan(tokenOld),
                "old binding must be dropped so its late RETURN cannot release the new counter");
        var planNew =
                new TaczWeaponReady.ScheduledShotPlan(
                        2, 100L, 1, 1, false, new AtomicBoolean(false));
        TaczWeaponReady.enqueueScheduledShotPlan(planNew);
        var tokenNew = new AtomicInteger(0);
        assertEquals(planNew, TaczWeaponReady.bindScheduledShotPlan(tokenNew));
        TaczWeaponReady.beginScheduledShot(2_000L * MS);

        // Old RETURN looks up its token, finds nothing (dropped), and releases nothing.
        assertNull(TaczWeaponReady.activeScheduledShotPlan(tokenOld));
        assertTrue(
                TaczWeaponReady.hasPendingScheduledShot(2_100L * MS),
                "dropped old binding must not affect the new pending counter");
        TaczWeaponReady.releaseScheduledShot(planNew);
        assertFalse(TaczWeaponReady.hasPendingScheduledShot(2_200L * MS));
    }

    @Test
    void ttlExpiryRestoresLastServerFireMode() {
        try (var network = mockStatic(ClientPlayNetworking.class);
                var igunStatic = mockStatic(IGun.class);
                var props =
                        mockStatic(
                                com.tacz.guns.resource.modifier.AttachmentPropertyManager.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);
            LocalPlayer player = mock(LocalPlayer.class);
            Inventory inventory = new Inventory(player);
            inventory.selected = 0;
            when(player.getInventory()).thenReturn(inventory);
            when(player.isDeadOrDying()).thenReturn(false);
            ItemStack hand = mock(ItemStack.class);
            when(player.getMainHandItem()).thenReturn(hand);
            var gun = mock(IGun.class);
            ResourceLocation gunId = ResourceLocation.fromNamespaceAndPath("tacz", "hk416d");
            igunStatic.when(() -> IGun.getIGunOrNull(hand)).thenReturn(gun);
            when(gun.getGunId(hand)).thenReturn(gunId);
            var modeRef = new AtomicBoolean(false);
            when(gun.getFireMode(hand)).thenReturn(com.tacz.guns.api.item.gun.FireMode.BURST);

            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            // Server snapshot says SEMI while local predicts BURST.
            TaczWeaponReady.onLocalFireSelect(
                    com.tacz.guns.api.item.gun.FireMode.BURST, hand, 1_000L * MS);
            int semiFlags =
                    TaczWeaponReadyGate.packFlags(
                            true,
                            false,
                            true,
                            false,
                            false,
                            true,
                            false,
                            false,
                            false,
                            false,
                            TaczWeaponReadyGate.FIRE_MODE_SEMI);
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, 30, semiFlags), 1_100L * MS);
            assertTrue(TaczWeaponReady.isFireModePendingConfirm());
            // TTL expiry (5 s) must restore SEMI onto the same stack instance.
            TaczWeaponReady.reapplyPredictedFireMode(player, 1_000L * MS + 6_000_000_000L);
            assertFalse(TaczWeaponReady.isFireModePendingConfirm());
            assertEquals(
                    com.tacz.guns.api.item.gun.FireMode.SEMI, TaczWeaponReady.predictedFireMode());
        }
    }

    @Test
    void reloadDuringVisualSheatheQueuesEvenAfterShortServerDrawAckCompletes() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            // Medkit (500 ms visual sheathe) -> Glock 17 (320 ms draw): server sees 0 put-away for
            // non-IGun items, so its ack pulls drawReadyAtNs back to ~1_322 ms while the medkit is
            // still sheathing until 1_500 ms.
            TaczWeaponReady.onDrawToGun("tacz:glock_17@0", 820L, 1_000L * MS);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 320, 1, flags(true, false, true, false, false, true, false)),
                    1_005L * MS);

            // At 1_360 ms server draw ended, but FirstPersonRenderHandler is still sheathing:
            // pressing R must queue instead of firing reload into an uninitialized state machine.
            assertFalse(TaczWeaponReady.isDrawing(1_360L * MS));
            assertTrue(TaczWeaponReady.shouldQueueReload(1_360L * MS, true));
            assertTrue(TaczWeaponReady.isReloadBlockedByStateLock(1_360L * MS, true));

            TaczWeaponReady.queuePendingReload(1_360L * MS);
            assertFalse(TaczWeaponReady.pollPendingReload(1_450L * MS, true));
            assertTrue(TaczWeaponReady.hasPendingReload());

            // Once visual draw initializes the state machine, queued reload fires exactly once.
            assertFalse(TaczWeaponReady.shouldQueueReload(1_520L * MS, false));
            assertTrue(TaczWeaponReady.pollPendingReload(1_520L * MS, false));
            assertFalse(TaczWeaponReady.hasPendingReload());
            assertFalse(TaczWeaponReady.pollPendingReload(1_540L * MS, false));
        }
    }

    @Test
    void visualDrawReadinessDefersQueuedReloadAcrossTransitionAndPreTriggerDrawFrame() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            // Quick-switch AWP (100 ms held, 750 ms visual sheathe) -> Glock 17 (320 ms draw):
            // R pressed during draw must wait across both sheathe transition and the post-sheathe
            // tick before RenderFrameEvent invokes activeInstance.triggerDraw().
            TaczWeaponReady.onDrawToGun("tacz:glock_17@0", 420L, 1_000L * MS);
            TaczWeaponReady.queuePendingReload(1_080L * MS);

            // Still sheathing (transitioning=true, activeDrawn=false, smInitialized=false).
            boolean stillSheathing =
                    FirstPersonDrawReady.isAwaitingVisualDrawState(true, true, false, false);
            assertTrue(stillSheathing);
            assertFalse(TaczWeaponReady.pollPendingReload(1_500L * MS, stillSheathing));

            // Sheathe just finished on ClientTick, before RenderFrameEvent invokes triggerDraw.
            boolean preTriggerFrame =
                    FirstPersonDrawReady.isAwaitingVisualDrawState(true, false, false, false);
            assertTrue(preTriggerFrame);
            assertFalse(TaczWeaponReady.pollPendingReload(1_760L * MS, preTriggerFrame));

            // Slot switch observed before FirstPersonRenderHandler.onClientTick ran.
            assertTrue(FirstPersonDrawReady.isAwaitingVisualDrawState(false, false, true, true));

            // Active instance initialized, but state machine still uninitialized.
            assertTrue(FirstPersonDrawReady.isAwaitingVisualDrawState(true, false, true, false));

            // After triggerDraw -> tryInit completes, visual draw is ready and reload fires once.
            boolean ready = FirstPersonDrawReady.isAwaitingVisualDrawState(true, false, true, true);
            assertFalse(ready);
            assertTrue(TaczWeaponReady.pollPendingReload(1_780L * MS, ready));
            assertFalse(TaczWeaponReady.hasPendingReload());
        }
    }

    @Test
    void dualModeShotgunBurstFiresWithoutFalseNeedBoltAndStillBoltsWhenChamberEmpty() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:spas_12@0", 0L, 0L);
            // In BURST (semi-auto), server reports manualBolt=false, bulletInBarrel=true.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 5, flags(true, false, true, false, false, true, false)),
                    50L * MS);
            assertTrue(TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 300L, 1, false) > 0);
            // Before shot 1's ack arrives, rapid shot 2 at +320 ms must pass without NEED_BOLT,
            // and predictedMagAmmo must decrement for the auto-chambered BURST shot.
            assertNull(TaczWeaponReady.preFireGate(420L * MS, false, false, true));
            assertEquals(4, TaczWeaponReady.predictedMagAmmo(false, 5));
            assertFalse(TaczWeaponReady.hasPredictedEmptyChamber());

            // If switched to BURST with an unbolted empty chamber from SEMI, serverNeedsBolt=true
            // must still require one bolt even with serverManualBolt=false.
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            2, 0, 4, flags(true, false, false, false, true, true, false)),
                    500L * MS);
            assertEquals(
                    ShootResult.NEED_BOLT,
                    TaczWeaponReady.preFireGate(600L * MS, false, false, true));
        }
    }

    @Test
    void predictedMagAmmoTracksPerShotManualBoltAcrossMidFlightFireModeSwitch() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            // Shoot in pump SEMI (manualBolt=true): mag is untouched even if player switches to
            // BURST before ack arrives.
            TaczWeaponReady.onDrawToGun("tacz:spas_12@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 5, flags(true, false, true, false, false, true, true)),
                    50L * MS);
            assertTrue(TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 300L, 1, true) > 0);
            assertEquals(5, TaczWeaponReady.predictedMagAmmo(false, 5));

            // Shoot in auto-chambering BURST (manualBolt=false): mag decremented even if player
            // switches to SEMI before ack arrives.
            TaczWeaponReady.onDrawToGun("tacz:spas_12@1", 0L, 200L * MS);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            3, 0, 5, flags(true, false, true, false, false, true, false)),
                    250L * MS);
            assertTrue(TaczWeaponReady.tryCommitScheduledShot(300L * MS, 3, 300L, 1, false) > 0);
            assertEquals(4, TaczWeaponReady.predictedMagAmmo(true, 5));
        }
    }

    @Test
    void doubleBarrelBurstAmmoCostTwoBlocksGhostSecondShotAndPredictsEmptyReload() {
        try (var network = mockStatic(ClientPlayNetworking.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            TaczWeaponReady.onDrawToGun("tacz:db_short@0", 0L, 0L);
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            1, 0, 2, flags(true, false, false, false, false, true, false)),
                    50L * MS);
            // One BURST click consumes both barrels (ammoCost = 2).
            assertTrue(TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 500L, 2, false) > 0);
            assertEquals(
                    ShootResult.COOL_DOWN,
                    TaczWeaponReady.preFireGate(620L * MS, true, false, true),
                    "second click before ack must not fire a ghost shot after emptying both"
                            + " barrels");
            assertEquals(0, TaczWeaponReady.predictedMagAmmo(false, 2));
        }
    }
}
