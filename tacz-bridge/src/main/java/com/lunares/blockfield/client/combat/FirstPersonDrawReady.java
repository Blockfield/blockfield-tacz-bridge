package com.lunares.blockfield.client.combat;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.client.resource.GunDisplayInstance;
import java.lang.reflect.Field;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;

/**
 * Checks whether SimpleBedrockModel's first-person hand handler has finished sheathing the previous
 * item and initialized the currently held TaCZ gun's animation state machine.
 *
 * <p>When switching from a non-{@link IGun} custom-animated item (e.g. medkit, armor plate, smoke,
 * tablet) or quick-switching from a gun with a long {@code put_away_time} to a short-draw gun, the
 * server draw timer can expire while {@code FirstPersonRenderHandler} is still sheathing the old
 * item or before the next render frame invokes {@code activeInstance.triggerDraw()}. Firing {@code
 * LocalPlayerReload} in that window drops {@code INPUT_RELOAD} on the uninitialized state machine
 * (or lets the delayed {@code triggerDraw -> tryInit} wipe the reload animation and stop the reload
 * sound).
 */
public final class FirstPersonDrawReady {
    private static final String SBM_HANDLER =
            "com.github.mcmodderanchor.simplebedrockmodel.v1.client.handler.FirstPersonRenderHandler";

    private static final Object MAIN_STATE;
    private static final Field REAL_SELECTED_SLOT_FIELD;
    private static final Field TRANSITIONING_FIELD;
    private static final Field ACTIVE_INSTANCE_FIELD;

    private static volatile Class<?> cachedInstanceClass;
    private static volatile Field cachedDrawnField;

    static {
        Object mainState = null;
        Field realSelectedSlot = null;
        Field transitioning = null;
        Field activeInstance = null;
        try {
            Class<?> handler = Class.forName(SBM_HANDLER);
            Field mainStateField = handler.getDeclaredField("MAIN_STATE");
            mainStateField.setAccessible(true);
            mainState = mainStateField.get(null);

            realSelectedSlot = handler.getDeclaredField("realSelectedSlot");
            realSelectedSlot.setAccessible(true);

            if (mainState != null) {
                transitioning = mainState.getClass().getDeclaredField("transitioning");
                transitioning.setAccessible(true);
                activeInstance = mainState.getClass().getDeclaredField("activeInstance");
                activeInstance.setAccessible(true);
            }
        } catch (Throwable ignored) {
            mainState = null;
            realSelectedSlot = null;
            transitioning = null;
            activeInstance = null;
        }
        MAIN_STATE = mainState;
        REAL_SELECTED_SLOT_FIELD = realSelectedSlot;
        TRANSITIONING_FIELD = transitioning;
        ACTIVE_INSTANCE_FIELD = activeInstance;
    }

    private FirstPersonDrawReady() {}

    /**
     * Pure decision rule: true whenever visual draw has not yet initialized the held gun's state
     * machine.
     */
    static boolean isAwaitingVisualDrawState(
            boolean slotMatches,
            boolean transitioning,
            boolean activeDrawn,
            boolean stateMachineInitialized) {
        return !slotMatches || transitioning || !activeDrawn || !stateMachineInitialized;
    }

    /**
     * True while the held TaCZ gun is still waiting for {@code FirstPersonRenderHandler} to finish
     * sheathing the previous item and execute {@code triggerDraw() -> tryInit()}.
     */
    public static boolean isAwaitingVisualDraw(LocalPlayer player) {
        if (player == null) return false;
        ItemStack mainHand = player.getMainHandItem();
        if (IGun.getIGunOrNull(mainHand) == null) return false;
        GunDisplayInstance display = TimelessAPI.getGunDisplay(mainHand).orElse(null);
        if (display == null) return false;

        var stateMachine = display.getAnimationStateMachine();
        boolean smInitialized = stateMachine == null || stateMachine.isInitialized();

        boolean slotMatches = true;
        boolean transitioning = false;
        boolean activeDrawn = true;

        if (MAIN_STATE != null) {
            try {
                int realSlot = REAL_SELECTED_SLOT_FIELD.getInt(null);
                slotMatches = realSlot == player.getInventory().selected;
                transitioning = TRANSITIONING_FIELD.getBoolean(MAIN_STATE);
                Object active = ACTIVE_INSTANCE_FIELD.get(MAIN_STATE);
                if (active != null) {
                    Field drawnField = resolveDrawnField(active.getClass());
                    if (drawnField != null) {
                        activeDrawn = drawnField.getBoolean(active);
                    }
                }
            } catch (Throwable ignored) {
                // Fall back to the state machine check alone if SBM internals change.
            }
        }

        return isAwaitingVisualDrawState(slotMatches, transitioning, activeDrawn, smInitialized);
    }

    private static Field resolveDrawnField(Class<?> cls) {
        if (cls == cachedInstanceClass) {
            return cachedDrawnField;
        }
        Field field = null;
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField("drawn");
                if (f.getType() == boolean.class) {
                    f.setAccessible(true);
                    field = f;
                    break;
                }
            } catch (NoSuchFieldException ignored) {
            }
        }
        cachedDrawnField = field;
        cachedInstanceClass = cls;
        return field;
    }
}
