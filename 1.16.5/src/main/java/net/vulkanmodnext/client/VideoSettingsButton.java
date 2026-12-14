package net.vulkanmodnext.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.VideoSettingsScreen;
import net.minecraft.client.gui.widget.button.Button;
import net.minecraft.util.text.StringTextComponent;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.vulkanmodnext.client.gui.SettingsScreen;

/** Adds the VulkanModNext settings button to Minecraft's Video Settings screen. */
public final class VideoSettingsButton {

    @SubscribeEvent
    public void onInitGui(GuiScreenEvent.InitGuiEvent.Post event) {
        if (!(event.getGui() instanceof VideoSettingsScreen)) {
            return;
        }
        Screen screen = event.getGui();
        // The options list owns y=32..height-32 and Done sits at height-27, so
        // the free strip is at the top right above the list.
        event.addWidget(new Button(screen.width - 104, 6, 100, 20,
                new StringTextComponent("VulkanModNext"),
                pressed -> Minecraft.getInstance().setScreen(new SettingsScreen(screen))));
    }
}
