package net.vulkanmodnext;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Isolated child-first classloader for LWJGL 3.3.6 and {@code vkimpl}.
 *
 * Minecraft 1.16.5 runs on LWJGL 3.2.2, which predates Vulkan 1.2 and
 * {@code VK_KHR_acceleration_structure}/{@code VK_KHR_ray_query}. Bundling
 * LWJGL 3.3.6 jars under {@code META-INF/lwjgl33/} and loading both
 * {@code org.lwjgl.*} and {@code net.vulkanmodnext.vkimpl.*} child-first keeps
 * the Vulkan/RT runtime completely separate from the game's LWJGL 3.2.2.
 */
public final class VulkanLoader {

    private static final Logger LOGGER = LogManager.getLogger("VulkanModNext/Loader");
    private static final String IMPL_CLASS = "net.vulkanmodnext.vkimpl.VkContext";
    private static final String PROBE_CLASS = "net.vulkanmodnext.vkimpl.VkProbe";
    private static final String JARS_INDEX = "META-INF/lwjgl33/jars.txt";
    private static final String JARS_PREFIX = "META-INF/lwjgl33/";
    private static final int DEFAULT_STACK_SIZE_KB = 2048;

    private static volatile IsolatingLoader sharedLoader;

    private VulkanLoader() {
    }

    public static int stackSizeKb() {
        Integer override = Integer.getInteger("vulkanmodnext.stackSizeKb");
        return override == null || override <= 0 ? DEFAULT_STACK_SIZE_KB : override;
    }

    private static synchronized IsolatingLoader loader() {
        if (sharedLoader == null) {
            try {
                URL[] urls = extractBundledLwjglJars();
                sharedLoader = new IsolatingLoader(urls, VulkanLoader.class.getClassLoader());
            } catch (IOException e) {
                throw new IllegalStateException("Cannot prepare isolated LWJGL 3.3.6 runtime", e);
            }
        }
        return sharedLoader;
    }

    public static VulkanBridge createBridge() {
        try {
            IsolatingLoader cl = loader();
            Class<?> impl = Class.forName(IMPL_CLASS, true, cl);
            if (impl.getClassLoader() != cl) {
                throw new IllegalStateException(IMPL_CLASS + " loaded by " + impl.getClassLoader()
                        + " instead of isolated LWJGL 3.3.6 classloader");
            }
            return (VulkanBridge) impl.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot instantiate isolated Vulkan context", e);
        }
    }

    public static String probe() {
        try {
            IsolatingLoader cl = loader();
            Class<?> probeClass = Class.forName(PROBE_CLASS, true, cl);
            return (String) probeClass.getMethod("describe").invoke(null);
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            return "failed: " + cause.getClass().getSimpleName() + ": " + cause.getMessage();
        }
    }

    private static URL[] extractBundledLwjglJars() throws IOException {
        ClassLoader parent = VulkanLoader.class.getClassLoader();
        List<String> jarNames = new ArrayList<>();
        try (InputStream in = parent.getResourceAsStream(JARS_INDEX)) {
            if (in == null) {
                throw new IOException("Missing " + JARS_INDEX + " in mod resources");
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty()) {
                        jarNames.add(trimmed);
                    }
                }
            }
        }
        if (jarNames.isEmpty()) {
            throw new IOException("Empty " + JARS_INDEX);
        }

        Path cacheDir = Paths.get(System.getProperty("java.io.tmpdir"), "vulkanmodnext-lwjgl33-3.3.6");
        Files.createDirectories(cacheDir);

        List<URL> urls = new ArrayList<>(jarNames.size());
        for (String entry : jarNames) {
            int sep = entry.indexOf(':');
            String jarName = sep > 0 ? entry.substring(0, sep) : entry;
            long expectedSize = -1L;
            if (sep > 0) {
                try {
                    expectedSize = Long.parseLong(entry.substring(sep + 1));
                } catch (NumberFormatException ignored) {
                }
            }
            Path target = cacheDir.resolve(jarName);
            boolean valid = Files.isRegularFile(target) && Files.size(target) > 0
                    && (expectedSize < 0L || Files.size(target) == expectedSize);
            if (!valid) {
                try (InputStream jarIn = parent.getResourceAsStream(JARS_PREFIX + jarName)) {
                    if (jarIn == null) {
                        throw new IOException("Missing bundled jar " + JARS_PREFIX + jarName);
                    }
                    Path tmp = Files.createTempFile(cacheDir, jarName + ".", ".tmp");
                    try {
                        Files.copy(jarIn, tmp, StandardCopyOption.REPLACE_EXISTING);
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException moveErr) {
                        Files.deleteIfExists(tmp);
                        if (!Files.isRegularFile(target)) {
                            throw moveErr;
                        }
                    }
                }
            }
            urls.add(target.toUri().toURL());
        }
        LOGGER.info("Isolated LWJGL 3.3.6 jars ready ({} archives)", urls.size());
        return urls.toArray(new URL[0]);
    }

    private static final class IsolatingLoader extends URLClassLoader {

        static {
            ClassLoader.registerAsParallelCapable();
        }

        IsolatingLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    if (resolve) {
                        resolveClass(loaded);
                    }
                    return loaded;
                }
                if (name.startsWith("org.lwjgl.") && !name.startsWith("org.lwjgl.opengl.")) {
                    Class<?> found = super.findClass(name);
                    if (resolve) {
                        resolveClass(found);
                    }
                    return found;
                }
                if (name.startsWith("net.vulkanmodnext.vkimpl.")) {
                    Class<?> found = defineFromParentResource(name);
                    if (resolve) {
                        resolveClass(found);
                    }
                    return found;
                }
                return super.loadClass(name, resolve);
            }
        }

        @Override
        public URL getResource(String name) {
            // Keep LWJGL 3.3.6 natives/resources isolated from Minecraft's LWJGL 3.2.2.
            if (name.startsWith("org/lwjgl/") || name.startsWith("linux/") || name.startsWith("windows/")
                    || name.startsWith("META-INF/linux/") || name.startsWith("META-INF/windows/")) {
                URL own = findResource(name);
                if (own != null) {
                    return own;
                }
            }
            return super.getResource(name);
        }

        private Class<?> defineFromParentResource(String name) throws ClassNotFoundException {
            String path = name.replace('.', '/') + ".class";
            try (InputStream in = getParent().getResourceAsStream(path)) {
                if (in == null) {
                    throw new ClassNotFoundException(name);
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                }
                byte[] bytes = out.toByteArray();
                int lastDot = name.lastIndexOf('.');
                if (lastDot > 0) {
                    String pkgName = name.substring(0, lastDot);
                    if (getPackage(pkgName) == null) {
                        try {
                            definePackage(pkgName, null, null, null, null, null, null, null);
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                return defineClass(name, bytes, 0, bytes.length);
            } catch (IOException e) {
                throw new ClassNotFoundException(name, e);
            }
        }
    }
}
