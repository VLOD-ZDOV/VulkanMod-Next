package net.vulkanmodnext.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.shader.Framebuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets RenderScale redirect world rendering into a scaled framebuffer while keeping the HUD native. */
@Mixin(Minecraft.class)
public interface MinecraftAccessor {

    @Accessor("framebuffer")
    @Mutable
    void vulkanmodnext$setFramebuffer(Framebuffer framebuffer);
}
