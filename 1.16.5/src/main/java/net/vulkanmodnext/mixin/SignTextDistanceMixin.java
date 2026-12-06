package net.vulkanmodnext.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.tileentity.SignTileEntityRenderer;
import net.minecraft.tileentity.SignTileEntity;
import net.minecraft.util.IReorderingProcessor;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.vector.Vector3d;
import net.minecraft.util.text.ITextComponent;
import net.vulkanmodnext.client.VulkanConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.function.Function;

/**
 * Skips formatting and drawing sign text beyond the configured distance while
 * leaving the sign board geometry visible.
 */
@Mixin(SignTileEntityRenderer.class)
public abstract class SignTextDistanceMixin {

    @Redirect(
            method = "render(Lnet/minecraft/tileentity/SignTileEntity;FLcom/mojang/blaze3d/matrix/MatrixStack;Lnet/minecraft/client/renderer/IRenderTypeBuffer;II)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/tileentity/SignTileEntity;getRenderMessage(ILjava/util/function/Function;)Lnet/minecraft/util/IReorderingProcessor;"))
    private IReorderingProcessor vulkanmodnext$skipFarSignText(
            SignTileEntity sign,
            int line,
            Function<ITextComponent, IReorderingProcessor> converter) {
        int maxDist = VulkanConfig.get("signTextDistance");
        if (maxDist > 0 && sign.getLevel() != null) {
            Vector3d cam = Minecraft.getInstance().gameRenderer.getMainCamera().getPosition();
            BlockPos pos = sign.getBlockPos();
            double dx = (pos.getX() + 0.5) - cam.x;
            double dy = (pos.getY() + 0.5) - cam.y;
            double dz = (pos.getZ() + 0.5) - cam.z;
            if (dx * dx + dy * dy + dz * dz > (double) maxDist * maxDist) {
                return null;
            }
        }
        return sign.getRenderMessage(line, converter);
    }
}
