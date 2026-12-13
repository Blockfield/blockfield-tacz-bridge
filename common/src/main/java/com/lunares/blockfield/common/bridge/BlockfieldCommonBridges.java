// SPDX-License-Identifier: MIT
package com.lunares.blockfield.common.bridge;

import java.util.Objects;
import java.util.ServiceLoader;

/**
 * Service registry decoupling ARR {@code blockfield-common} / {@code blockfield-client} from the
 * GPL {@code blockfield-tacz-bridge} module. Implementations are discovered automatically via
 * {@link ServiceLoader} when the bridge jar is present, and can also be overridden explicitly in
 * tests or mod entrypoints.
 */
public final class BlockfieldCommonBridges {
    private static volatile CommonTaczBridge commonTacz;
    private static volatile CommonParCoolBridge commonParCool;

    private BlockfieldCommonBridges() {}

    public static CommonTaczBridge tacz() {
        CommonTaczBridge current = commonTacz;
        if (current != null) return current;
        synchronized (BlockfieldCommonBridges.class) {
            if (commonTacz == null) {
                commonTacz = loadFirst(CommonTaczBridge.class, CommonTaczBridge.NOOP);
            }
            return commonTacz;
        }
    }

    public static CommonParCoolBridge parCool() {
        CommonParCoolBridge current = commonParCool;
        if (current != null) return current;
        synchronized (BlockfieldCommonBridges.class) {
            if (commonParCool == null) {
                commonParCool = loadFirst(CommonParCoolBridge.class, CommonParCoolBridge.NOOP);
            }
            return commonParCool;
        }
    }

    public static void registerCommonTacz(CommonTaczBridge bridge) {
        commonTacz = Objects.requireNonNull(bridge, "bridge");
    }

    public static void registerCommonParCool(CommonParCoolBridge bridge) {
        commonParCool = Objects.requireNonNull(bridge, "bridge");
    }

    static <T> T loadFirst(Class<T> type, T fallback) {
        for (T provider : ServiceLoader.load(type, type.getClassLoader())) {
            return provider;
        }
        return fallback;
    }
}
