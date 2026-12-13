package com.lunares.blockfield.common.combat;

import static org.junit.jupiter.api.Assertions.*;

import com.lunares.blockfield.common.combat.AnimationEvent.Decision;
import com.lunares.blockfield.common.combat.AnimationEvent.EventId;
import com.lunares.blockfield.common.combat.AnimationEvent.Patch;
import com.lunares.blockfield.common.combat.AnimationResources.InputRef;
import com.lunares.blockfield.common.combat.AnimationStartReport.*;
import com.lunares.blockfield.common.combat.AnimationState.*;
import com.lunares.blockfield.common.combat.AnimationTypes.*;
import java.nio.ByteBuffer;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Regression tests for ParCoolStages canonical END_COMMIT, passive rebase cleanup, and Dive(0). */
class ParCoolStagesAndReducerTest {
    private static final AnimationPolicy POLICY = AnimationFixtures.policy();

    private static AnimationState sample(
            long tick, boolean onGround, float fallDistance, AnimationState.ParCool parcool) {
        var base = AnimationFixtures.sample(AnimationState.class);
        var identity =
                AnimationFixtures.with(
                        AnimationFixtures.with(
                                base.identity(), "policyGeneration", POLICY.generation()),
                        "targetEpoch",
                        1L);
        var angles = new Angles(0, 0, 10, 10, 20, 25, 10, 10);
        var placement = AnimationFixtures.with(base.placement(), "angles", angles);
        var flags =
                new Flags(
                        true, false, false, false, false, false, false, onGround, false, false,
                        false, false, false, false, false, false, false);
        var vanilla =
                AnimationFixtures.with(
                        AnimationFixtures.with(base.vanilla(), "flags", flags),
                        "fallDistance",
                        fallDistance);
        var pc = parcool != null ? parcool : ParCoolCheckpoints.neutral(0, 1);
        var s = AnimationFixtures.with(base, "identity", identity);
        s = AnimationFixtures.with(s, "serverTick", tick);
        s = AnimationFixtures.with(s, "placement", placement);
        s = AnimationFixtures.with(s, "vanilla", vanilla);
        s = AnimationFixtures.with(s, "tacz", null);
        s = AnimationFixtures.with(s, "graph", AnimationGraphState.neutral());
        s = AnimationFixtures.with(s, "parcool", pc);
        return AnimationFixtures.with(s, "decisions", List.of());
    }

    private static ParCoolProjection.Result neutralResult() {
        return new ParCoolProjection.Result(
                new ParCoolFrame(AnimationGraphState.neutral(), ParCoolCheckpoints.neutral(0, 1)),
                List.of());
    }

    private static Decision endCommit(long tick, long seq, InputRef ref, Patch patch) {
        return new Decision(
                new EventId(tick, seq, NativeStage.END_COMMIT),
                patch.layer(),
                patch.startKind(),
                patch.outcome(),
                0,
                null,
                ref,
                patch,
                0);
    }

    private static Start canonicalStart(long seq, long tick) {
        return new Start(
                seq,
                1,
                LayerTag.PARCOOL_ACTIVE,
                StartKind.NEW,
                AnchorClass.CANONICAL_TICK,
                PhaseDomain.A,
                tick,
                0,
                0,
                new CanonicalTick(tick, NativeStage.END_COMMIT));
    }

    @Test
    void kongVaultAndHangDownAtEndCommitSucceedAndPreserveNativeTickCounters() {
        var base = neutralResult();
        var s10 = sample(10, true, 0, null);
        var actions = new EnumMap<ActionTag, ActionState>(ActionTag.class);
        for (var row : ParCoolFrame.actions(s10.parcool())) actions.put(row.action(), row);
        var vaultRow = actions.get(ActionTag.VAULT);
        actions.put(
                ActionTag.VAULT,
                new ActionState(ActionTag.VAULT, false, 0, 50, 50, vaultRow.inputs()));
        var hangRow = actions.get(ActionTag.HANG_DOWN);
        actions.put(
                ActionTag.HANG_DOWN,
                new ActionState(ActionTag.HANG_DOWN, false, 0, 40, 40, hangRow.inputs()));
        var pc10 = AnimationFixtures.with(s10.parcool(), "actions", List.copyOf(actions.values()));
        s10 = sample(10, true, 0, pc10);
        var ref10 = ParCoolCheckpoints.input(s10);

        // KongVault (type = 2) accepted at END_COMMIT with stale n-1 counters (notDoingTick = 49).
        var staleVaultRow = new ActionState(ActionTag.VAULT, false, 0, 49, 49, vaultRow.inputs());
        var kongPatch =
                ParCoolAccepted.start(
                        staleVaultRow,
                        ByteBuffer.allocate(1).put(0, (byte) 2),
                        new ParCoolAccepted.Context(null, false, false, false, 0, false),
                        false);
        var kongStages =
                new ParCoolStages(
                        ParCoolStages.Mode.CANONICAL,
                        Map.of(ref10, s10),
                        Map.of(2L, List.of(canonicalStart(2L, 10))),
                        POLICY);
        var kongOut =
                kongStages.canonical(
                        base,
                        10,
                        List.of(
                                ParCoolStages.input(
                                        new EventId(10, 1L, NativeStage.NATIVE_TICK), ref10),
                                endCommit(10, 2L, ref10, kongPatch)));
        assertNotNull(kongOut.result().frame().state().animator());
        var afterVault =
                ParCoolFrame.actions(kongOut.result().frame().state()).get(ActionTag.VAULT.id());
        assertTrue(afterVault.doing());
        assertEquals(
                50,
                afterVault.notDoingTick(),
                "END_COMMIT must keep NATIVE_TICK notDoingTick instead of rolling back to 49");
        assertEquals(0, afterVault.tickFromStarted());

        // HangDown accepted at END_COMMIT must seed its yaw grid before ParCoolYaw.apply().
        var staleHangRow = new ActionState(ActionTag.HANG_DOWN, false, 0, 39, 39, hangRow.inputs());
        var hangPatch =
                ParCoolAccepted.start(
                        staleHangRow,
                        ByteBuffer.allocate(8).putDouble(0, 0.5),
                        new ParCoolAccepted.Context(BarAxis.X, false, false, false, 0, false),
                        false);
        var hangStages =
                new ParCoolStages(
                        ParCoolStages.Mode.CANONICAL,
                        Map.of(ref10, s10),
                        Map.of(3L, List.of(canonicalStart(3L, 10))),
                        POLICY);
        var hangOut =
                hangStages.canonical(
                        base,
                        10,
                        List.of(
                                ParCoolStages.input(
                                        new EventId(10, 1L, NativeStage.NATIVE_TICK), ref10),
                                endCommit(10, 3L, ref10, hangPatch)));
        var afterHang =
                ParCoolFrame.actions(hangOut.result().frame().state())
                        .get(ActionTag.HANG_DOWN.id());
        assertTrue(afterHang.doing());
        assertEquals(40, afterHang.notDoingTick());
        var seeded =
                (HangInput)
                        afterHang.inputs().stream()
                                .filter(HangInput.class::isInstance)
                                .findFirst()
                                .orElseThrow();
        assertTrue(seeded.valid(), "END_COMMIT HangDown must have a valid yaw seed");
    }

    @Test
    void seedContinueRebasedPassiveStartClearsOnLandingAndReMintsOnNextFall() {
        var base = neutralResult();
        var fallingState =
                AnimationFixtures.with(base.frame().state(), "passive", new Passive(14, 0, 0));
        var falling =
                new ParCoolProjection.Result(
                        new ParCoolFrame(base.frame().graph(), fallingState), List.of());

        var fallSample = sample(10, false, 3.0f, null);
        var fallRef = ParCoolCheckpoints.input(fallSample);
        var stages10 =
                new ParCoolStages(
                        ParCoolStages.Mode.OBSERVER, Map.of(fallRef, fallSample), Map.of(), POLICY);
        var afterFall =
                stages10.apply(
                        falling,
                        10,
                        NativeStage.NATIVE_TICK,
                        List.of(
                                ParCoolStages.input(
                                        new EventId(10, 1L, NativeStage.NATIVE_TICK), fallRef)));
        assertTrue(
                afterFall.starts().stream().anyMatch(s -> s.layerTag() == LayerTag.PARCOOL_PASSIVE),
                "falling tick >= 14 mints PARCOOL_PASSIVE");

        // Rebase via SEED_CONTINUE (sets anchorClass = OBSERVER_APPLY, startKind = SEED_CONTINUE).
        var activation =
                new ObserverApply(
                        1, 1, 1, new Time(10, 0), new Time(10, 0), new Time(10, 0), 10, 50L);
        var rebased = ParCoolProjection.seedContinue(afterFall, 50L, activation, POLICY);
        var rebasedPassive =
                rebased.starts().stream()
                        .filter(s -> s.layerTag() == LayerTag.PARCOOL_PASSIVE)
                        .findFirst()
                        .orElseThrow();
        assertEquals(AnchorClass.OBSERVER_APPLY, rebasedPassive.anchorClass());
        assertEquals(StartKind.SEED_CONTINUE, rebasedPassive.startKind());

        // Land on tick 11 -> passive no longer contributes; SEED_CONTINUE start must be removed!
        var landSample = sample(11, true, 0f, null);
        var landRef = ParCoolCheckpoints.input(landSample);
        var stages11 =
                new ParCoolStages(
                        ParCoolStages.Mode.OBSERVER, Map.of(landRef, landSample), Map.of(), POLICY);
        var afterLand =
                stages11.apply(
                        rebased,
                        11,
                        NativeStage.NATIVE_TICK,
                        List.of(
                                ParCoolStages.input(
                                        new EventId(11, 51L, NativeStage.NATIVE_TICK), landRef)));
        assertTrue(
                afterLand.starts().stream()
                        .noneMatch(s -> s.layerTag() == LayerTag.PARCOOL_PASSIVE),
                "SEED_CONTINUE rebased PARCOOL_PASSIVE must be removed on landing (B12)");

        // Subsequent fall reaching threshold again mints a fresh PARCOOL_PASSIVE start.
        var refallingState =
                AnimationFixtures.with(afterLand.frame().state(), "passive", new Passive(13, 0, 0));
        var refalling =
                new ParCoolProjection.Result(
                        new ParCoolFrame(afterLand.frame().graph(), refallingState),
                        afterLand.starts());
        var fall2Sample = sample(12, false, 3.0f, null);
        var fall2Ref = ParCoolCheckpoints.input(fall2Sample);
        var stages12 =
                new ParCoolStages(
                        ParCoolStages.Mode.OBSERVER,
                        Map.of(fall2Ref, fall2Sample),
                        Map.of(),
                        POLICY);
        var afterFall2 =
                stages12.apply(
                        refalling,
                        12,
                        NativeStage.NATIVE_TICK,
                        List.of(
                                ParCoolStages.input(
                                        new EventId(12, 52L, NativeStage.NATIVE_TICK), fall2Ref)));
        var minted =
                afterFall2.starts().stream()
                        .filter(s -> s.layerTag() == LayerTag.PARCOOL_PASSIVE)
                        .findFirst()
                        .orElseThrow();
        assertEquals(52L, minted.eventSequence());
        assertNotEquals(rebasedPassive.nodeId(), minted.nodeId());
    }

    @Test
    void diveWithZeroInitialYSpeedProducesFiniteGridWithoutCrashingParCoolFrame() {
        var base = neutralResult();
        var s10 = sample(10, false, 0f, null);
        var ref10 = ParCoolCheckpoints.input(s10);
        var diveRow = ParCoolFrame.actions(base.frame().state()).get(ActionTag.DIVE.id());
        // initialYSpeed = 0.0, fromInAir = true -> diveFactor(0.0, 0.0) is NaN natively.
        var buf = ByteBuffer.allocate(9).putDouble(0, 0.0).put(8, (byte) 1);
        var divePatch =
                ParCoolAccepted.start(
                        diveRow,
                        buf,
                        new ParCoolAccepted.Context(null, false, false, false, 0, false),
                        false);
        var starts = List.of(canonicalStart(2L, 10), canonicalStart(2L, 10));
        var stages =
                new ParCoolStages(
                        ParCoolStages.Mode.OBSERVER,
                        Map.of(ref10, s10),
                        Map.of(2L, starts),
                        POLICY);
        var after = stages.event(base, endCommit(10, 2L, ref10, divePatch));
        var grid = after.frame().state().diveGrid().factor();
        assertTrue(Float.isFinite(grid.previous()));
        assertTrue(Float.isFinite(grid.start()));
        assertTrue(Float.isFinite(grid.first()));
        assertTrue(Float.isFinite(grid.second()));
        assertTrue(Float.isFinite(grid.third()));
        // ParCoolReducers.diveFactor itself preserves native singularity for oracle parity.
        assertTrue(Float.isNaN(ParCoolReducers.diveFactor(0.0, 0.0)));
    }
}
