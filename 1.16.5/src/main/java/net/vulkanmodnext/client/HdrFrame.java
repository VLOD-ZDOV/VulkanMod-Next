package net.vulkanmodnext.client;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.vulkanmodnext.VulkanModNext;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

/**
 * Gives the game's own main render target room above white (GL_RGBA16F) when
 * HDR is wanted and the Vulkan resolve pass will run, and restores GL_RGBA8 otherwise.
 */
public final class HdrFrame {

    private static final int RGBA16F = 34842;
    private static final int RGBA8 = 32856;
    private static final int RGBA = 6408;
    private static final int UNSIGNED_BYTE = 5121;
    private static final int FLOAT = 5126;
    private static final int TEXTURE_2D = 3553;
    private static final int TEXTURE_INTERNAL_FORMAT = 4099;
    private static final int FRAMEBUFFER_BINDING = 36006;

    private static volatile boolean refused;
    private static volatile boolean active;

    private static int knownTexture;
    private static int knownWidth;
    private static int knownHeight;
    private static boolean knownFloating;

    private HdrFrame() {
    }

    public static boolean isActive() {
        return active;
    }

    static void ensure() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        Framebuffer frame = mc.getMainRenderTarget();
        int textureId = frame == null ? 0 : frame.getColorTextureId();
        if (frame == null || textureId <= 0 || frame.width <= 0 || frame.height <= 0) {
            return;
        }
        if (VulkanConfig.get("renderScale") < 100 && !RenderScale.isFabulous(mc)) {
            if (active && textureId == knownTexture) {
                convert(textureId, frame, RGBA8, UNSIGNED_BYTE);
                remember(textureId, frame, false);
                active = false;
                System.setProperty("vulkanmodnext.hdrFrameActive", "false");
                VulkanConfig.settingsMoved();
            }
            return;
        }
        ensureTarget(frame);
    }

    static void ensureTarget(Framebuffer frame) {
        int textureId = frame == null ? 0 : frame.getColorTextureId();
        if (frame == null || textureId <= 0 || frame.width <= 0 || frame.height <= 0) {
            return;
        }
        boolean want = VulkanConfig.on("hdrFrame") && !refused && TerrainFrame.sceneEffectsWillRun();
        if (!want && !active) {
            return;
        }
        boolean is;
        if (textureId == knownTexture
                && frame.width == knownWidth
                && frame.height == knownHeight) {
            is = knownFloating;
        } else {
            is = internalFormat(textureId) == RGBA16F;
            remember(textureId, frame, is);
        }
        if (want == is) {
            active = is;
            return;
        }
        if (want) {
            active = convert(textureId, frame, RGBA16F, FLOAT);
            if (!active) {
                refused = true;
                System.setProperty("vulkanmodnext.hdrFrameRefused", "true");
                VulkanModNext.LOGGER.warn("This driver would not give a floating frame; "
                        + "the picture stays eight bits a channel");
                convert(textureId, frame, RGBA8, UNSIGNED_BYTE);
            } else {
                VulkanModNext.LOGGER.info("The game's frame carries sixteen bits a channel "
                        + "this session");
            }
        } else {
            convert(textureId, frame, RGBA8, UNSIGNED_BYTE);
            active = false;
        }
        remember(textureId, frame, active);
        System.setProperty("vulkanmodnext.hdrFrameActive", Boolean.toString(active));
        VulkanConfig.settingsMoved();
    }

    private static void remember(int textureId, Framebuffer frame, boolean floating) {
        knownTexture = textureId;
        knownWidth = frame.width;
        knownHeight = frame.height;
        knownFloating = floating;
    }

    private static int internalFormat(int textureId) {
        int previous = GlStateManager._getInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GlStateManager._bindTexture(textureId);
        int format = GlStateManager._getTexLevelParameter(TEXTURE_2D, 0, TEXTURE_INTERNAL_FORMAT);
        GlStateManager._bindTexture(previous);
        return format;
    }

    private static boolean convert(int textureId, Framebuffer frame, int internal, int type) {
        int previousTexture = GlStateManager._getInteger(GL11C.GL_TEXTURE_BINDING_2D);
        int previousFbo = GlStateManager._getInteger(FRAMEBUFFER_BINDING);
        try {
            while (GL11C.glGetError() != 0) {
                // drain stale GL errors
            }
            GlStateManager._bindTexture(textureId);
            GlStateManager._texImage2D(TEXTURE_2D, 0, internal,
                    frame.width, frame.height, 0, RGBA, type, (java.nio.IntBuffer) null);
            if (GL11C.glGetError() != 0) {
                return false;
            }
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, frame.frameBufferId);
            int status = GlStateManager.glCheckFramebufferStatus(GL30C.GL_FRAMEBUFFER);
            return status == GL30C.GL_FRAMEBUFFER_COMPLETE;
        } catch (Throwable t) {
            VulkanModNext.LOGGER.error("Could not change the frame's format", t);
            return false;
        } finally {
            GlStateManager._glBindFramebuffer(GL30C.GL_FRAMEBUFFER, previousFbo);
            GlStateManager._bindTexture(previousTexture);
        }
    }

    public static final class Handler {
        @SubscribeEvent
        public void onRenderTick(TickEvent.RenderTickEvent event) {
            if (event.phase == TickEvent.Phase.START) {
                Minecraft mc = Minecraft.getInstance();
                GlFlatAtlas.sync(mc);
                ensure();
                if (VulkanConfig.get("renderScale") >= 100) {
                    RenderScale.destroy();
                }
            }
        }
    }
}
