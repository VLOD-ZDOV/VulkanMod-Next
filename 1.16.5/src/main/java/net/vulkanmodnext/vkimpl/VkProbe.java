package net.vulkanmodnext.vkimpl;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

import java.nio.IntBuffer;

/**
 * Probes Vulkan availability inside the isolated LWJGL 3.3.6 classloader.
 */
public final class VkProbe {

    private VkProbe() {
    }

    public static String describe() {
        try {
            Lwjgl3Natives.setup();
            try (MemoryStack stack = VkStack.push()) {
                VkApplicationInfo application = VkApplicationInfo.calloc(stack)
                        .sType(VK10.VK_STRUCTURE_TYPE_APPLICATION_INFO)
                        .pApplicationName(stack.UTF8("VulkanMod 1.16.5 probe"))
                        .apiVersion(VK12.VK_API_VERSION_1_2);
                VkInstanceCreateInfo create = VkInstanceCreateInfo.calloc(stack)
                        .sType(VK10.VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                        .pApplicationInfo(application);

                PointerBuffer pInstance = stack.mallocPointer(1);
                int created = VK10.vkCreateInstance(create, null, pInstance);
                if (created != VK10.VK_SUCCESS) {
                    return "no instance, vkCreateInstance returned " + created;
                }
                VkInstance instance = new VkInstance(pInstance.get(0), create);

                IntBuffer count = stack.mallocInt(1);
                VK10.vkEnumeratePhysicalDevices(instance, count, null);
                int cards = count.get(0);
                if (cards == 0) {
                    VK10.vkDestroyInstance(instance, null);
                    return "an instance, but no cards behind it";
                }
                PointerBuffer devices = stack.mallocPointer(cards);
                VK10.vkEnumeratePhysicalDevices(instance, count, devices);

                VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
                VK10.vkGetPhysicalDeviceProperties(
                        new VkPhysicalDevice(devices.get(0), instance), properties);
                int api = properties.apiVersion();
                String summary = cards + " card(s), the first speaks Vulkan "
                        + VK10.VK_VERSION_MAJOR(api) + "." + VK10.VK_VERSION_MINOR(api)
                        + "." + VK10.VK_VERSION_PATCH(api)
                        + " — isolated LWJGL " + org.lwjgl.Version.getVersion()
                        + " [" + VkStack.describe() + "]";
                VK10.vkDestroyInstance(instance, null);
                return summary;
            }
        } catch (Throwable failed) {
            return "failed: " + failed.getClass().getSimpleName() + ": " + failed.getMessage();
        }
    }
}
