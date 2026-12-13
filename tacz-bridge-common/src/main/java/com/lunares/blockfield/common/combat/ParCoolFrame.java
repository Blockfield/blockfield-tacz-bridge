package com.lunares.blockfield.common.combat;

import com.alrex.parcool.common.action.Action;
import com.alrex.parcool.common.attachment.common.Parkourability;
import com.alrex.parcool.common.info.ClientSetting;
import com.alrex.parcool.common.stamina.StaminaType;
import com.alrex.parcool.config.ParCoolConfig;
import com.lunares.blockfield.common.combat.AnimationGraphState.NodeRef;
import com.lunares.blockfield.common.combat.AnimationState.ParCool;
import com.lunares.blockfield.common.combat.AnimationTypes.ActionTag;
import com.lunares.blockfield.common.combat.AnimationTypes.LayerTag;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.IntSupplier;
import net.fabricmc.loader.api.FabricLoader;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Family operation result; only its two U1 values are serialized. */
public record ParCoolFrame(AnimationGraphState graph, ParCool state) {
    public ParCoolFrame {
        Objects.requireNonNull(graph);
        Objects.requireNonNull(state);
        AnimationSchema.validateFinite(state);
        if (!Objects.equals(active(graph), state.animator()))
            throw new IllegalArgumentException("ParCool root/checkpoint mismatch");
        actions(state);
    }

    /** Builds the ParCool frame from an observer reducer presentation result. */
    public static ParCoolFrame of(ObserverReducer.Result reduced) {
        return new ParCoolFrame(reduced.pa().graph(), reduced.parcool());
    }

    /**
     * Post-tick capture. Reducer inputs/grids/passive/options are authoritative immutable values;
     * do not replace them with client-only fields left at defaults on the dedicated server.
     */
    public static ParCoolFrame freeze(
            ParCoolGraph adapter,
            AnimationGraphState base,
            Object canonicalAnimator,
            ParCool canonical,
            IntSupplier ids,
            Function<Object, AnimationStartReport.StartKey> starts) {
        var graph = adapter.freeze(base, canonicalAnimator, ids, starts);
        return new ParCoolFrame(
                graph,
                new ParCool(
                        active(graph),
                        canonical.passiveStart(),
                        canonical.option(),
                        canonical.passive(),
                        canonical.actions(),
                        canonical.hangGrid(),
                        canonical.diveGrid()));
    }

    /**
     * Fresh geometry-only attachment; no live entity attachment is modified or retained. Forced
     * animation geometry flags stay true while unexpected non-animation config reads (e.g. ParCool
     * entity mixins entered from third-party renderers inside the render scope) serve {@link
     * ClientSetting#UNSYNCED_INSTANCE} instead of crashing.
     */
    public Parkourability scratchAttachment() {
        var scratch = new Parkourability();
        List<AnimationState.ActionState> ordered = actions(state);
        var list = scratch.getList();
        if (list.size() != ordered.size())
            throw new IllegalArgumentException("ParCool action registry changed");
        // Populate the freshly constructed actions in place (same Actions.LIST order) instead of
        // allocating and discarding a second set of 30 reflective Action instances every pass.
        for (int i = 0; i < ordered.size(); i++)
            ParCoolActions.restoreValidatedInto(list.get(i), ordered.get(i));
        scratch.getActionInfo().setClientSetting(GEOMETRY_POLICY);
        return scratch;
    }

    private static final int ORDERED_CAP = 2048;

    /** Recently ordered family values of this thread (immutable values, by identity). */
    private static final ThreadLocal<IdentityHashMap<ParCool, List<AnimationState.ActionState>>>
            ORDERED = ThreadLocal.withInitial(IdentityHashMap::new);

    private static final ThreadLocal<IdentityHashMap<ParCool, List<AnimationState.ActionState>>>
            ORDERED_PREV = ThreadLocal.withInitial(IdentityHashMap::new);

    /** Complete native registration order; missing and duplicate actions cannot use defaults. */
    public static List<AnimationState.ActionState> actions(ParCool state) {
        var ordered = ORDERED.get();
        var known = ordered.get(state);
        if (known != null) return known;
        var result = ORDERED_PREV.get().get(state);
        if (result == null) result = order(state);
        if (ordered.size() >= ORDERED_CAP) {
            ORDERED_PREV.set(ordered);
            ordered = new IdentityHashMap<>(256);
            ORDERED.set(ordered);
        }
        ordered.put(state, result);
        return result;
    }

    private static List<AnimationState.ActionState> order(ParCool state) {
        var found = new EnumMap<ActionTag, AnimationState.ActionState>(ActionTag.class);
        for (var action : state.actions()) {
            if (found.put(action.action(), action) != null)
                throw new IllegalArgumentException("Duplicate ParCool action checkpoint");
            ParCoolActions.validateInputs(action);
        }
        if (found.size() != ActionTag.values().length)
            throw new IllegalArgumentException("Incomplete ParCool action checkpoint");
        return Arrays.stream(ActionTag.values()).map(found::get).toList();
    }

    private static NodeRef active(AnimationGraphState graph) {
        var roots =
                graph.roots().stream()
                        .filter(root -> root.layer() == LayerTag.PARCOOL_ACTIVE)
                        .toList();
        if (roots.size() != 1) throw new IllegalArgumentException("ParCool root inventory");
        return roots.getFirst().node();
    }

    private static final Logger LOGGER = LogManager.getLogger(ParCoolFrame.class);
    private static final Set<String> LOGGED_UNEXPECTED = ConcurrentHashMap.newKeySet();
    private static final boolean DEV_ENV = isDevelopmentEnvironment();

    // The three forced geometry getters stay true in animation scratch; any other config read
    // (such as ParCool's EntityMixin.onOnGround entered from another mod's renderer inside the
    // render scope) falls back safely to ClientSetting.UNSYNCED_INSTANCE instead of crashing
    // production clients, logging at most once per key in dev.
    private static final ClientSetting GEOMETRY_POLICY =
            new ClientSetting() {
                @Override
                public Boolean get(ParCoolConfig.Client.Booleans item) {
                    return switch (item) {
                        case EnableAnimation,
                                EnableFallingAnimation,
                                EnableLeanAnimationOfFastRun ->
                                true;
                        default -> {
                            reportUnexpected("boolean:" + item);
                            yield ClientSetting.UNSYNCED_INSTANCE.get(item);
                        }
                    };
                }

                @Override
                public Integer get(ParCoolConfig.Client.Integers item) {
                    reportUnexpected("int:" + item);
                    return ClientSetting.UNSYNCED_INSTANCE.get(item);
                }

                @Override
                public Double get(ParCoolConfig.Client.Doubles item) {
                    reportUnexpected("double:" + item);
                    return ClientSetting.UNSYNCED_INSTANCE.get(item);
                }

                @Override
                public boolean getPossibilityOf(Class<? extends Action> action) {
                    reportUnexpected(
                            "possibility:" + (action == null ? "null" : action.getSimpleName()));
                    return ClientSetting.UNSYNCED_INSTANCE.getPossibilityOf(action);
                }

                @Override
                public int getStaminaConsumptionOf(Class<? extends Action> action) {
                    reportUnexpected(
                            "stamina:" + (action == null ? "null" : action.getSimpleName()));
                    return ClientSetting.UNSYNCED_INSTANCE.getStaminaConsumptionOf(action);
                }

                @Override
                public StaminaType getRequestedStamina() {
                    reportUnexpected("requestedStamina");
                    return ClientSetting.UNSYNCED_INSTANCE.getRequestedStamina();
                }
            };

    private static boolean isDevelopmentEnvironment() {
        try {
            return FabricLoader.getInstance().isDevelopmentEnvironment();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static void reportUnexpected(String key) {
        if (DEV_ENV && LOGGED_UNEXPECTED.add(key)) {
            LOGGER.warn(
                    "Non-animation config read '{}' in ParCool animation scratch; serving fallback",
                    key);
        }
    }
}
