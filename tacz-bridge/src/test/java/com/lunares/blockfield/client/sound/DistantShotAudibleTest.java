package com.lunares.blockfield.client.sound;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class DistantShotAudibleTest {
    @Test
    void untrackedAlwaysPlays() {
        assertTrue(DistantShotPlayer.audible(false, 10.0, 64, false));
        assertTrue(DistantShotPlayer.audible(false, 94.0, 64, false));
        assertTrue(DistantShotPlayer.audible(false, 300.0, 64, false));
        // Near listener without the shooter entity: the native packet never reaches it.
        assertTrue(DistantShotPlayer.audible(false, 25.0, 39, true));
    }

    @Test
    void trackedInsideNativeRadiusDefersToNative() {
        assertFalse(DistantShotPlayer.audible(true, 10.0, 64, false));
        assertFalse(DistantShotPlayer.audible(true, 63.9, 64, false));
        assertFalse(DistantShotPlayer.audible(true, 10.0, 39, true));
        assertFalse(DistantShotPlayer.audible(true, 38.9, 39, true));
    }

    @Test
    void trackedAtOrPastNativeBoundaryPlays() {
        // Native uses a strict < compare on the shooter block position: at the boundary
        // the native packet does not cover the listener, so the supplement plays.
        assertTrue(DistantShotPlayer.audible(true, 64.0, 64, false));
        assertTrue(DistantShotPlayer.audible(true, 94.0, 64, false));
        assertTrue(DistantShotPlayer.audible(true, 200.0, 64, false));
        assertTrue(DistantShotPlayer.audible(true, 39.0, 39, true));
    }

    @Test
    void legacyPacketWithoutNativeRadiusKeepsOldCutoffs() {
        // Pre-fix servers omit the trailing native radius: fall back to 64/16 by sound.
        assertFalse(DistantShotPlayer.audible(true, 10.0, -1, false));
        assertTrue(DistantShotPlayer.audible(true, 94.0, -1, false));
        assertFalse(DistantShotPlayer.audible(true, 10.0, -1, true));
        assertTrue(DistantShotPlayer.audible(true, 94.0, -1, true));
    }
}

class DistantShotBudgetTest {
    private static List<DistantShotBudget.Claim> claims(double... dists) {
        var list = new ArrayList<DistantShotBudget.Claim>();
        for (int i = 0; i < dists.length; i++) {
            list.add(new DistantShotBudget.Claim(i + 1, dists[i] * dists[i]));
        }
        return list;
    }

    @Test
    void underCapAdmitsEverything() {
        var drop =
                DistantShotBudget.evictFor(
                        claims(94, 94), new DistantShotBudget.Claim(3, 94 * 94), 32);
        assertTrue(drop.isEmpty());
    }

    @Test
    void fullPoolDropsFarthestFirst() {
        var active = claims(20, 50, 94);
        var drop = DistantShotBudget.evictFor(active, new DistantShotBudget.Claim(4, 30 * 30), 3);
        assertEquals(List.of(new DistantShotBudget.Claim(3, 94 * 94)), drop);
    }

    @Test
    void farNewcomerIsDroppedInsteadOfEvictingNearer() {
        var active = claims(20, 50, 94);
        var far = new DistantShotBudget.Claim(4, 250 * 250);
        assertEquals(List.of(far), DistantShotBudget.evictFor(active, far, 3));
    }

    @Test
    void oldestWinsTies() {
        var active =
                List.of(
                        new DistantShotBudget.Claim(1, 94 * 94),
                        new DistantShotBudget.Claim(2, 94 * 94),
                        new DistantShotBudget.Claim(3, 10 * 10));
        var drop =
                DistantShotBudget.evictFor(
                        new ArrayList<>(active), new DistantShotBudget.Claim(4, 10 * 10), 3);
        assertEquals(List.of(new DistantShotBudget.Claim(1, 94 * 94)), drop);
    }
}
