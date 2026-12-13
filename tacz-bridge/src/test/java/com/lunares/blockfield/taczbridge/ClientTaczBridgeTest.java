package com.lunares.blockfield.taczbridge;

import static org.junit.jupiter.api.Assertions.*;

import com.alrex.parcool.common.action.BehaviorEnforcer;
import com.lunares.blockfield.client.animation.RemoteParCoolPresentation;
import com.tacz.guns.api.client.animation.ObjectAnimation;
import com.tacz.guns.api.client.animation.ObjectAnimationRunner;
import com.tacz.guns.client.model.bedrock.BedrockPart;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

class ClientTaczBridgeTest {
    @Test
    void silhouetteRestPoseDoesNotCaptureOrAlterLiveWeaponAnimation() {
        var root = new BedrockPart("root");
        var magazine = new BedrockPart("additional_magazine");
        root.addChild(magazine);
        root.offsetX = 2;
        root.offsetY = -3;
        root.offsetZ = 4;
        root.xScale = 0.5f;
        root.additionalQuaternion.rotateY(0.4f);
        var rotation = new Quaternionf(root.additionalQuaternion);
        assertThrows(
                IllegalStateException.class,
                () ->
                        ClientTaczBridgeImpl.restPose(
                                List.of(root),
                                () -> {
                                    assertEquals(0, root.offsetX);
                                    assertEquals(0, root.offsetY);
                                    assertEquals(0, root.offsetZ);
                                    assertEquals(1, root.xScale);
                                    assertEquals(new Quaternionf(), root.additionalQuaternion);
                                    assertFalse(magazine.visible);
                                    root.visible = false;
                                    throw new IllegalStateException("offscreen render failed");
                                }));
        assertEquals(2, root.offsetX);
        assertEquals(-3, root.offsetY);
        assertEquals(4, root.offsetZ);
        assertEquals(0.5f, root.xScale);
        assertEquals(rotation, root.additionalQuaternion);
        assertTrue(root.visible);
        assertTrue(magazine.visible);
    }

    @Test
    void reloadFillUsesEachClipClockAndIncomingTransitionButNotShellSegments() {
        var tactical = reloadRunner("reload_tactical", 4);
        tactical.setProgressNs(1_000_000_000L);
        assertEquals(0.25f, ClientTaczBridgeImpl.reloadProgress(tactical));
        tactical.pause();
        assertEquals(0.25f, ClientTaczBridgeImpl.reloadProgress(tactical));
        var empty = reloadRunner("reload_empty", 6);
        empty.setProgressNs(3_000_000_000L);
        assertEquals(0.5f, ClientTaczBridgeImpl.reloadProgress(empty));
        var idle = reloadRunner("idle", 4);
        idle.transition(empty, 100_000_000);
        assertEquals(0.5f, ClientTaczBridgeImpl.reloadProgress(idle));
        idle.stopTransition();
        assertEquals(-1f, ClientTaczBridgeImpl.reloadProgress(idle));
        var intro = reloadRunner("reload_intro_empty", 1);
        intro.setProgressNs(900_000_000);
        intro.transition(empty, 100_000_000);
        assertEquals(0.5f, ClientTaczBridgeImpl.reloadProgress(intro));
        for (String name :
                new String[] {
                    "reload_intro_empty",
                    "reload_empty_intro",
                    "reload_start",
                    "reload_loop_2",
                    "reload_end",
                    "reload_finish"
                }) {
            var segment = reloadRunner(name, 1);
            segment.setProgressNs(500_000_000);
            assertTrue(ClientTaczBridgeImpl.activeReloadClip(segment), name);
            assertEquals(-1f, ClientTaczBridgeImpl.reloadProgress(segment), name);
        }
        empty.getAnimation().playType = ObjectAnimation.PlayType.LOOP;
        assertEquals(-1f, ClientTaczBridgeImpl.reloadProgress(empty));
        tactical.hold();
        assertEquals(-1f, ClientTaczBridgeImpl.reloadProgress(tactical));
    }

    @Test
    void reloadClipIncludesTransitionsButExcludesCompletedOrUnstartedRunners() {
        var reload = new ObjectAnimationRunner(new ObjectAnimation("reload_empty") {});
        var idle = new ObjectAnimationRunner(new ObjectAnimation("idle") {});
        assertFalse(ClientTaczBridgeImpl.activeReloadClip(null));
        assertFalse(ClientTaczBridgeImpl.activeReloadClip(reload));
        reload.run();
        assertTrue(ClientTaczBridgeImpl.activeReloadClip(reload));
        reload.pause();
        assertTrue(ClientTaczBridgeImpl.activeReloadClip(reload));
        reload.hold();
        assertFalse(ClientTaczBridgeImpl.activeReloadClip(reload));
        reload.reset();
        reload.run();
        idle.transition(reload, 100_000_000);
        assertTrue(ClientTaczBridgeImpl.activeReloadClip(idle));
        idle.stopTransition();
        assertFalse(ClientTaczBridgeImpl.activeReloadClip(idle));
        reload.stop();
        assertFalse(ClientTaczBridgeImpl.activeReloadClip(reload));
    }

    @Test
    void remoteParCoolPresentationPutOnlyWrapsLayoutDrift() throws Exception {
        var put =
                RemoteParCoolPresentation.class.getDeclaredMethod(
                        "put", Object.class, String.class, Object.class);
        put.setAccessible(true);

        var npe =
                assertThrows(InvocationTargetException.class, () -> put.invoke(null, null, "x", 1));
        assertInstanceOf(
                NullPointerException.class,
                npe.getCause(),
                "null target must propagate NullPointerException instead of layout-drift IllegalStateException");

        var missing =
                assertThrows(
                        InvocationTargetException.class,
                        () -> put.invoke(null, new Object(), "noSuchField", 1));
        assertInstanceOf(IllegalStateException.class, missing.getCause());
        assertTrue(
                missing.getCause()
                        .getMessage()
                        .contains("Pinned ParCool animation layout changed: noSuchField"));
    }

    @Test
    void exhaustionSprintCancelEvictsWhenLocalPlayerChangesAcrossDimension() {
        Object oldPlayer = new Object();
        Object newPlayer = new Object();
        AtomicReference<Object> activePlayer = new AtomicReference<>(oldPlayer);
        AtomicBoolean oldStillExhausted = new AtomicBoolean(true);

        BehaviorEnforcer enforcer = new BehaviorEnforcer();
        enforcer.addMarkerCancellingSprint(
                BehaviorEnforcer.newID(),
                () -> oldPlayer == activePlayer.get() && oldStillExhausted.get());

        assertTrue(enforcer.cancelSprint());
        activePlayer.set(newPlayer);
        assertFalse(enforcer.cancelSprint());
    }

    private static ObjectAnimationRunner reloadRunner(String name, float duration) {
        var runner =
                new ObjectAnimationRunner(
                        new ObjectAnimation(name) {
                            @Override
                            public float getMaxEndTimeS() {
                                return duration;
                            }
                        });
        runner.run();
        return runner;
    }
}
