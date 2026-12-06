package net.vulkanmodnext.mixin;

import net.minecraft.block.BlockLeaves;
import net.minecraft.block.state.IBlockState;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.vulkanmodnext.client.VulkanConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Culls interior faces between adjacent leaf blocks even on Fancy graphics.
 */
@Mixin(BlockLeaves.class)
public abstract class SmartLeavesMixin {

    @Inject(method = "shouldSideBeRendered", at = @At("HEAD"), cancellable = true)
    private void vulkanmodnext$cullInteriorLeaves(
            IBlockState blockState,
            IBlockAccess blockAccess,
            BlockPos pos,
            EnumFacing side,
            CallbackInfoReturnable<Boolean> cir) {
        if (!VulkanConfig.isSmartLeaves()) {
            return;
        }
        if (blockAccess.getBlockState(pos.offset(side)).getBlock() instanceof BlockLeaves) {
            cir.setReturnValue(false);
        }
    }
}
