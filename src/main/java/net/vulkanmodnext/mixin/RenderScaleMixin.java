package net.vulkanmodnext.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EntityRenderer;
import net.vulkanmodnext.client.RenderScale;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Scales only {@code renderWorld}, leaving HUD, chat and menus at native resolution. */
@Mixin(EntityRenderer.class)
public abstract class RenderScaleMixin {

    @Shadow
    @Final
    private Minecraft mc;

    @Redirect(method = "updateCameraAndRender", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/EntityRenderer;renderWorld(FJ)V"))
    private void vulkanmodnext$scaleWorld(EntityRenderer renderer, float partialTicks, long finishTimeNano) {
        RenderScale.beginWorld(this.mc);
        try {
            renderer.renderWorld(partialTicks, finishTimeNano);
        } finally {
            RenderScale.endWorld(this.mc);
        }
    }
}
