package net.vulkanmodnext.client.gui;

import com.mojang.blaze3d.matrix.MatrixStack;
import net.minecraft.client.gui.screen.ConfirmOpenLinkScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.gui.widget.button.Button;
import net.minecraft.util.IReorderingProcessor;
import net.minecraft.util.Util;
import net.minecraft.util.text.StringTextComponent;
import net.vulkanmodnext.VulkanBridge;
import net.vulkanmodnext.client.Presets;
import net.vulkanmodnext.client.Settings;
import net.vulkanmodnext.client.UpdateCheck;
import net.vulkanmodnext.client.VulkanConfig;
import net.vulkanmodnext.client.VulkanStartup;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 1-to-1 port of the 1.12.2 three-column VulkanModNext settings screen:
 * left page tabs, top search bar, scrollable grouped options with draggable
 * sliders in the center, and a live description panel on the right.
 *
 * Only live settings that work on 1.16.5 are displayed.
 */
public class SettingsScreen extends Screen {

    private static final int MARGIN = 10;
    private static final int TAB_WIDTH = 100;
    private static final int ROW_HEIGHT = 20;
    private static final int ROW_GAP = 2;
    private static final int BLOCK_TITLE_HEIGHT = 14;
    private static final int TOP = 54;
    private static final int BOTTOM_GAP = 36;
    private static final int TOOLTIP_MIN_WIDTH = 150;

    private static int lastPage;
    private static int lastScroll;

    private final Screen parent;
    private Page[] pages;
    private int currentPage = lastPage;

    private int listLeft;
    private int listWidth;
    private int listTop;
    private int listBottom;
    private int tooltipLeft;
    private int tooltipWidth;

    private int scroll = lastScroll;
    private int contentHeight;
    private Row hovered;
    private Row dragging;

    private TextFieldWidget search;
    private Page searchPage;
    private final List<Button> tabButtons = new ArrayList<>();
    private String lastPresetApplied;

    public SettingsScreen(Screen parent) {
        super(new StringTextComponent("VulkanModNext"));
        this.parent = parent;
    }

    // ------------------------------------------------------------------
    // Data model (Pages -> Blocks -> Rows)
    // ------------------------------------------------------------------

    private static final class Page {
        final String id;
        final String fallbackTitle;
        final List<Block> blocks;

        Page(String id, String fallbackTitle, List<Block> blocks) {
            this.id = id;
            this.fallbackTitle = fallbackTitle;
            this.blocks = blocks;
        }

        String title() {
            return Lang.tr("vulkanmodnext.page." + id, fallbackTitle);
        }
    }

    private static final class Block {
        final String id;
        final String fallbackHeading;
        final List<Row> rows;

        Block(String id, String fallbackHeading, List<Row> rows) {
            this.id = id;
            this.fallbackHeading = fallbackHeading;
            this.rows = rows;
        }

        String heading() {
            return Lang.tr("vulkanmodnext.block." + id, fallbackHeading);
        }
    }

    private interface Row {
        String name();
        String valueText();
        String tooltip();
        default String statusNote() { return null; }
        /** 0..1 for range sliders, < 0 for switches/buttons. */
        default float fill() { return -1.0f; }
        void onClick(double fraction, boolean shift);
        default void onDrag(double fraction) {}
    }

    private final class PresetRow implements Row {
        private final Presets.Preset preset;

        PresetRow(Presets.Preset preset) {
            this.preset = preset;
        }

        @Override
        public String name() {
            return Lang.presetName(preset.name);
        }

        @Override
        public String valueText() {
            if (preset.name.equals(lastPresetApplied)) {
                return "\u00a7a" + Lang.tr("vulkanmodnext.ui.applied_short", "Applied");
            }
            return Lang.tr("vulkanmodnext.ui.apply", "Apply");
        }

        @Override
        public String tooltip() {
            return Lang.presetDescription(preset.name, preset.description);
        }

        @Override
        public void onClick(double fraction, boolean shift) {
            preset.apply();
            lastPresetApplied = preset.name;
        }
    }

    private static final class SettingRow implements Row {
        private final Settings.Setting setting;
        private final String[] valueNames;
        private final boolean restartNote;
        private final boolean rtStatusNote;

        SettingRow(Settings.Setting setting, String[] valueNames, boolean restartNote, boolean rtStatusNote) {
            this.setting = setting;
            this.valueNames = valueNames;
            this.restartNote = restartNote;
            this.rtStatusNote = rtStatusNote;
        }

        @Override
        public String name() {
            return Lang.settingName(setting.key, setting.title());
        }

        @Override
        public String valueText() {
            int val = VulkanConfig.get(setting.key);
            if (setting.bool) {
                return val != 0
                        ? "\u00a7a" + Lang.tr("vulkanmodnext.ui.on", "ON")
                        : "\u00a77" + Lang.tr("vulkanmodnext.ui.off", "OFF");
            }
            if (valueNames != null) {
                int idx = val - setting.min;
                if (idx >= 0 && idx < valueNames.length) {
                    return valueNames[idx];
                }
            }
            if ("ptRenderScale".equals(setting.key) || "renderScale".equals(setting.key)
                    || "ptExposure".equals(setting.key) || "ptGiStrength".equals(setting.key)
                    || "fogDistance".equals(setting.key)) {
                return val + "%";
            }
            if ("vulkanDevice".equals(setting.key) && val < 0) {
                return Lang.tr("vulkanmodnext.ui.auto", "Auto");
            }
            if ("geometryBudgetMiB".equals(setting.key) && val == 0) {
                return Lang.tr("vulkanmodnext.ui.auto", "Auto");
            }
            return Integer.toString(val);
        }

        @Override
        public String tooltip() {
            return Lang.settingDescription(setting.key, setting.description);
        }

        @Override
        public String statusNote() {
            if (rtStatusNote) {
                VulkanBridge bridge = VulkanStartup.context();
                if (bridge != null) {
                    return "RT: " + bridge.rayTracingStatus();
                }
            }
            if (restartNote) {
                return Lang.tr("vulkanmodnext.ui.restart_required", "Takes effect on the next start.");
            }
            return null;
        }

        @Override
        public float fill() {
            if (setting.bool || valueNames != null) {
                return -1.0f;
            }
            int span = setting.max - setting.min;
            if (span <= 0) {
                return -1.0f;
            }
            float frac = (VulkanConfig.get(setting.key) - setting.min) / (float) span;
            return Math.max(0.0f, Math.min(1.0f, frac));
        }

        @Override
        public void onClick(double fraction, boolean shift) {
            if (setting.bool) {
                int v = VulkanConfig.get(setting.key);
                VulkanConfig.set(setting, v == 0 ? 1 : 0);
                return;
            }
            if (valueNames != null) {
                int cur = VulkanConfig.get(setting.key);
                int next = cur + (shift ? -1 : 1);
                if (next > setting.max) {
                    next = setting.min;
                } else if (next < setting.min) {
                    next = setting.max;
                }
                VulkanConfig.set(setting, next);
                return;
            }
            applyFraction(fraction);
        }

        @Override
        public void onDrag(double fraction) {
            if (!setting.bool && valueNames == null) {
                applyFraction(fraction);
            }
        }

        private void applyFraction(double fraction) {
            double clamped = Math.max(0.0, Math.min(1.0, fraction));
            int val = setting.min + (int) Math.round(clamped * (setting.max - setting.min));
            if (val != VulkanConfig.get(setting.key)) {
                VulkanConfig.set(setting, val);
            }
        }
    }

    private Page[] buildPages() {
        Map<String, Settings.Setting> byKey = new HashMap<>();
        for (Settings.Setting s : Settings.all()) {
            if (s.live) {
                byKey.put(s.key, s);
            }
        }

        List<Row> presetRows = new ArrayList<>();
        for (Presets.Preset p : Presets.ALL) {
            presetRows.add(new PresetRow(p));
        }

        Page rendering = new Page("rendering", "Rendering", blocks(
                new Block("presets", "Presets", presetRows),
                block(byKey, "vulkan", "Vulkan",
                        "terrainEnabled", "vulkanTranslucent", "vulkanParticles",
                        "vulkanWeather", "vulkanEntities", "renderScale"),
                block(byKey, "view", "View",
                        "fog", "fogDistance", "extremeRenderDistance",
                        "zoom", "zoomFactor", "nearPlaneHundredths")
        ));

        Page optimizations = new Page("optimizations", "Optimizations", blocks(
                block(byKey, "entities", "Entities",
                        "entityDistance", "tileEntityDistance", "signTextDistance",
                        "shortEntitySections", "entityCapture"),
                block(byKey, "chunks", "Chunks",
                        "chunkBuildThreads", "buildNearOffThread", "chunkPreload",
                        "preloadScan", "preloadQueue", "fastFrustumTest",
                        "cullingEnabled", "groupQuadFacings", "compactVertices",
                        "dropVanillaBuffers", "shortLayerSections"),
                block(byKey, "window", "Window",
                        "backgroundFpsLimit", "framesInFlight"),
                block(byKey, "textures", "Textures",
                        "animatedTextures", "smartAnimations", "flatBlockColours",
                        "atlasPixelsSeen"),
                block(byKey, "effects", "Effects",
                        "smartLeaves", "particleFrustumCull", "maxParticles",
                        "explosionParticles")
        ));

        Page quality = new Page("quality", "Quality", blocks(
                block(byKey, "world", "World",
                        "materialTags", "dynamicLights", "heldFlashlight", "dynamicLightDistance",
                        "directionalLightStrength", "blockLightRadius", "colourVision")
        ));

        Page advanced = new Page("advanced", "Advanced", blocks(
                block(byKey, "memory", "Memory",
                        "geometryBudgetMiB", "vulkanDevice"),
                block(byKey, "compositing", "Compositing",
                        "depthBlitEnabled", "hdrFrame"),
                block(byKey, "diagnostics", "Diagnostics",
                        "frameGraph", "frameGraphCorner", "frameGraphIntervalMs",
                        "ultraLog", "ultraLogSeconds", "updateCheck",
                        "showMaterials", "showMotion", "motionOverWorld",
                        "showAccumulation", "showOcclusion", "showReflections",
                        "showCreatureLight")
        ));

        Page shaders = new Page("shaders", "Shaders", blocks(
                block(byKey, "shaders", "Shaders",
                        "ambientOcclusion", "aoRadius", "sceneOcclusion",
                        "contactShadows", "bloom", "sceneTone",
                        "exposure", "sceneGamma", "sceneWarmth",
                        "sunWarmth", "creatureLight"),
                block(byKey, "time_weather", "Time and Weather",
                        "timeControl", "timeOfDay", "weatherControl", "wetSurfaces"),
                block(byKey, "sky_water", "Sky and Water",
                        "skyGradient", "sunHaze", "godRays", "cloudTint",
                        "cloudShadows", "roundSun", "sunSize", "roundMoon", "moonSize",
                        "waterWaves", "waterReflection", "screenReflections",
                        "waterRefraction", "waterCaustics", "celestialGlint",
                        "iceShine", "foliageSway", "leafShadows", "leafGlow",
                        "heightFog", "heightFogDepth", "sunShadows",
                        "shadowSoftness", "lightSoftness")
        ));

        Page rayTracing = new Page("ray_tracing", "Ray Tracing", blocks(
                block(byKey, "ray_tracing", "Ray Tracing",
                        "rayTracing", "rayTracingRadius", "tracedLights",
                        "tracedBlockLight", "temporalAccumulation"),
                block(byKey, "path_tracing", "Path Tracing",
                        "pathTracing", "ptStyle", "pathTracingBounces",
                        "ptRenderScale", "ptExposure", "ptGiStrength",
                        "ptDenoiser", "ptClouds", "ptNasaMode")
        ));

        return new Page[]{ rendering, optimizations, quality, advanced, shaders, rayTracing };
    }

    private static List<Block> blocks(Block... items) {
        List<Block> out = new ArrayList<>();
        for (Block b : items) {
            if (b != null && !b.rows.isEmpty()) {
                out.add(b);
            }
        }
        return out;
    }

    private static Block block(Map<String, Settings.Setting> byKey, String id, String heading, String... keys) {
        List<Row> rows = new ArrayList<>();
        for (String key : keys) {
            Settings.Setting s = byKey.get(key);
            if (s != null) {
                rows.add(new SettingRow(s, valueNamesFor(key), needsRestart(key), "rayTracing".equals(key)));
            }
        }
        return new Block(id, heading, rows);
    }

    private static String[] valueNamesFor(String key) {
        switch (key) {
            case "ptStyle":
                return new String[]{ "Natural", "Golden Hour", "SEUS PTGI", "Complementary", "BSL Soft" };
            case "colourVision":
                return new String[]{ "Off", "Protanopia", "Deuteranopia", "Tritanopia" };
            case "frameGraphCorner":
                return new String[]{ "Bottom-Left", "Bottom-Right", "Top-Left", "Top-Right" };
            case "weatherControl":
                return new String[]{ "World", "Clear", "Rain", "Thunder" };
            default:
                return null;
        }
    }

    private static boolean needsRestart(String key) {
        return "rayTracing".equals(key) || "vulkanDevice".equals(key)
                || "framesInFlight".equals(key) || "compactVertices".equals(key);
    }

    // ------------------------------------------------------------------
    // Lifecycle & Layout
    // ------------------------------------------------------------------

    @Override
    protected void init() {
        this.buttons.clear();
        this.children.clear();
        this.tabButtons.clear();

        if (this.pages == null) {
            this.pages = buildPages();
        }
        if (this.currentPage < 0 || this.currentPage >= this.pages.length) {
            this.currentPage = 0;
            this.scroll = 0;
        }

        this.listTop = TOP + 20;
        this.listBottom = this.height - BOTTOM_GAP;
        this.listLeft = MARGIN + TAB_WIDTH + 8;

        int available = this.width - this.listLeft - MARGIN;
        int wantedTooltip = Math.min(185, available / 3);
        if (wantedTooltip >= TOOLTIP_MIN_WIDTH) {
            this.tooltipWidth = wantedTooltip;
            this.listWidth = Math.min(available - wantedTooltip - 8, 420);
            this.tooltipLeft = this.listLeft + this.listWidth + 8;
        } else {
            this.tooltipWidth = 0;
            this.listWidth = Math.min(available, 420);
            this.tooltipLeft = 0;
        }

        for (int i = 0; i < this.pages.length; i++) {
            final int pageIdx = i;
            Button tab = new Button(MARGIN, TOP + i * (ROW_HEIGHT + 2),
                    TAB_WIDTH, ROW_HEIGHT,
                    new StringTextComponent(this.pages[i].title()),
                    pressed -> {
                        this.currentPage = pageIdx;
                        if (this.search != null) {
                            this.search.setValue("");
                        }
                        refreshSearch();
                        this.scroll = 0;
                        updateTabHighlight();
                        clampScroll();
                    });
            this.tabButtons.add(tab);
            addButton(tab);
        }

        String typed = this.search == null ? "" : this.search.getValue();
        this.search = new TextFieldWidget(this.font, this.listLeft, TOP - 1, this.listWidth, 16,
                new StringTextComponent(Lang.tr("vulkanmodnext.ui.search", "Search settings")));
        this.search.setMaxLength(48);
        this.search.setValue(typed);
        this.search.setResponder(text -> {
            refreshSearch();
            clampScroll();
        });
        addWidget(this.search);
        setInitialFocus(this.search);
        refreshSearch();

        String newer = UpdateCheck.newerVersion();
        int doneWidth = newer != null ? 100 : 150;
        if (newer != null) {
            addButton(new Button(this.width / 2 + 54, this.height - 27, 98, 20,
                    new StringTextComponent(Lang.tr("vulkanmodnext.ui.get", "Get") + " " + newer),
                    pressed -> this.minecraft.setScreen(new ConfirmOpenLinkScreen(open -> {
                        if (open) {
                            Util.getPlatform().openUri(UpdateCheck.downloadPage());
                        }
                        this.minecraft.setScreen(this);
                    }, UpdateCheck.downloadPage(), false))));
        }
        addButton(new Button(this.width / 2 - 154, this.height - 27, 100, 20,
                new StringTextComponent(Lang.tr("vulkanmodnext.ui.reset_all", "Reset")),
                pressed -> {
                    VulkanConfig.reset();
                    lastPresetApplied = null;
                }));
        addButton(new Button(this.width / 2 - 50, this.height - 27, doneWidth, 20,
                new StringTextComponent(Lang.tr("vulkanmodnext.ui.done", "Done")),
                pressed -> onClose()));

        updateTabHighlight();
        computeContentHeight();
        clampScroll();
    }

    private void updateTabHighlight() {
        for (int i = 0; i < this.tabButtons.size(); i++) {
            this.tabButtons.get(i).active = this.searchPage != null || i != this.currentPage;
        }
    }

    private Page activePage() {
        return this.searchPage != null ? this.searchPage : this.pages[this.currentPage];
    }

    private void refreshSearch() {
        String query = this.search == null ? "" : this.search.getValue().trim().toLowerCase(Locale.ROOT);
        Page prev = this.searchPage;
        if (query.isEmpty()) {
            this.searchPage = null;
        } else {
            List<Block> matchedBlocks = new ArrayList<>();
            for (Page page : this.pages) {
                List<Row> hits = new ArrayList<>();
                for (Block block : page.blocks) {
                    for (Row row : block.rows) {
                        if (row.name().toLowerCase(Locale.ROOT).contains(query)
                                || row.tooltip().toLowerCase(Locale.ROOT).contains(query)) {
                            hits.add(row);
                        }
                    }
                }
                if (!hits.isEmpty()) {
                    matchedBlocks.add(new Block(page.id, page.title(), hits));
                }
            }
            this.searchPage = new Page("search", "Search", matchedBlocks);
        }
        if ((prev == null) != (this.searchPage == null) || this.searchPage != null) {
            if (prev != this.searchPage) {
                this.scroll = 0;
            }
        }
        computeContentHeight();
        updateTabHighlight();
    }

    private void computeContentHeight() {
        int h = 0;
        for (Block block : activePage().blocks) {
            h += BLOCK_TITLE_HEIGHT;
            h += block.rows.size() * (ROW_HEIGHT + ROW_GAP);
            h += 4;
        }
        this.contentHeight = h;
    }

    private void clampScroll() {
        int viewHeight = Math.max(1, this.listBottom - this.listTop);
        int maxScroll = Math.max(0, this.contentHeight - viewHeight);
        if (this.scroll < 0) {
            this.scroll = 0;
        } else if (this.scroll > maxScroll) {
            this.scroll = maxScroll;
        }
    }

    // ------------------------------------------------------------------
    // Rendering (1-to-1 with 1.12.2 GuiVulkanSettings)
    // ------------------------------------------------------------------

    @Override
    public void render(MatrixStack matrices, int mouseX, int mouseY, float partialTicks) {
        renderBackground(matrices);
        this.hovered = null;

        drawCenteredString(matrices, this.font, "VulkanModNext", this.width / 2, 10, 0xFFFFFF);
        VulkanBridge bridge = VulkanStartup.context();
        String gpu = bridge == null
                ? Lang.tr("vulkanmodnext.ui.vulkan_unavailable", "Vulkan unavailable")
                : bridge.gpuSummary();
        if (bridge != null && bridge.vramMegabytes() > 0) {
            gpu = gpu + " — " + bridge.vramMegabytes() + " MiB";
        }
        drawCenteredString(matrices, this.font, gpu, this.width / 2, 22, 0x909090);
        String newer = UpdateCheck.newerVersion();
        if (newer != null) {
            drawCenteredString(matrices, this.font,
                    Lang.tr("vulkanmodnext.ui.update_available", "VulkanMod Next %s is available", newer),
                    this.width / 2, 34, 0xE0B060);
        }

        fill(matrices, this.listLeft - 2, this.listTop - 2,
                this.listLeft + this.listWidth + 2, this.listBottom + 2, 0x50000000);
        this.search.render(matrices, mouseX, mouseY, partialTicks);
        if (this.search.getValue().isEmpty()) {
            this.font.draw(matrices, Lang.tr("vulkanmodnext.ui.search", "Search settings"),
                    this.listLeft + 5, TOP + 3, 0x707070);
        }

        boolean insideList = mouseX >= this.listLeft && mouseX <= this.listLeft + this.listWidth
                && mouseY >= this.listTop && mouseY <= this.listBottom;
        int y = this.listTop - this.scroll;
        for (Block block : activePage().blocks) {
            if (y + BLOCK_TITLE_HEIGHT > this.listTop && y < this.listBottom) {
                this.font.draw(matrices, block.heading(), this.listLeft + 2, y + 3, 0xC0C0C0);
            }
            y += BLOCK_TITLE_HEIGHT;
            for (Row row : block.rows) {
                if (y + ROW_HEIGHT > this.listTop && y < this.listBottom) {
                    boolean over = insideList && mouseY >= y && mouseY < y + ROW_HEIGHT;
                    if (over) {
                        this.hovered = row;
                    }
                    drawRow(matrices, row, y, over || row == this.dragging);
                }
                y += ROW_HEIGHT + ROW_GAP;
            }
            y += 4;
        }
        this.contentHeight = y + this.scroll - this.listTop;

        drawTooltipPanel(matrices, mouseX, mouseY);
        drawScrollbar(matrices);

        super.render(matrices, mouseX, mouseY, partialTicks);
    }

    private void drawRow(MatrixStack matrices, Row row, int y, boolean hover) {
        int left = this.listLeft;
        int right = left + this.listWidth;
        int top = Math.max(y, this.listTop);
        int bottom = Math.min(y + ROW_HEIGHT, this.listBottom);
        if (bottom <= top) {
            return;
        }
        fill(matrices, left, top, right, bottom, hover ? 0x60FFFFFF : 0x40000000);

        float fillFrac = row.fill();
        if (fillFrac >= 0.0f) {
            fill(matrices, left, top, left + (int) ((right - left) * fillFrac), bottom, 0x805A8CC8);
        }

        int textY = y + (ROW_HEIGHT - 8) / 2;
        if (textY >= this.listTop && textY + 8 <= this.listBottom) {
            this.font.draw(matrices, row.name(), left + 5, textY, 0xFFFFFF);
            String value = row.valueText();
            this.font.draw(matrices, value, right - 5 - this.font.width(value), textY, 0xD0D0D0);
        }
    }

    private void drawTooltipPanel(MatrixStack matrices, int mouseX, int mouseY) {
        Row target = this.dragging != null ? this.dragging : this.hovered;
        if (target == null) {
            return;
        }
        if (this.tooltipWidth == 0) {
            List<IReorderingProcessor> lines = new ArrayList<>();
            lines.addAll(this.font.split(new StringTextComponent(target.name()), 220));
            lines.addAll(this.font.split(new StringTextComponent(target.tooltip()), 220));
            String note = target.statusNote();
            if (note != null) {
                lines.addAll(this.font.split(new StringTextComponent("\u00a76" + note), 220));
            }
            renderTooltip(matrices, lines, mouseX, mouseY);
            return;
        }
        int left = this.tooltipLeft;
        int right = left + this.tooltipWidth;
        fill(matrices, left - 2, this.listTop - 2, right + 2, this.listBottom + 2, 0x50000000);

        int y = this.listTop + 4;
        for (IReorderingProcessor line : this.font.split(new StringTextComponent(target.name()),
                this.tooltipWidth - 8)) {
            this.font.draw(matrices, line, left + 4, y, 0xFFFFFF);
            y += 10;
        }
        y += 4;
        for (IReorderingProcessor line : this.font.split(new StringTextComponent(target.tooltip()),
                this.tooltipWidth - 8)) {
            if (y + 10 > this.listBottom) {
                break;
            }
            this.font.draw(matrices, line, left + 4, y, 0xB0B0B0);
            y += 10;
        }
        String note = target.statusNote();
        if (note != null && y + 14 <= this.listBottom) {
            y += 6;
            for (IReorderingProcessor line : this.font.split(new StringTextComponent(note),
                    this.tooltipWidth - 8)) {
                if (y + 10 > this.listBottom) {
                    break;
                }
                this.font.draw(matrices, line, left + 4, y, 0xE0B060);
                y += 10;
            }
        }
    }

    private void drawScrollbar(MatrixStack matrices) {
        int viewHeight = this.listBottom - this.listTop;
        if (this.contentHeight <= viewHeight) {
            return;
        }
        int barLeft = this.listLeft + this.listWidth + 2;
        int barHeight = Math.max(20, viewHeight * viewHeight / this.contentHeight);
        int barTop = this.listTop + (viewHeight - barHeight) * this.scroll
                / Math.max(1, this.contentHeight - viewHeight);
        fill(matrices, barLeft, barTop, barLeft + 3, barTop + barHeight, 0x80FFFFFF);
    }

    // ------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
        this.scroll -= (int) Math.round(amount * 24.0);
        clampScroll();
        return true;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            Row hit = rowAt(mouseX, mouseY);
            if (hit != null) {
                double frac = (mouseX - this.listLeft) / (double) Math.max(1, this.listWidth);
                hit.onClick(frac, hasShiftDown());
                if (hit.fill() >= 0.0f) {
                    this.dragging = hit;
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.dragging != null && button == 0) {
            double frac = (mouseX - this.listLeft) / (double) Math.max(1, this.listWidth);
            this.dragging.onDrag(frac);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (this.dragging != null && button == 0) {
            this.dragging = null;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    private Row rowAt(double mouseX, double mouseY) {
        if (mouseX < this.listLeft || mouseX > this.listLeft + this.listWidth
                || mouseY < this.listTop || mouseY > this.listBottom) {
            return null;
        }
        int y = this.listTop - this.scroll;
        for (Block block : activePage().blocks) {
            y += BLOCK_TITLE_HEIGHT;
            for (Row row : block.rows) {
                if (mouseY >= y && mouseY < y + ROW_HEIGHT) {
                    return row;
                }
                y += ROW_HEIGHT + ROW_GAP;
            }
            y += 4;
        }
        return null;
    }

    @Override
    public void tick() {
        if (this.search != null) {
            this.search.tick();
        }
    }

    @Override
    public void removed() {
        lastPage = this.currentPage;
        if (this.searchPage == null) {
            lastScroll = this.scroll;
        }
        super.removed();
    }

    @Override
    public void onClose() {
        lastPage = this.currentPage;
        if (this.searchPage == null) {
            lastScroll = this.scroll;
        }
        VulkanConfig.save();
        this.minecraft.setScreen(this.parent);
    }
}
