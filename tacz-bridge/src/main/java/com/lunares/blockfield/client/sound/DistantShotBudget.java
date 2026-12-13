package com.lunares.blockfield.client.sound;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Distant-report budget: the positional path bypasses TaCZ's per-key concurrency limit and
 * allocates a static source per report, so 20 automatic shooters would pin hundreds of the shared
 * 255 static sources and mute the listener's own reload/inspect. Total distant reports stay far
 * below the pool: when full, the farthest report drops (oldest wins ties), including the newcomer
 * itself when it is the farthest.
 *
 * <p>Pure in / pure out so the eviction order is unit-covered; the player maps instances.
 */
public final class DistantShotBudget {
    private DistantShotBudget() {}

    public record Claim(long seq, double distSqr) {}

    /**
     * Claims to drop so that {@code active + incoming} fits {@code cap}: farthest first, oldest
     * (lowest seq) breaks ties. The incoming claim may itself be dropped.
     */
    public static List<Claim> evictFor(List<Claim> active, Claim incoming, int cap) {
        var all = new ArrayList<>(active);
        all.add(incoming);
        var drop = new ArrayList<Claim>();
        var order =
                Comparator.comparingDouble(Claim::distSqr)
                        .thenComparing((a, b) -> Long.compare(b.seq(), a.seq()));
        while (all.size() > cap) {
            Claim worst = all.stream().max(order).orElseThrow();
            all.remove(worst);
            drop.add(worst);
        }
        return drop;
    }
}
