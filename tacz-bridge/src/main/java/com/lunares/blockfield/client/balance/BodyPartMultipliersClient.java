package com.lunares.blockfield.client.balance;

import com.lunares.blockfield.network.packet.BodyPartMultipliersS2CPacket;
import com.lunares.blockfield.network.packet.BodyPartMultipliersS2CPacket.Multipliers;
import com.tacz.guns.api.item.IGun;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/**
 * Client-side cache of server-synced absolute body-part multipliers for TaCZ tooltips and the refit
 * screen. Falls back to firearm code defaults when a weapon has no server override or before sync.
 */
public final class BodyPartMultipliersClient {
    private static volatile Map<ResourceLocation, Multipliers> synced = Map.of();

    private BodyPartMultipliersClient() {}

    public static void apply(BodyPartMultipliersS2CPacket packet) {
        if (packet == null || !packet.valid()) return;
        synced = packet.weapons();
    }

    public static void reset() {
        synced = Map.of();
    }

    public static Multipliers forWeapon(ResourceLocation weapon) {
        if (weapon != null) {
            Multipliers configured = synced.get(weapon);
            if (configured != null) return configured;
        }
        return Multipliers.defaults(weapon);
    }

    public static String formatForWeapon(ResourceLocation weapon) {
        return format(forWeapon(weapon));
    }

    public static String formatForItem(ItemStack stack) {
        if (stack != null && !stack.isEmpty()) {
            IGun gun = IGun.getIGunOrNull(stack);
            if (gun != null) return formatForWeapon(gun.getGunId(stack));
        }
        return format(
                Multipliers.defaults(ResourceLocation.fromNamespaceAndPath("tacz", "default")));
    }

    static String format(Multipliers m) {
        StringBuilder out = new StringBuilder(64);
        out.append(tr("blockfield.weapon.body.head", "Head x%s", fmtNum(m.head())));
        out.append(" · ")
                .append(tr("blockfield.weapon.body.torso", "Torso x%s", fmtNum(m.torso())));
        if (Math.abs(m.leftArm() - m.rightArm()) < 1e-4f) {
            out.append(" · ")
                    .append(tr("blockfield.weapon.body.arms", "Arms x%s", fmtNum(m.leftArm())));
        } else {
            out.append(" · ")
                    .append(
                            tr(
                                    "blockfield.weapon.body.left_arm",
                                    "L. arm x%s",
                                    fmtNum(m.leftArm())))
                    .append(" · ")
                    .append(
                            tr(
                                    "blockfield.weapon.body.right_arm",
                                    "R. arm x%s",
                                    fmtNum(m.rightArm())));
        }
        if (Math.abs(m.leftLeg() - m.rightLeg()) < 1e-4f) {
            out.append(" · ")
                    .append(tr("blockfield.weapon.body.legs", "Legs x%s", fmtNum(m.leftLeg())));
        } else {
            out.append(" · ")
                    .append(
                            tr(
                                    "blockfield.weapon.body.left_leg",
                                    "L. leg x%s",
                                    fmtNum(m.leftLeg())))
                    .append(" · ")
                    .append(
                            tr(
                                    "blockfield.weapon.body.right_leg",
                                    "R. leg x%s",
                                    fmtNum(m.rightLeg())));
        }
        return out.toString();
    }

    private static String tr(String key, String fallback, Object... args) {
        return net.minecraft.network.chat.Component.translatableWithFallback(key, fallback, args)
                .getString();
    }

    private static String fmtNum(float value) {
        double rounded = Math.round((double) value * 1000.0) / 1000.0;
        if (rounded == 0.0) return "0";
        java.math.BigDecimal decimal = java.math.BigDecimal.valueOf(rounded).stripTrailingZeros();
        return decimal.scale() <= 0
                ? Long.toString(decimal.longValueExact())
                : decimal.toPlainString();
    }
}
