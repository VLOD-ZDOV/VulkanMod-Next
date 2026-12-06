package net.vulkanmodnext.mixin;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleManager;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.entity.Entity;
import net.vulkanmodnext.client.ParticleCull;
import net.vulkanmodnext.client.ParticleHooks;
import net.vulkanmodnext.client.VulkanConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayDeque;
import java.util.Queue;

/**
 * Sends the world's particles to Vulkan instead of to OpenGL, and applies
 * configured particle cap and frustum culling across both paths.
 *
 * All or nothing per frame, and at the head of the method rather than around
 * the draw inside it: the six queues are one unit of work, and taking half of
 * them would put half the particles under the water surface and half over it.
 * The hook declines for the whole frame whenever the Vulkan path is not
 * available, and the game's own loop then runs untouched.
 */
@Mixin(ParticleManager.class)
public abstract class ParticleRenderMixin {

    @Shadow
    private ArrayDeque<Particle>[][] fxLayers;

    @Shadow
    private Queue<Particle> queue;

    @Inject(method = "addEffect", at = @At("HEAD"), cancellable = true)
    private void vulkanmodnext$capParticles(Particle effect, CallbackInfo ci) {
        int cap = VulkanConfig.getMaxParticles();
        if (cap <= 0 || effect == null) {
            return;
        }
        int total = this.queue != null ? this.queue.size() : 0;
        if (this.fxLayers != null) {
            for (int i = 0; i < this.fxLayers.length; i++) {
                ArrayDeque<Particle>[] layer = this.fxLayers[i];
                if (layer == null) {
                    continue;
                }
                for (int j = 0; j < layer.length; j++) {
                    if (layer[j] != null) {
                        total += layer[j].size();
                    }
                }
            }
        }
        if (total >= cap) {
            ci.cancel();
        }
    }

    @Inject(method = "renderParticles", at = @At("HEAD"), cancellable = true)
    private void vulkanmodnext$drawInVulkan(Entity viewer, float partialTicks, CallbackInfo ci) {
        if (ParticleHooks.render(this.fxLayers, viewer, partialTicks)) {
            ci.cancel();
        }
    }

    @Redirect(
            method = "renderParticles",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/particle/Particle;renderParticle(Lnet/minecraft/client/renderer/BufferBuilder;Lnet/minecraft/entity/Entity;FFFFFF)V"))
    private void vulkanmodnext$cullVanillaParticle(
            Particle particle,
            BufferBuilder buffer,
            Entity entity,
            float partialTicks,
            float rotationX,
            float rotationZ,
            float rotationYZ,
            float rotationXY,
            float rotationXZ) {
        if (ParticleCull.isVisible(particle)) {
            particle.renderParticle(buffer, entity, partialTicks,
                    rotationX, rotationZ, rotationYZ, rotationXY, rotationXZ);
        }
    }
}
