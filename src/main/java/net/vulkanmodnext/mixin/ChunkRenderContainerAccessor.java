package net.vulkanmodnext.mixin;

import net.minecraft.client.renderer.ChunkRenderContainer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes {@link ChunkRenderContainer}'s frame view origin to the OpenGL
 * facing-group draw path without duplicating vanilla's camera math.
 */
@Mixin(ChunkRenderContainer.class)
public interface ChunkRenderContainerAccessor {

    @Accessor("viewEntityX")
    double vulkanmodnext$viewEntityX();

    @Accessor("viewEntityY")
    double vulkanmodnext$viewEntityY();

    @Accessor("viewEntityZ")
    double vulkanmodnext$viewEntityZ();
}
