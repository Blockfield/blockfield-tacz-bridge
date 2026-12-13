// SPDX-License-Identifier: GPL-3.0-only
package com.lunares.blockfield.taczbridge.common;

import com.alrex.parcool.common.action.Action;
import com.alrex.parcool.common.action.impl.ClimbPoles;
import com.alrex.parcool.common.action.impl.ClimbUp;
import com.alrex.parcool.common.action.impl.ClingToCliff;
import com.alrex.parcool.common.action.impl.Crawl;
import com.alrex.parcool.common.action.impl.FastRun;
import com.alrex.parcool.common.action.impl.HangDown;
import com.alrex.parcool.common.action.impl.RideZipline;
import com.alrex.parcool.common.attachment.common.Parkourability;
import com.lunares.blockfield.common.bridge.CommonParCoolBridge;
import com.lunares.blockfield.common.combat.AnimationEvent;
import com.lunares.blockfield.common.combat.AnimationGraphState;
import com.lunares.blockfield.common.combat.AnimationPolicy;
import com.lunares.blockfield.common.combat.AnimationResources;
import com.lunares.blockfield.common.combat.AnimationStartReport.Start;
import com.lunares.blockfield.common.combat.AnimationState;
import com.lunares.blockfield.common.combat.AnimationTypes;
import com.lunares.blockfield.common.combat.ParCoolCheckpoints;
import com.lunares.blockfield.common.combat.ParCoolFrame;
import com.lunares.blockfield.common.combat.ParCoolProjection;
import com.lunares.blockfield.common.combat.ParCoolStages;
import java.util.List;
import java.util.Map;
import net.minecraft.world.entity.player.Player;

/** Common-side ParCool bridge implementation discovered via {@link java.util.ServiceLoader}. */
public final class CommonParCoolBridgeImpl implements CommonParCoolBridge {
    private static final List<Class<? extends Action>> HANDS_BUSY_ACTIONS =
            List.of(
                    ClingToCliff.class,
                    ClimbUp.class,
                    ClimbPoles.class,
                    HangDown.class,
                    RideZipline.class);

    @Override
    public boolean isHandsBusy(Player player) {
        if (player == null) return false;
        Parkourability parkour = Parkourability.get(player);
        if (parkour == null) return false;
        for (Class<? extends Action> type : HANDS_BUSY_ACTIONS) {
            Action action = parkour.get(type);
            if (action != null && action.isDoing()) return true;
        }
        return false;
    }

    @Override
    public boolean isCrawling(Player player) {
        if (player == null) return false;
        Parkourability parkour = Parkourability.get(player);
        if (parkour == null) return false;
        Crawl crawl = parkour.get(Crawl.class);
        return crawl != null && crawl.isDoing();
    }

    @Override
    public boolean isFastRunning(Player player) {
        if (player == null) return false;
        Parkourability parkour = Parkourability.get(player);
        if (parkour == null) return false;
        FastRun fastRun = parkour.get(FastRun.class);
        return fastRun != null && fastRun.isDoing();
    }

    @Override
    public String familyIdentity() {
        return ParCoolCheckpoints.familyIdentity();
    }

    @Override
    public boolean isParCoolLayer(AnimationTypes.LayerTag layer) {
        return ParCoolCheckpoints.family(layer);
    }

    @Override
    public AnimationEvent.Decision boundaryDecision(AnimationEvent.Decision decision) {
        return ParCoolCheckpoints.boundary(decision);
    }

    @Override
    public AnimationResources.InputRef checkpointInput(AnimationState checkpoint) {
        return ParCoolCheckpoints.input(checkpoint);
    }

    @Override
    public void validateObserver(
            AnimationGraphState graph,
            AnimationState.ParCool state,
            List<Start> starts,
            AnimationPolicy policy) {
        ParCoolProjection.validate(
                new ParCoolProjection.Result(new ParCoolFrame(graph, state), starts), policy);
    }

    @Override
    public ObserverStepResult stepObserver(
            AnimationGraphState graph,
            AnimationState.ParCool state,
            List<Start> starts,
            long tick,
            AnimationTypes.NativeStage stage,
            AnimationEvent.Decision record,
            Map<AnimationResources.InputRef, AnimationState> checkpoints,
            Map<Long, List<Start>> templates,
            AnimationPolicy policy) {
        var stages = new ParCoolStages(ParCoolStages.Mode.OBSERVER, checkpoints, templates, policy);
        var after =
                ParCoolProjection.stage(
                        stages,
                        new ParCoolProjection.Result(new ParCoolFrame(graph, state), starts),
                        tick,
                        stage,
                        List.of(record),
                        policy);
        return new ObserverStepResult(after.frame().graph(), after.frame().state(), after.starts());
    }
}
