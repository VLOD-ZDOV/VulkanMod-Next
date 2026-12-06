package net.vulkanmodnext.client;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.MainWindow;
import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.GraphicsFanciness;
import net.minecraft.client.shader.Framebuffer;
import net.vulkanmodnext.mixin.MainWindowAccess;
import net.vulkanmodnext.mixin.MinecraftAccess;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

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

    static boolean isFabulous(Minecraft mc) {
        return mc != null && mc.options != null
                && mc.options.graphicsMode == GraphicsFanciness.FABULOUS;
    }

    public static void beginWorld(Minecraft mc) {
        activeThisFrame = false;
        if (mc == null || mc.getWindow() == null) {
            return;
        }
        int scale = VulkanConfig.get("renderScale");
        MainWindow window = mc.getWindow();
        int width = window.getWidth();
        int height = window.getHeight();
        if (scale >= 100 || isFabulous(mc) || width <= 0 || height <= 0) {
            destroy();
            return;
        }
        int scaledW = Math.max(1, (width * scale) / 100);
        int scaledH = Math.max(1, (height * scale) / 100);
        if (scaledW >= width && scaledH >= height) {
            destroy();
            return;
        }
        Framebuffer mainFbo = mc.getMainRenderTarget();
        if (mainFbo == null || mainFbo == worldFbo) {
            return;
        }
        if (worldFbo == null || fboW != scaledW || fboH != scaledH) {
            destroy();
            worldFbo = new Framebuffer(scaledW, scaledH, true, Minecraft.ON_OSX);
            worldFbo.setFilterMode(GL11C.GL_LINEAR);
            fboW = scaledW;
            fboH = scaledH;
        }
        HdrFrame.ensureTarget(worldFbo);
        nativeFbo = mainFbo;
        nativeW = width;
        nativeH = height;
        ((MinecraftAccess) (Object) mc).vulkanmodnext$setMainRenderTarget(worldFbo);
        ((MainWindowAccess) (Object) window).vulkanmodnext$setFbWidth(scaledW);
        ((MainWindowAccess) (Object) window).vulkanmodnext$setFbHeight(scaledH);
        worldFbo.bindWrite(true);
        activeThisFrame = true;
    }

    public static void endWorld(Minecraft mc) {
        if (!activeThisFrame || mc == null) {
            return;
        }
        activeThisFrame = false;
        MainWindow window = mc.getWindow();
        ((MinecraftAccess) (Object) mc).vulkanmodnext$setMainRenderTarget(nativeFbo);
        ((MainWindowAccess) (Object) window).vulkanmodnext$setFbWidth(nativeW);
        ((MainWindowAccess) (Object) window).vulkanmodnext$setFbHeight(nativeH);
        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, worldFbo.frameBufferId);
        GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, nativeFbo.frameBufferId);
        GL30C.glBlitFramebuffer(0, 0, fboW, fboH, 0, 0, nativeW, nativeH,
                GL11C.GL_COLOR_BUFFER_BIT, GL11C.GL_LINEAR);
        GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, nativeFbo.frameBufferId);
        GlStateManager._viewport(0, 0, nativeW, nativeH);
        nativeFbo = null;
    }

    public static void destroy() {
        if (worldFbo != null) {
            worldFbo.destroyBuffers();
            worldFbo = null;
            fboW = 0;
            fboH = 0;
        }
    }
}
