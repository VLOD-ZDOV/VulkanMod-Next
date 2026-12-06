package net.vulkanmodnext.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.texture.ITextureObject;
import net.minecraft.client.renderer.texture.TextureMap;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/**
 * Applies Flat Block Colours to the OpenGL block atlas when terrain renders via OpenGL fallback.
 */
final class GlFlatAtlas {

    private static int lastTexId = -1;
    private static int lastBaseLevel;

    private GlFlatAtlas() {
    }

    static void sync(Minecraft mc) {
        if (mc == null || mc.getTextureManager() == null || mc.gameSettings == null) {
            return;
        }
        ITextureObject atlas = mc.getTextureManager().getTexture(TextureMap.LOCATION_BLOCKS_TEXTURE);
        if (atlas == null) {
            return;
        }
        int texId = atlas.getGlTextureId();
        if (texId <= 0) {
            return;
        }
        int mips = mc.gameSettings.mipmapLevels;
        boolean wantFlat = VulkanConfig.isFlatBlockColours() && !TerrainHooks.isTerrainActive() && mips > 0;
        int target = wantFlat ? Math.max(0, mips - 1) : 0;
        if (texId == lastTexId && target == lastBaseLevel) {
            return;
        }
        int prev = GlStateManager.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GlStateManager.bindTexture(texId);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, target);
        GlStateManager.bindTexture(prev);
        lastTexId = texId;
        lastBaseLevel = target;
    }
}
