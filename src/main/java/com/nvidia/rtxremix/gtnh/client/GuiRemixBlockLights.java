package com.nvidia.rtxremix.gtnh.client;

import com.nvidia.rtxremix.gtnh.terrain.BlockLightIntensityControls;
import com.nvidia.rtxremix.gtnh.terrain.BlockLightIntensityControls.Category;
import cpw.mods.fml.client.config.GuiSlider;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.resources.I18n;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;

/**
 * In-game per-category block-light intensity multiplier tuning panel with live
 * preview, matching upstream {@code RtxBlockLightsScreen}.
 */
final class GuiRemixBlockLights extends GuiScreen {
    private static final int SAVE = 100, CANCEL = 101, RESET = 102;
    private final GuiScreen parent;
    private final Map<Category, Float> original;
    private final EnumMap<Category, Float> edited = new EnumMap<>(Category.class);
    private int panelWidth;
    private boolean saved;
    private String error;

    GuiRemixBlockLights(GuiScreen parent) {
        this.parent = parent;
        this.original = BlockLightIntensityControls.snapshot();
        this.edited.putAll(original);
    }

    @Override
    public void initGui() {
        panelWidth = Math.min(248, Math.max(168, width * 45 / 100));
        rebuild();
    }

    private void rebuild() {
        buttonList.clear();
        int x = 8;
        int innerWidth = panelWidth - 16;
        Category[] categories = Category.values();
        int y = 32;
        int spacing = Math.min(24, Math.max(20, (height - 76) / Math.max(1, categories.length)));
        for (int i = 0; i < categories.length; i++) {
            Category cat = categories[i];
            int percent = Math.round(edited.getOrDefault(cat, BlockLightIntensityControls.DEFAULT_MULTIPLIER) * 100.0f);
            GuiSlider slider = new GuiSlider(i, x, y, innerWidth, 18, "", "",
                    BlockLightIntensityControls.MIN_PERCENT, BlockLightIntensityControls.MAX_PERCENT,
                    percent, false, false, s -> {
                        int rounded = (s.getValueInt() / 10) * 10;
                        float mult = rounded / 100.0f;
                        edited.put(cat, mult);
                        BlockLightIntensityControls.set(cat, mult);
                        s.displayString = caption(cat, rounded);
                    });
            slider.displayString = caption(cat, (percent / 10) * 10);
            buttonList.add(slider);
            y += spacing;
        }
        int footerWidth = (innerWidth - 8) / 3;
        int footerY = height - 26;
        buttonList.add(new GuiButton(RESET, x, footerY, footerWidth, 20, I18n.format("rtxremix.gui.reset")));
        buttonList.add(new GuiButton(CANCEL, x + footerWidth + 4, footerY, footerWidth, 20, I18n.format("gui.cancel")));
        buttonList.add(new GuiButton(SAVE, x + (footerWidth + 4) * 2, footerY, footerWidth, 20,
                I18n.format("rtxremix.gui.save_short")));
    }

    @Override
    protected void actionPerformed(GuiButton button) {
        if (button.id == SAVE) {
            try {
                BlockLightIntensityControls.save(edited);
                saved = true;
                mc.displayGuiScreen(parent);
            } catch (IOException saveError) {
                RemixClient.LOG.warn("Unable to save RTX Remix block light intensity settings.", saveError);
                error = I18n.format("rtxremix.gui.save_failed");
            }
        } else if (button.id == CANCEL) {
            mc.displayGuiScreen(parent);
        } else if (button.id == RESET) {
            for (Category c : Category.values()) edited.put(c, BlockLightIntensityControls.DEFAULT_MULTIPLIER);
            BlockLightIntensityControls.applyAll(edited);
            rebuild();
        }
    }

    @Override
    public boolean doesGuiPauseGame() { return false; }

    @Override
    public void onGuiClosed() {
        if (!saved) BlockLightIntensityControls.applyAll(original);
    }

    @Override
    protected void keyTyped(char key, int code) {
        if (code == 1) mc.displayGuiScreen(parent);
        else super.keyTyped(key, code);
    }

    @Override
    public void drawScreen(int x, int y, float partialTicks) {
        if (mc.theWorld == null) drawDefaultBackground();
        drawRect(0, 0, panelWidth, height, 0xec15191f);
        drawVerticalLine(panelWidth, 0, height, 0xff526070);
        drawString(fontRendererObj, I18n.format("rtxremix.gui.blocklights.title"), 8, 10, 0xffffff);
        int previewX = panelWidth + 10;
        String status = I18n.format(RemixClient.wantsTerrain() ? "rtxremix.gui.live" : "rtxremix.gui.preview_off");
        int statusWidth = fontRendererObj.getStringWidth(status);
        drawRect(previewX - 4, 6, previewX + statusWidth + 4, 21, 0xc015191f);
        drawString(fontRendererObj, status, previewX, 10, 0xffffff);
        if (error != null) drawString(fontRendererObj, error, 8, height - 39, 0xff8888);
        super.drawScreen(x, y, partialTicks);
    }

    private static String caption(Category cat, int percent) {
        String name = I18n.format(cat.langKey());
        return percent == 0 ? name + "  " + I18n.format("options.off") : name + "  " + percent + "%";
    }
}
