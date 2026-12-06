package net.vulkanmodnext.mixin;

import net.minecraft.client.renderer.RenderGlobal;
import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.entity.Entity;
import net.vulkanmodnext.client.ParticleCull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures the frame's terrain frustum so particles outside view can be skipped
 * before vertex generation.
 */
@Mixin(RenderGlobal.class)
public abstract class ParticleCullMixin {

    @Inject(method = "setupTerrain", at = @At("HEAD"))
    private void vulkanmodnext$captureCamera(
            Entity viewEntity,
            double partialTicks,
            ICamera camera,
            int frameCount,
            boolean playerSpectator,
            CallbackInfo ci) {
        ParticleCull.setCamera(camera);
    }
}
