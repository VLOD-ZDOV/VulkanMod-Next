package net.vulkanmodnext.vkimpl;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.system.Configuration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Extracts LWJGL 3.3.6 native libraries into a private directory so they never
 * collide with Minecraft 1.16.5's LWJGL 3.2.2 natives in the parent classloader.
 */
final class Lwjgl3Natives {

    private static final Logger LOGGER = LogManager.getLogger("VulkanModNext/Natives");
    private static boolean done;

    private Lwjgl3Natives() {
    }

    static synchronized void setup() throws IOException {
        if (done) {
            return;
        }
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        boolean x64 = arch.equals("amd64") || arch.equals("x86_64");

        String resource;
        String fileName;
        if (os.contains("linux") && x64) {
            resource = "linux/x64/org/lwjgl/liblwjgl.so";
            fileName = "liblwjgl.so";
        } else if (os.contains("windows") && x64) {
            resource = "windows/x64/org/lwjgl/lwjgl.dll";
            fileName = "lwjgl.dll";
        } else {
            throw new IOException("No bundled LWJGL 3.3.6 natives for " + os + "/" + arch);
        }

        Path dir = Files.createTempDirectory("vulkanmodnext-lwjgl33-natives");
        // Register directory before files: JVM deleteOnExit runs in LIFO order,
        // so files are deleted first and the empty directory can be removed cleanly.
        dir.toFile().deleteOnExit();
        extract(resource, dir.resolve(fileName));

        Configuration.LIBRARY_PATH.set(dir.toAbsolutePath().toString());
        int stackKb = net.vulkanmodnext.VulkanLoader.stackSizeKb();
        Configuration.STACK_SIZE.set(stackKb);
        if (Boolean.getBoolean("vulkanmodnext.debugLoader")) {
            Configuration.DEBUG.set(true);
            Configuration.DEBUG_LOADER.set(true);
        }
        done = true;

        int actualKb = org.lwjgl.system.MemoryStack.stackGet().getSize() / 1024;
        LOGGER.info("Isolated LWJGL {} natives ready (stack {} KiB, active {} KiB)",
                org.lwjgl.Version.getVersion(), stackKb, actualKb);
    }

    private static void extract(String resource, Path target) throws IOException {
        ClassLoader loader = Lwjgl3Natives.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("Bundled native " + resource + " not found in isolated loader");
            }
            Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
        }
        target.toFile().deleteOnExit();
    }
}
