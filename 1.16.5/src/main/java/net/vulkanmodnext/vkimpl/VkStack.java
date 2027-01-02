package net.vulkanmodnext.vkimpl;

import org.lwjgl.system.MemoryStack;

/**
 * Scratch stack helper inside the isolated LWJGL 3.3.6 classloader.
 * Because {@link Lwjgl3Natives#setup()} configures {@code STACK_SIZE} to 2 MiB
 * before {@link MemoryStack} initializes, plain {@code MemoryStack.stackPush()}
 * already has enough room for all driver extension queries.
 */
final class VkStack {

    private VkStack() {
    }

    static void ensure() {
        // Initialized by Lwjgl3Natives.setup() before first touch.
    }

    static int sizeKb() {
        return net.vulkanmodnext.VulkanLoader.stackSizeKb();
    }

    static MemoryStack push() {
        return MemoryStack.stackPush();
    }

    static String describe() {
        return "LWJGL 3.3.6 isolated stack " + (MemoryStack.stackGet().getSize() / 1024) + " KiB";
    }
}
