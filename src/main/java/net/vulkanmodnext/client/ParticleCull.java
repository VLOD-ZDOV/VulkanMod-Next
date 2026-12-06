package net.vulkanmodnext.client;

import net.minecraft.client.particle.Particle;
import net.minecraft.client.renderer.culling.ICamera;

/**
 * Tracks the active world frustum for particle culling in both Vulkan and
 * OpenGL render paths.
 */
public final class ParticleCull {

    private static ICamera activeCamera;

    private ParticleCull() {
    }

    public static void setCamera(ICamera camera) {
        activeCamera = camera;
    }

    /** Returns {@code true} when {@code particle} should be drawn this frame. */
    public static boolean isVisible(Particle particle) {
        if (!VulkanConfig.isParticleFrustumCull() || activeCamera == null || particle == null) {
            return true;
        }
        return activeCamera.isBoundingBoxInFrustum(particle.getBoundingBox());
    }
}
