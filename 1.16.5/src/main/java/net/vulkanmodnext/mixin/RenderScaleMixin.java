package net.vulkanmodnext.mixin;

import com.mojang.blaze3d.matrix.MatrixStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.vulkanmodnext.client.RenderScale;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Scales only {@code renderLevel}, leaving HUD, chat and menus at native resolution. */
@Mixin(GameRenderer.class)
public abstract class RenderScaleMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/GameRenderer;renderLevel("
                    + "FJLcom/mojang/blaze3d/matrix/MatrixStack;)V"))
    private void vulkanmodnext$scaleLevel(GameRenderer renderer, float partialTicks, long finishTimeNano,
                                          MatrixStack matrices) {
        RenderScale.beginWorld(this.minecraft);
        try {
            renderer.renderLevel(partialTicks, finishTimeNano, matrices);
        } finally {
            RenderScale.endWorld(this.minecraft);
        }
    }
}
