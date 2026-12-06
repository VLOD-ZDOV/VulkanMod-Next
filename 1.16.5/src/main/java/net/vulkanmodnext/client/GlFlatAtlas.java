package net.vulkanmodnext.client;

import com.mojang.blaze3d.platform.GlStateManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.Texture;
import net.minecraft.inventory.container.PlayerContainer;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;

/**
 * Applies Flat Block Colours to the OpenGL block atlas when terrain renders via OpenGL fallback.
 */
final class GlFlatAtlas {

    private static int lastTexId = -1;
    private static int lastBaseLevel;

    private GlFlatAtlas() {
    }

    static void sync(Minecraft mc) {
        if (mc == null || mc.getTextureManager() == null || mc.options == null) {
            return;
        }
        Texture atlas = mc.getTextureManager().getTexture(PlayerContainer.BLOCK_ATLAS);
        if (atlas == null) {
            return;
        }
        int texId = atlas.getId();
        if (texId <= 0) {
            return;
        }
        int mips = mc.options.mipmapLevels;
        boolean terrainActive = VulkanStartup.context() != null && VulkanConfig.isTerrainEnabled();
        boolean wantFlat = VulkanConfig.on("flatBlockColours") && !terrainActive && mips > 0;
        int target = wantFlat ? Math.max(0, mips - 1) : 0;
        if (texId == lastTexId && target == lastBaseLevel) {
            return;
        }
        int prev = GlStateManager._getInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GlStateManager._bindTexture(texId);
        GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_BASE_LEVEL, target);
        GlStateManager._bindTexture(prev);
        lastTexId = texId;
        lastBaseLevel = target;
    }
}
