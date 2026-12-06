package net.vulkanmodnext.mixin;

import net.minecraft.client.renderer.GlStateManager;
import net.vulkanmodnext.client.GlMatrixMirror;
import net.vulkanmodnext.client.GlTextureMirror;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.FloatBuffer;

/**
 * Watches every change to the model-view matrix, and makes none.
 *
 * The alternative is asking the driver where a bone is, which was measured at
 * about two and a half microseconds and, at a few hundred bones a frame, at
 * most of a millisecond — against a whole Vulkan terrain pass of a third of
 * one. Every one of these calls is a handful of multiplications; doing them
 * twice costs a fraction of what asking the answer back does.
 *
 * These are the busiest methods in the client, so each hook is a single static
 * call that returns immediately when nothing is watching.
 */
@Mixin(GlStateManager.class)
public abstract class GlMatrixMixin {

    /**
     * Which picture is about to be stretched over the next model.
     *
     * Here rather than in a mixin of its own because it is the same class, the
     * same shape of hook and the same reason: these are the busiest methods in
     * the client, and the alternative is asking the driver.
     */
    @Inject(method = "setActiveTexture", at = @At("HEAD"))
    private static void vulkanmodnext$activeTexture(int texture, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlTextureMirror.setActiveTexture(texture);
    }

    @Inject(method = "bindTexture", at = @At("HEAD"))
    private static void vulkanmodnext$bindTexture(int texture, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlTextureMirror.bindTexture(texture);
    }

    @Inject(method = "color(FFFF)V", at = @At("HEAD"))
    private static void vulkanmodnext$color4(float r, float g, float b, float a, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlTextureMirror.color(r, g, b, a);
    }

    @Inject(method = "color(FFF)V", at = @At("HEAD"))
    private static void vulkanmodnext$color3(float r, float g, float b, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlTextureMirror.color(r, g, b, 1.0f);
    }

    @Inject(method = "matrixMode", at = @At("HEAD"))
    private static void vulkanmodnext$matrixMode(int mode, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.setMode(mode);
    }

    @Inject(method = "pushMatrix", at = @At("HEAD"))
    private static void vulkanmodnext$push(CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.push();
    }

    @Inject(method = "popMatrix", at = @At("HEAD"))
    private static void vulkanmodnext$pop(CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.pop();
    }

    @Inject(method = "loadIdentity", at = @At("HEAD"))
    private static void vulkanmodnext$identity(CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.loadIdentity();
    }

    @Inject(method = "translate(FFF)V", at = @At("HEAD"))
    private static void vulkanmodnext$translateF(float x, float y, float z, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.translate(x, y, z);
    }

    @Inject(method = "translate(DDD)V", at = @At("HEAD"))
    private static void vulkanmodnext$translateD(double x, double y, double z, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.translate(x, y, z);
    }

    @Inject(method = "scale(FFF)V", at = @At("HEAD"))
    private static void vulkanmodnext$scaleF(float x, float y, float z, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.scale(x, y, z);
    }

    @Inject(method = "scale(DDD)V", at = @At("HEAD"))
    private static void vulkanmodnext$scaleD(double x, double y, double z, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.scale(x, y, z);
    }

    @Inject(method = "rotate(FFFF)V", at = @At("HEAD"))
    private static void vulkanmodnext$rotate(float angle, float x, float y, float z,
                                            CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.rotate(angle, x, y, z);
    }

    @Inject(method = "multMatrix", at = @At("HEAD"))
    private static void vulkanmodnext$multiply(FloatBuffer matrix, CallbackInfo ci) {
        if (!GlMatrixMirror.isTracking()) {
            return;
        }
        GlMatrixMirror.multiply(matrix);
    }
}
