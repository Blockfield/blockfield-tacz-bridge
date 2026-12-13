package com.lunares.blockfield.client.tacz;

import com.lunares.blockfield.common.bridge.BlockfieldClientBridges;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.tacz.guns.client.renderer.entity.EntityBulletRenderer;
import com.tacz.guns.client.resource.InternalAssetLoader;
import com.tacz.guns.config.client.RenderConfig;
import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * First-person tracer near-segment: a short thin beam from the gun's visible muzzle converging onto
 * the real bullet path.
 *
 * <p>Native TaCZ centers its streak on the bullet with length {@code min(0.85*|v|, 0.8*dist(eye,
 * bullet))} and skips it while the bullet is young and close; with our eye-spawned bullets ({@code
 * EffectiveEyeSpawn}) the length is ~0 at spawn, so the streak only pops in downrange and never
 * visibly leaves the muzzle. This adds the missing near segment only: the beam is clamped to {@link
 * FirstPersonTracerBeam#MAX_BEAM_METRES}, uses a fixed world width (never scaled by bullet
 * distance), and fades out, while the native streak takes over downrange. Render-only: hitreg and
 * bullet physics untouched.
 */
@Mixin(value = EntityBulletRenderer.class, remap = false)
public abstract class FirstPersonTracerBeamMixin {
    /** The server announces every tracer bullet: {@link ServerTracers} draws it instead. */
    @Inject(method = "renderTracerAmmo", at = @At("HEAD"), cancellable = true, remap = false)
    private void blockfield$serverTracer(
            EntityKineticBullet bullet,
            float[] tracerColor,
            float partialTicks,
            PoseStack poseStack,
            int packedLight,
            CallbackInfo ci) {
        if (BlockfieldClientBridges.host().serverTracersReplaceNative()) ci.cancel();
    }

    @Inject(method = "render", at = @At("HEAD"), remap = false)
    private void blockfield$tracerBeam(
            EntityKineticBullet bullet,
            float yaw,
            float partialTick,
            PoseStack matrices,
            MultiBufferSource buffers,
            int light,
            CallbackInfo ci) {
        if (!RenderConfig.FIRST_PERSON_BULLET_TRACER_ENABLE.get()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !mc.options.getCameraType().isFirstPerson()) {
            return;
        }
        if (bullet.getOwner() != mc.player) {
            return;
        }
        if (!bullet.isTracerAmmo() || BlockfieldClientBridges.host().serverTracersReplaceNative()) {
            return;
        }

        Camera camera = mc.gameRenderer.getMainCamera();
        Vec3 camPos = camera.getPosition();
        Vec3 look = new Vec3(camera.getLookVector());
        Vec3 right = new Vec3(camera.getLeftVector()).scale(-1.0);
        Vec3 muzzle = BlockfieldClientBridges.host().serverTracerMuzzle(mc, camera);

        Vec3 bulletPos = bullet.getPosition(partialTick);
        Vec3 span = bulletPos.subtract(muzzle);
        double length = span.length();
        if (length < 1e-6) {
            return;
        }
        Vec3 axis = span.normalize();
        if (!BlockfieldClientBridges.host()
                .shouldDrawFirstPersonTracer(length, axis.dot(look), bullet.tickCount)) {
            return;
        }
        Vec3 front = BlockfieldClientBridges.host().firstPersonTracerFront(muzzle, bulletPos);

        Vec3 side = axis.cross(look);
        if (side.lengthSqr() < 1e-6) {
            side = right;
        }
        side = side.normalize();

        float alphaFront =
                BlockfieldClientBridges.host().firstPersonTracerAlpha(front.distanceTo(muzzle));
        Vec3 eye = mc.player.getEyePosition(partialTick);
        float half =
                BlockfieldClientBridges.host()
                        .firstPersonTracerHalfWidth(
                                bullet.getTracerSizeOverride(), bulletPos.distanceTo(eye));
        float[] colors = tracerColors(bullet);

        var last = matrices.last();
        // The dispatcher pre-translates the entry matrix to the bullet (or leaves identity at
        // spawn): anchor the camera-relative endpoints to the actual matrix base so the beam
        // spans muzzle->bullet in either case.
        var poseMat = last.pose();
        Vec3 base = new Vec3(poseMat.m30(), poseMat.m31(), poseMat.m32());
        Vec3 rear = muzzle.subtract(camPos).subtract(base);
        Vec3 frontRel = front.subtract(camPos).subtract(base);
        // The client first sees a dedicated-server bullet a tick after spawn, already 10+ m out
        // at rifle velocity, so keying one alpha off the full bullet distance would pin the whole
        // beam dim: the rear (muzzle end) always starts bright and fades along the segment.
        Vec3 normal = axis.cross(side).normalize();
        // Same layer the native streak uses: the glint-style swirl stays bright at range where a
        // plain translucent quad washes out.
        var buffer =
                buffers.getBuffer(
                        RenderType.energySwirl(InternalAssetLoader.DEFAULT_BULLET_TEXTURE, 15, 15));
        quad(
                last,
                buffer,
                rear,
                frontRel,
                side,
                half,
                normal,
                colors[0],
                colors[1],
                colors[2],
                BlockfieldClientBridges.host().firstPersonTracerAlphaNear(),
                alphaFront);
        quad(
                last,
                buffer,
                frontRel,
                rear,
                side,
                half,
                normal.scale(-1),
                colors[0],
                colors[1],
                colors[2],
                alphaFront,
                BlockfieldClientBridges.host().firstPersonTracerAlphaNear());
    }

    private static float[] tracerColors(EntityKineticBullet bullet) {
        return BlockfieldClientBridges.host()
                .serverTracerColors(
                        bullet.getTracerColorOverride().orElse(null),
                        bullet.getGunDisplayId(),
                        bullet.getGunId(),
                        bullet.getAmmoId());
    }

    private static void quad(
            PoseStack.Pose last,
            VertexConsumer buffer,
            Vec3 from,
            Vec3 to,
            Vec3 side,
            float half,
            Vec3 normal,
            float r,
            float g,
            float b,
            float alphaFrom,
            float alphaTo) {
        float nx = (float) normal.x;
        float ny = (float) normal.y;
        float nz = (float) normal.z;
        buffer.addVertex(
                        last,
                        (float) (from.x + side.x * half),
                        (float) (from.y + side.y * half),
                        (float) (from.z + side.z * half))
                .setColor(r, g, b, alphaFrom)
                .setUv(0.0f, 0.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(LightTexture.FULL_BRIGHT)
                .setNormal(last, nx, ny, nz);
        buffer.addVertex(
                        last,
                        (float) (from.x - side.x * half),
                        (float) (from.y - side.y * half),
                        (float) (from.z - side.z * half))
                .setColor(r, g, b, alphaFrom)
                .setUv(0.0f, 1.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(LightTexture.FULL_BRIGHT)
                .setNormal(last, nx, ny, nz);
        buffer.addVertex(
                        last,
                        (float) (to.x - side.x * half),
                        (float) (to.y - side.y * half),
                        (float) (to.z - side.z * half))
                .setColor(r, g, b, alphaTo)
                .setUv(1.0f, 1.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(LightTexture.FULL_BRIGHT)
                .setNormal(last, nx, ny, nz);
        buffer.addVertex(
                        last,
                        (float) (to.x + side.x * half),
                        (float) (to.y + side.y * half),
                        (float) (to.z + side.z * half))
                .setColor(r, g, b, alphaTo)
                .setUv(1.0f, 0.0f)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(LightTexture.FULL_BRIGHT)
                .setNormal(last, nx, ny, nz);
    }
}
