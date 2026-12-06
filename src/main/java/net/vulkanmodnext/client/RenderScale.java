package net.vulkanmodnext.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.shader.Framebuffer;
import net.vulkanmodnext.mixin.MinecraftAccessor;
import org.lwjgl.opengl.GL11;

/**
 * Renders the 3D world into a scaled framebuffer while keeping HUD, chat and menus at native resolution.
 */
public final class RenderScale {

    private static Framebuffer worldFbo;
    private static int fboW;
    private static int fboH;
    private static boolean activeThisFrame;
    private static Framebuffer nativeFbo;
    private static int nativeW;
    private static int nativeH;

    private RenderScale() {
    }

    public static void beginWorld(Minecraft mc) {
        activeThisFrame = false;
        if (mc == null) {
            return;
        }
        int scale = VulkanConfig.getRenderScale();
        if (scale >= 100 || !OpenGlHelper.isFramebufferEnabled() || mc.gameSettings.anaglyph
                || mc.displayWidth <= 0 || mc.displayHeight <= 0) {
            destroy();
            return;
        }
        int scaledW = Math.max(1, (mc.displayWidth * scale) / 100);
        int scaledH = Math.max(1, (mc.displayHeight * scale) / 100);
        if (scaledW >= mc.displayWidth && scaledH >= mc.displayHeight) {
            destroy();
            return;
        }
        Framebuffer mainFbo = mc.getFramebuffer();
        if (mainFbo == null || mainFbo == worldFbo) {
            return;
        }
        if (worldFbo == null || fboW != scaledW || fboH != scaledH) {
            destroy();
            worldFbo = new Framebuffer(scaledW, scaledH, true);
            worldFbo.setFramebufferFilter(GL11.GL_LINEAR);
            fboW = scaledW;
            fboH = scaledH;
        }
        HdrFrame.ensureTarget(worldFbo);
        nativeFbo = mainFbo;
        nativeW = mc.displayWidth;
        nativeH = mc.displayHeight;
        ((MinecraftAccessor) mc).vulkanmodnext$setFramebuffer(worldFbo);
        mc.displayWidth = scaledW;
        mc.displayHeight = scaledH;
        worldFbo.bindFramebuffer(true);
        activeThisFrame = true;
    }

    public static void endWorld(Minecraft mc) {
        if (!activeThisFrame || mc == null) {
            return;
        }
        activeThisFrame = false;
        ((MinecraftAccessor) mc).vulkanmodnext$setFramebuffer(nativeFbo);
        mc.displayWidth = nativeW;
        mc.displayHeight = nativeH;
        nativeFbo.bindFramebuffer(true);
        worldFbo.setFramebufferFilter(GL11.GL_LINEAR);
        worldFbo.framebufferRenderExt(nativeW, nativeH, true);
        GlStateManager.enableDepth();
        nativeFbo.bindFramebuffer(true);
        nativeFbo = null;
    }

    public static void destroy() {
        if (worldFbo != null) {
            SharedDepth.releaseFor(worldFbo);
            worldFbo.deleteFramebuffer();
            worldFbo = null;
            fboW = 0;
            fboH = 0;
        }
    }
}
