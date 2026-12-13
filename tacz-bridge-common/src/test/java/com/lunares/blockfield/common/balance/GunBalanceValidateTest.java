package com.lunares.blockfield.common.balance;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import org.junit.jupiter.api.Test;

class GunBalanceValidateTest {
    @Test
    void emptyOverridesValid() {
        assertTrue(GunBalanceSchema.validate(new JsonObject()).result().isPresent());
    }

    @Test
    void unknownFieldFailsWithPath() {
        JsonObject bad = new JsonObject();
        bad.addProperty("unknown_field_xyz", 1);
        var result = GunBalanceSchema.validate(bad);
        assertTrue(result.error().isPresent());
        assertTrue(result.error().get().message().contains("gunBalance.unknown_field_xyz"));
    }

    @Test
    void wrongTypeFailsWithPath() {
        JsonObject bad = JsonParser.parseString("{\"rpm\": \"fast\"}").getAsJsonObject();
        var result = GunBalanceSchema.validate(bad);
        assertTrue(result.error().isPresent());
        assertTrue(result.error().get().message().contains("gunBalance.rpm"));
    }

    @Test
    void bodyPartOutOfRangeFailsWithPath() {
        JsonObject bad =
                JsonParser.parseString("{\"body_part_multipliers\": {\"head\": 99}}")
                        .getAsJsonObject();
        var result = GunBalanceSchema.validate(bad);
        assertTrue(result.error().isPresent());
        assertTrue(
                result.error().get().message().contains("gunBalance.body_part_multipliers.head"));
    }

    @Test
    void shippedGunpackDefaultsValidate() {
        // Catalog bounds must cover the shipped pack data (U13 conformance):
        // elitex vector45acp rpm, tacZ zero-pierce guns, elitex ray-gun armor_ignore.
        assertTrue(
                GunBalanceSchema.validate(
                                JsonParser.parseString("{\"rpm\": 1220}").getAsJsonObject())
                        .result()
                        .isPresent());
        assertTrue(
                GunBalanceSchema.validate(
                                JsonParser.parseString("{\"bullet\": {\"pierce\": 0}}")
                                        .getAsJsonObject())
                        .result()
                        .isPresent());
        assertTrue(
                GunBalanceSchema.validate(
                                JsonParser.parseString(
                                                "{\"bullet\": {\"extra_damage\":"
                                                        + " {\"armor_ignore\": 2.1}}}")
                                        .getAsJsonObject())
                        .result()
                        .isPresent());
    }

    @Test
    void widenedBoundsStillRejectGarbage() {
        assertTrue(
                GunBalanceSchema.validate(JsonParser.parseString("{\"rpm\": 0}").getAsJsonObject())
                        .error()
                        .isPresent());
        assertTrue(
                GunBalanceSchema.validate(
                                JsonParser.parseString("{\"rpm\": 1501}").getAsJsonObject())
                        .error()
                        .isPresent());
        assertTrue(
                GunBalanceSchema.validate(
                                JsonParser.parseString("{\"bullet\": {\"pierce\": -1}}")
                                        .getAsJsonObject())
                        .error()
                        .isPresent());
        assertTrue(
                GunBalanceSchema.validate(
                                JsonParser.parseString("{\"bullet\": {\"pierce\": 129}}")
                                        .getAsJsonObject())
                        .error()
                        .isPresent());
        assertTrue(
                GunBalanceSchema.validate(
                                JsonParser.parseString(
                                                "{\"bullet\": {\"extra_damage\":"
                                                        + " {\"armor_ignore\": 11}}}")
                                        .getAsJsonObject())
                        .error()
                        .isPresent());
    }

    @Test
    void nativeHeadshotMultiplierFieldsAreRejected() {
        var extra =
                GunBalanceSchema.validate(
                        JsonParser.parseString(
                                        "{\"bullet\": {\"extra_damage\":"
                                                + " {\"head_shot_multiplier\": 2}}}")
                                .getAsJsonObject());
        assertTrue(extra.error().isPresent());
        assertTrue(
                extra.error()
                        .get()
                        .message()
                        .contains("gunBalance.bullet.extra_damage.head_shot_multiplier"));

        var fireMode =
                GunBalanceSchema.validate(
                        JsonParser.parseString(
                                        "{\"fire_mode_adjust\": {\"semi\":"
                                                + " {\"head_shot_multiplier\": 0.25}}}")
                                .getAsJsonObject());
        assertTrue(fireMode.error().isPresent());
        assertTrue(
                fireMode.error()
                        .get()
                        .message()
                        .contains("gunBalance.fire_mode_adjust.*.head_shot_multiplier"));
    }

    @Test
    void codecRejectsBadOverrides() {
        JsonObject bad = new JsonObject();
        bad.addProperty("unknown_field_xyz", 1);
        var result = GunBalanceSchema.OVERRIDES_CODEC.parse(JsonOps.INSTANCE, bad);
        assertTrue(result.error().isPresent());
        assertTrue(result.error().get().message().contains("gunBalance.unknown_field_xyz"));
    }
}
