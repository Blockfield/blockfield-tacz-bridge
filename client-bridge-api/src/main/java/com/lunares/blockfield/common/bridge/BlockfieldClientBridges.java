// SPDX-License-Identifier: MIT
package com.lunares.blockfield.common.bridge;

import java.util.Objects;
import java.util.ServiceLoader;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;

/**
 * Discovery and registration hub for client-side GPL bridge services ({@code
 * blockfield_tacz_bridge}) and reverse host callbacks ({@code blockfield} ARR client).
 */
@Environment(EnvType.CLIENT)
public final class BlockfieldClientBridges {
    private static volatile ClientTaczBridge tacz;
    private static volatile ClientParCoolBridge parCool;
    private static volatile BedrockAnimBridge bedrockAnim;
    private static volatile ClientBridgeHost host;

    private BlockfieldClientBridges() {}

    public static ClientTaczBridge tacz() {
        ClientTaczBridge current = tacz;
        if (current != null) return current;
        synchronized (BlockfieldClientBridges.class) {
            if (tacz == null) {
                tacz =
                        ServiceLoader.load(
                                        ClientTaczBridge.class,
                                        BlockfieldClientBridges.class.getClassLoader())
                                .findFirst()
                                .orElse(ClientTaczBridge.NOOP);
            }
            return tacz;
        }
    }

    public static ClientParCoolBridge parCool() {
        ClientParCoolBridge current = parCool;
        if (current != null) return current;
        synchronized (BlockfieldClientBridges.class) {
            if (parCool == null) {
                parCool =
                        ServiceLoader.load(
                                        ClientParCoolBridge.class,
                                        BlockfieldClientBridges.class.getClassLoader())
                                .findFirst()
                                .orElse(ClientParCoolBridge.NOOP);
            }
            return parCool;
        }
    }

    public static BedrockAnimBridge bedrockAnim() {
        BedrockAnimBridge current = bedrockAnim;
        if (current != null) return current;
        synchronized (BlockfieldClientBridges.class) {
            if (bedrockAnim == null) {
                bedrockAnim =
                        ServiceLoader.load(
                                        BedrockAnimBridge.class,
                                        BlockfieldClientBridges.class.getClassLoader())
                                .findFirst()
                                .orElse(BedrockAnimBridge.NOOP);
            }
            return bedrockAnim;
        }
    }

    public static ClientBridgeHost host() {
        ClientBridgeHost current = host;
        if (current != null) return current;
        synchronized (BlockfieldClientBridges.class) {
            if (host == null) {
                host =
                        ServiceLoader.load(
                                        ClientBridgeHost.class,
                                        BlockfieldClientBridges.class.getClassLoader())
                                .findFirst()
                                .orElse(ClientBridgeHost.NOOP);
            }
            return host;
        }
    }

    public static void registerHost(ClientBridgeHost implementation) {
        host = Objects.requireNonNull(implementation, "implementation");
    }

    public static void resetHost() {
        host = null;
    }
}
