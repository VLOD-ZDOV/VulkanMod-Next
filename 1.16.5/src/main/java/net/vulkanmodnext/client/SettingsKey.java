package net.vulkanmodnext.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.vulkanmodnext.client.gui.SettingsScreen;
import org.lwjgl.glfw.GLFW;

/** Opens this mod's settings directly from the world via F6 (rebindable in Controls). */
public final class SettingsKey {

    private static final KeyBinding KEY = new KeyBinding(
            "key.vulkanmodnext.settings", GLFW.GLFW_KEY_F6, "key.categories.vulkanmodnext");

    private SettingsKey() {
    }

    /** From client setup: Forge takes key bindings then and not before. */
    public static void register() {
        ClientRegistry.registerKeyBinding(KEY);
    }

    public static final class Handler {

        @SubscribeEvent
        public void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            // Only from the world: consumeClick drains one queued press, so calling it
            // while a screen is open would swallow input meant for that screen.
            if (mc.screen != null || mc.level == null) {
                return;
            }
            if (KEY.consumeClick()) {
                mc.setScreen(new SettingsScreen(null));
            }
        }
    }
}
