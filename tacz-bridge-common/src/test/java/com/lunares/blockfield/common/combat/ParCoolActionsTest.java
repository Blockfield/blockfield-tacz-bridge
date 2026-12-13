package com.lunares.blockfield.common.combat;

import static com.lunares.blockfield.common.combat.AnimationState.*;
import static com.lunares.blockfield.common.combat.AnimationTypes.*;
import static org.junit.jupiter.api.Assertions.*;

import com.alrex.parcool.common.action.Actions;
import java.util.List;
import org.junit.jupiter.api.Test;

class ParCoolActionsTest {
    @Test
    void everyActionTagResolvesToItsRegisteredParCoolClassAndBack() throws Exception {
        for (ActionTag tag : ActionTag.values()) {
            var type = ParCoolActions.type(tag);
            assertNotNull(type);
            assertSame(type, ParCoolActions.type(tag));
            var instance = type.getConstructor().newInstance();
            assertEquals(tag, ParCoolActions.tag(instance));
        }
    }

    @Test
    void cachedLookupRejectsRegistrySizeOrderAndNullDrift() {
        var tag = ActionTag.SLIDE;
        int slot = tag.id();
        var registered = ParCoolActions.type(tag);
        var last = Actions.LIST.removeLast();
        try {
            assertThrows(IllegalArgumentException.class, () -> ParCoolActions.type(tag));
        } finally {
            Actions.LIST.add(last);
        }
        try {
            Actions.LIST.set(slot, Actions.LIST.get(ActionTag.FAST_RUN.id()));
            assertThrows(IllegalArgumentException.class, () -> ParCoolActions.type(tag));
            Actions.LIST.set(slot, null);
            assertThrows(IllegalArgumentException.class, () -> ParCoolActions.type(tag));
        } finally {
            Actions.LIST.set(slot, registered);
        }
        assertSame(registered, ParCoolActions.type(tag));
    }

    @Test
    void validateInputsAcceptsValidAndRejectsDuplicateWrongFamilyAndMissingRequired() {
        var validSlide =
                new ActionState(
                        ActionTag.SLIDE, true, 1, 0, 1, List.of(new SlideInput(new Vec3(1, 0, 0))));
        assertDoesNotThrow(() -> ParCoolActions.validateInputs(validSlide));

        var validNeutral = new ActionState(ActionTag.FAST_RUN, false, 0, 5, 10, List.of());
        assertDoesNotThrow(() -> ParCoolActions.validateInputs(validNeutral));

        var duplicate =
                new ActionState(
                        ActionTag.SLIDE,
                        true,
                        1,
                        0,
                        1,
                        List.of(
                                new SlideInput(new Vec3(1, 0, 0)),
                                new SlideInput(new Vec3(0, 0, 1))));
        var dupEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ParCoolActions.validateInputs(duplicate));
        assertTrue(dupEx.getMessage().contains("Duplicate"), dupEx.getMessage());

        var wrongFamily =
                new ActionState(
                        ActionTag.FAST_RUN,
                        true,
                        1,
                        0,
                        1,
                        List.of(new SlideInput(new Vec3(1, 0, 0))));
        var familyEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ParCoolActions.validateInputs(wrongFamily));
        assertTrue(
                familyEx.getMessage().contains("Wrong ParCool action input"),
                familyEx.getMessage());

        var missingRequired = new ActionState(ActionTag.SLIDE, true, 1, 0, 1, List.of());
        var missingEx =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> ParCoolActions.validateInputs(missingRequired));
        assertTrue(
                missingEx.getMessage().contains("Missing ParCool action input"),
                missingEx.getMessage());
    }

    @Test
    void manifestCompatibilityIncludesParCoolFamilyIdentityViaServiceLoader() {
        var compat = AnimationManifest.compatibility(mod -> "absent");
        var family = ParCoolCheckpoints.familyIdentity();
        assertTrue(family.contains("duration.ROLL=9;duration.TAP=8;duration.VAULT=11"), family);
        assertEquals(
                AnimationResources.Digest.hash(
                        family.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                compat.get(AnimationManifest.COMPAT + "family.parcool"));
    }
}
