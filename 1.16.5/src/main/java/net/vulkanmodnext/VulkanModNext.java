package net.vulkanmodnext;

import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Where the port starts. At this stage it does one thing: prove it is running.
 *
 * <p>The package is deliberately the same as the 1.12.2 mod's. Eighteen
 * thousand lines of this project are the Vulkan half, which knows nothing about
 * Minecraft, and the whole point of the port is that they come across
 * unchanged. Nobody outside the jar ever sees a package name; the mod id, which
 * they do see, is separate and is not this.
 */
@Mod(VulkanModNext.MOD_ID)
public class VulkanModNext {

    public static final String MOD_ID = "vulkanmodnext";

    public static final Logger LOGGER = LogManager.getLogger("VulkanModNext");

    public VulkanModNext() {
        // Client-only, said in the way Forge asks for it: without this a server
        // that does not have the mod lists the client as incompatible, which is
        // wrong — nothing of this mod ever talks to a server.
        ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.DISPLAYTEST,
                () -> org.apache.commons.lang3.tuple.Pair.of(
                        () -> net.minecraftforge.fml.network.FMLNetworkConstants.IGNORESERVERONLY,
                        (remote, fromServer) -> true));
        if (net.minecraftforge.fml.loading.FMLEnvironment.dist
                != net.minecraftforge.api.distmarker.Dist.CLIENT) {
            // Installed on a dedicated server by mistake. Everything below
            // names client classes that do not exist there.
            LOGGER.info("VulkanMod Next is client-only and does nothing on a server.");
            return;
        }
        LOGGER.info("VulkanMod 1.16.5 loaded.");
        net.vulkanmodnext.client.VulkanConfig.load(FMLPaths.CONFIGDIR.get().toFile());
        // Straight after the settings and before anything else logs: what the
        // diagnostics file is most often wanted for is a start that went wrong,
        // and those lines are all said before the first frame opens the file.
        net.vulkanmodnext.client.Diagnostics.startCapture();
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.Diagnostics.Handler());
        // On its own daemon thread and straight after the settings, so the
        // answer is waiting by the time the player is in a world rather than
        // being fetched while they play. The notice only speaks once it has one.
        net.vulkanmodnext.client.UpdateCheck.start();
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.UpdateNotice());
        // Puts the settings under Mods -> VulkanMod -> Config, alongside the
        // Video Settings button and F6 key binding for in-world access.
        ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.CONFIGGUIFACTORY,
                () -> (minecraft, parent) ->
                        new net.vulkanmodnext.client.gui.SettingsScreen(parent));
        // What the whole port stands on, asked at the first possible moment.
        // If the game's own LWJGL cannot reach a Vulkan driver there is no
        // point in any of the rest, and finding that out here costs nothing.
        LOGGER.info("Vulkan bindings: {}", VulkanProbe.describe());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.ClientTicks());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.FogDistance());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.Zoom.Handler());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.SettingsKey.Handler());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.VideoSettingsButton());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.WorldDisplay.Handler());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.ExplosionParticles.Handler());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.FrameGraph.Handler());
        net.minecraftforge.common.MinecraftForge.EVENT_BUS.register(
                new net.vulkanmodnext.client.HdrFrame.Handler());
        // Key bindings are handed over during client setup, on the mod's own
        // bus: that is where Forge expects them, and the constructor runs on
        // the loading threads, where adding to the game's key list races it.
        net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext.get().getModEventBus()
                .addListener((net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent event) -> {
                    net.vulkanmodnext.client.Zoom.register();
                    net.vulkanmodnext.client.SettingsKey.register();
                    // On the main thread: this may pull the render distance
                    // down and write options.txt, and the options belong to
                    // the thread that draws with them.
                    event.enqueueWork(net.vulkanmodnext.client.RenderDistanceLimit::apply);
                });
    }
}
