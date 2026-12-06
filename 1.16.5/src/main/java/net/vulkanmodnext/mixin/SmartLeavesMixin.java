package net.vulkanmodnext.mixin;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.LeavesBlock;
import net.minecraft.util.Direction;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockReader;
import net.vulkanmodnext.client.VulkanConfig;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Culls interior faces between adjacent leaf blocks even on Fancy graphics.
 */
@Mixin(Block.class)
public abstract class SmartLeavesMixin {

    @Inject(method = "shouldRenderFace", at = @At("HEAD"), cancellable = true)
    private static void vulkanmodnext$cullInteriorLeaves(
            BlockState state,
            IBlockReader world,
            BlockPos pos,
            Direction side,
            CallbackInfoReturnable<Boolean> cir) {
        if (!(state.getBlock() instanceof LeavesBlock) || !VulkanConfig.on("smartLeaves")) {
            return;
        }
        if (world.getBlockState(pos.relative(side)).getBlock() instanceof LeavesBlock) {
            cir.setReturnValue(false);
        }
    }
}
