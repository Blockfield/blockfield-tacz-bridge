// SPDX-License-Identifier: MIT
package com.lunares.blockfield.common.bridge;

import com.lunares.blockfield.common.combat.AnimationEvent;
import com.lunares.blockfield.common.combat.AnimationGraphState;
import com.lunares.blockfield.common.combat.AnimationPolicy;
import com.lunares.blockfield.common.combat.AnimationResources;
import com.lunares.blockfield.common.combat.AnimationStartReport.Start;
import com.lunares.blockfield.common.combat.AnimationState;
import com.lunares.blockfield.common.combat.AnimationTypes;
import com.lunares.blockfield.common.combat.PaGraph;
import java.util.List;
import java.util.Map;
import net.minecraft.world.entity.player.Player;

/** Common-side SPI implemented by the GPL ParCool/TaCZ bridge module. */
public interface CommonParCoolBridge {
    /** Result of advancing one ParCool observer stage over the composed animation graph. */
    record ObserverStepResult(
            AnimationGraphState graph, AnimationState.ParCool state, List<Start> starts) {}

    boolean isHandsBusy(Player player);

    boolean isCrawling(Player player);

    boolean isFastRunning(Player player);

    /** Compatibility identity string for the ParCool animation reducer family. */
    String familyIdentity();

    boolean isParCoolLayer(AnimationTypes.LayerTag layer);

    AnimationEvent.Decision boundaryDecision(AnimationEvent.Decision decision);

    AnimationResources.InputRef checkpointInput(AnimationState checkpoint);

    void validateObserver(
            AnimationGraphState graph,
            AnimationState.ParCool state,
            List<Start> starts,
            AnimationPolicy policy);

    ObserverStepResult stepObserver(
            AnimationGraphState graph,
            AnimationState.ParCool state,
            List<Start> starts,
            long tick,
            AnimationTypes.NativeStage stage,
            AnimationEvent.Decision record,
            Map<AnimationResources.InputRef, AnimationState> checkpoints,
            Map<Long, List<Start>> templates,
            AnimationPolicy policy);

    CommonParCoolBridge NOOP =
            new CommonParCoolBridge() {
                @Override
                public boolean isHandsBusy(Player player) {
                    return false;
                }

                @Override
                public boolean isCrawling(Player player) {
                    return false;
                }

                @Override
                public boolean isFastRunning(Player player) {
                    return false;
                }

                @Override
                public String familyIdentity() {
                    return "parcool.family.unavailable";
                }

                @Override
                public boolean isParCoolLayer(AnimationTypes.LayerTag layer) {
                    return false;
                }

                @Override
                public AnimationEvent.Decision boundaryDecision(AnimationEvent.Decision decision) {
                    throw new PaGraph.Unsupported("ParCool bridge unavailable");
                }

                @Override
                public AnimationResources.InputRef checkpointInput(AnimationState checkpoint) {
                    throw new PaGraph.Unsupported("ParCool bridge unavailable");
                }

                @Override
                public void validateObserver(
                        AnimationGraphState graph,
                        AnimationState.ParCool state,
                        List<Start> starts,
                        AnimationPolicy policy) {
                    throw new PaGraph.Unsupported("ParCool bridge unavailable");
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
                    throw new PaGraph.Unsupported("ParCool bridge unavailable");
                }
            };
}
