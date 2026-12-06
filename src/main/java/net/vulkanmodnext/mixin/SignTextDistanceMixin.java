package net.vulkanmodnext.mixin;

import net.minecraft.client.renderer.tileentity.TileEntitySignRenderer;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.tileentity.TileEntitySign;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.ITextComponent;
import net.vulkanmodnext.client.VulkanConfig;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Skips formatting and drawing sign text beyond the configured distance while
 * still drawing the sign block itself.
 */
@Mixin(TileEntitySignRenderer.class)
public abstract class SignTextDistanceMixin extends TileEntitySpecialRenderer<TileEntitySign> {

    @Unique
    private static final ITextComponent[] VULKANMODNEXT$EMPTY_SIGN_TEXT = new ITextComponent[0];

    @Redirect(
            method = "render(Lnet/minecraft/tileentity/TileEntitySign;DDDFIF)V",
            at = @At(
                    value = "FIELD",
                    target = "Lnet/minecraft/tileentity/TileEntitySign;signText:[Lnet/minecraft/util/text/ITextComponent;",
                    opcode = Opcodes.GETFIELD))
    private ITextComponent[] vulkanmodnext$skipFarSignText(TileEntitySign te) {
        int maxDist = VulkanConfig.getSignTextDistance();
        if (maxDist > 0
                && te.lineBeingEdited < 0
                && te.getWorld() != null
                && this.rendererDispatcher != null) {
            BlockPos pos = te.getPos();
            double dx = (pos.getX() + 0.5) - this.rendererDispatcher.entityX;
            double dy = (pos.getY() + 0.5) - this.rendererDispatcher.entityY;
            double dz = (pos.getZ() + 0.5) - this.rendererDispatcher.entityZ;
            if (dx * dx + dy * dy + dz * dz > (double) maxDist * maxDist) {
                return VULKANMODNEXT$EMPTY_SIGN_TEXT;
            }
        }
        return te.signText;
    }
}
