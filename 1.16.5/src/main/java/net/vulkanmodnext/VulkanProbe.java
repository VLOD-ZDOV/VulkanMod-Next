package net.vulkanmodnext;

/**
 * Probes Vulkan availability via the isolated LWJGL 3.3.6 classloader.
 */
public final class VulkanProbe {

    private VulkanProbe() {
    }

    public static String describe() {
        return VulkanLoader.probe();
    }
}
