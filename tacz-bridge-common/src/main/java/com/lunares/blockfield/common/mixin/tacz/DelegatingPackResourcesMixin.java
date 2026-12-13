package com.lunares.blockfield.common.mixin.tacz;

import com.lunares.blockfield.common.compat.tacz.GunPackOverlay;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.IoSupplier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Serves exported official gun packs ({@code tacz_default_gun}, {@code elitex_quality_guns}) with
 * Blockfield's recipes applied in memory (T-504, T-505). TaCZ runs on intermediary in the game,
 * hence the intermediary names of the vanilla overrides (method_14405 getResource, method_14408
 * listResources).
 */
@Mixin(targets = "cn.sh1rocu.tacz.util.forge.DelegatingPackResources", remap = false)
public abstract class DelegatingPackResourcesMixin {
    @Shadow @Final private List<PackResources> delegates;

    @Unique private Map<PackResources, GunPackOverlay> blockfield$overlays = Map.of();

    @Inject(method = "<init>", at = @At("TAIL"))
    private void blockfield$findGunPackOverlays(CallbackInfo ci) {
        Map<PackResources, GunPackOverlay> found = new HashMap<>();
        for (PackResources pack : delegates) {
            GunPackOverlay overlay = GunPackOverlay.of(pack);
            if (overlay != null) found.put(pack, overlay);
        }
        if (!found.isEmpty()) blockfield$overlays = Map.copyOf(found);
    }

    @Inject(method = "method_14405", at = @At("HEAD"), cancellable = true)
    private void blockfield$patchedResource(
            PackType type,
            ResourceLocation location,
            CallbackInfoReturnable<IoSupplier<InputStream>> cir) {
        if (blockfield$overlays.isEmpty()) return;
        boolean relevant = false;
        for (GunPackOverlay overlay : blockfield$overlays.values()) {
            if (overlay.namespace().equals(location.getNamespace())) {
                relevant = true;
                break;
            }
        }
        if (!relevant) return;
        // Preserve delegate priority while letting overlays hide, rename, add or patch files.
        for (PackResources pack : delegates) {
            GunPackOverlay overlay = blockfield$overlays.get(pack);
            IoSupplier<InputStream> found;
            if (overlay != null) {
                found = overlay.getResource(type, location);
            } else {
                if (!pack.getNamespaces(type).contains(location.getNamespace())) continue;
                found = pack.getResource(type, location);
            }
            if (found != null) {
                cir.setReturnValue(found);
                return;
            }
        }
        cir.setReturnValue(null);
    }

    @Inject(method = "method_14408", at = @At("HEAD"), cancellable = true)
    private void blockfield$patchedListing(
            PackType type,
            String namespace,
            String path,
            PackResources.ResourceOutput output,
            CallbackInfo ci) {
        if (blockfield$overlays.isEmpty()) return;
        for (PackResources pack : delegates) {
            GunPackOverlay overlay = blockfield$overlays.get(pack);
            if (overlay != null) {
                overlay.listResources(type, namespace, path, output);
            } else {
                pack.listResources(type, namespace, path, output);
            }
        }
        ci.cancel();
    }
}
