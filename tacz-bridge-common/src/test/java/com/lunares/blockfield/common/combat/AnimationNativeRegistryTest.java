package com.lunares.blockfield.common.combat;

import static org.junit.jupiter.api.Assertions.*;

import com.lunares.blockfield.common.combat.AnimationTypes.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class AnimationNativeRegistryTest {
    @Test
    void actualPinnedEaseFirstPersonAndOptionEnumsMatchSchema() {
        assertEquals(names(Ease.values()), names(dev.kosmx.playerAnim.core.util.Ease.values()));
        assertEquals(
                names(FirstPersonMode.values()),
                names(dev.kosmx.playerAnim.api.firstPerson.FirstPersonMode.values()));
        assertEquals(
                names(AnimationPart.values()),
                names(com.alrex.parcool.api.unstable.animation.AnimationPart.values()));
    }

    private static Set<String> names(Enum<?>[] values) {
        Set<String> names = new TreeSet<>();
        for (var value : values) names.add(value.name());
        return names;
    }

    @Test
    void pinnedEaseIdsMatchNativeGetIdByteValues() {
        // Native PA Ease ids are explicit bytes (0, 1, 6..37), not ordinals: any pin change that
        // moves an id must fail here before U3 assumes ordinal() == id on the wire.
        var nativeByName = new TreeMap<String, Byte>();
        for (var constant : dev.kosmx.playerAnim.core.util.Ease.values())
            nativeByName.put(constant.name(), constant.getId());
        assertEquals(34, nativeByName.size());
        var schemaByName = new TreeMap<String, Integer>();
        for (var value : Ease.values()) schemaByName.put(value.name(), value.id());
        assertEquals(nativeByName.keySet(), schemaByName.keySet());
        for (var name : nativeByName.keySet())
            assertEquals(nativeByName.get(name).intValue(), schemaByName.get(name), "Ease." + name);
        assertEquals(0, (int) schemaByName.get("LINEAR"));
        assertEquals(1, (int) schemaByName.get("CONSTANT"));
        assertEquals(6, (int) schemaByName.get("INSINE"));
        assertEquals(37, (int) schemaByName.get("STEP"));
        var ids = new HashSet<>(schemaByName.values());
        assertEquals(34, ids.size());
        for (int missing : new int[] {2, 3, 4, 5}) assertFalse(ids.contains(missing));
    }
}
