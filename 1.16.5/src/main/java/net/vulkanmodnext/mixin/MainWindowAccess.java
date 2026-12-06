package net.vulkanmodnext.mixin;

import net.minecraft.client.MainWindow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets RenderScale expose scaled framebuffer dimensions to level rendering while keeping GUI native. */
@Mixin(MainWindow.class)
public interface MainWindowAccess {

    @Accessor("framebufferWidth")
    @Mutable
    void vulkanmodnext$setFbWidth(int width);

    @Accessor("framebufferHeight")
    @Mutable
    void vulkanmodnext$setFbHeight(int height);
}
