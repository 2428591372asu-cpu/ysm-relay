package com.asu.ysmrelay.client.gui;

import com.asu.ysmrelay.YsmRelay;
import com.asu.ysmrelay.client.ClientSettings;
import com.asu.ysmrelay.client.ClientUploads;
import com.asu.ysmrelay.client.RelayMissingScreen;
import com.asu.ysmrelay.client.SingleplayerUnavailableScreen;
import com.asu.ysmrelay.ysm.YsmBridge;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * YSM 会在切页和重建目录时清空自己的控件，所以在渲染后绘制入口、点击前拦截。
 * 只补一个模型分发设置入口，模型选择与浏览由 YSM 自己负责。
 */
@Mod.EventBusSubscriber(modid = YsmRelay.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class RelayModelScreenButtons {
    /** 与 YSM 主面板同宽同高，取自 PlayerModelScreen.java:178-179。 */
    private static final int PANEL_WIDTH = 420;
    private static final int PANEL_HEIGHT = 235;
    /** 分发按钮与面板之间的间距。 */
    private static final int GAP = 5;
    private static final int BUTTON_WIDTH = 108;
    private static final int BUTTON_HEIGHT = 14;

    /** YSM 面板的米白底色，与 YSM 自己的按钮文字同色。 */
    private static final int TEXT_COLOR = 0xFFF3EFE0;
    private static final int BORDER_COLOR = 0xFF7A7A7A;
    private static final int BORDER_COLOR_HOVER = 0xFFF3EFE0;
    private static final int BACKGROUND_COLOR = 0xCC2A2A2A;
    private static final int BACKGROUND_COLOR_HOVER = 0xCC3C3C3C;

    private RelayModelScreenButtons() {}

    /** 在 YSM 画完后补分发设置按钮。 */
    @SubscribeEvent
    public static void onRender(ScreenEvent.Render.Post event) {
        if (!YsmBridge.isYsmPlayerModelScreen(event.getScreen())) {
            return;
        }
        var screen = event.getScreen();
        var graphics = event.getGuiGraphics();
        var left = buttonLeft(screen);
        var top = buttonTop(screen);
        int w = buttonWidth(screen);
        boolean compact = w < BUTTON_WIDTH;
        var label = Component.translatable(compact ? "screen.ysm_relay.model_screen.compact"
            : "screen.ysm_relay.model_screen.upload");
        if (ClientUploads.busy()) {
            // 面板外面也要能看出「有上传在跑」，否则玩家以为点了没反应。
            label = label.copy().append(Component.literal("  ↑"));
        }
        drawButton(graphics, left, top, w, label, isInside(event.getMouseX(), event.getMouseY(), left, top, w));
    }

    @SubscribeEvent
    public static void onClick(ScreenEvent.MouseButtonPressed.Pre event) {
        if (event.getButton() != 0 || !YsmBridge.isYsmPlayerModelScreen(event.getScreen())) {
            return;
        }
        var screen = event.getScreen();
        var left = buttonLeft(screen);
        var top = buttonTop(screen);
        int w = buttonWidth(screen);
        if (!isInside(event.getMouseX(), event.getMouseY(), left, top, w)) {
            return;
        }
        event.setCanceled(true);
        var minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            // 没进世界就没有模型根可扫，弹面板只会是一片空列表。
            return;
        }
        if (ClientSettings.isRelayMissing()) {
            minecraft.setScreen(new RelayMissingScreen(event.getScreen()));
            return;
        }
        if (SingleplayerUnavailableScreen.isActive()) {
            minecraft.setScreen(new SingleplayerUnavailableScreen(event.getScreen()));
            return;
        }
        minecraft.setScreen(new com.asu.ysmrelay.client.SettingsScreen(event.getScreen()));
    }

    private static int buttonLeft(Screen screen) {
        return Math.max(2, (screen.width - PANEL_WIDTH) / 2);
    }

    private static int buttonTop(Screen screen) {
        return Math.min(screen.height - BUTTON_HEIGHT - 2, (screen.height + PANEL_HEIGHT) / 2 + GAP);
    }

    private static int buttonWidth(Screen screen) {
        return screen.height < 278 ? 65 : BUTTON_WIDTH;
    }

    private static boolean isInside(double mouseX, double mouseY, int left, int top, int w) {
        return mouseX >= left && mouseX < left + w
            && mouseY >= top && mouseY < top + BUTTON_HEIGHT;
    }

    private static void drawButton(GuiGraphics graphics, int x, int y, int w, Component label, boolean hovered) {
        var border = hovered ? BORDER_COLOR_HOVER : BORDER_COLOR;
        var background = hovered ? BACKGROUND_COLOR_HOVER : BACKGROUND_COLOR;
        graphics.fill(x - 1, y - 1, x + w + 1, y + BUTTON_HEIGHT + 1, border);
        graphics.fill(x, y, x + w, y + BUTTON_HEIGHT, background);

        var font = Minecraft.getInstance().font;
        var textX = x + (w - font.width(label)) / 2;
        var textY = y + (BUTTON_HEIGHT - font.lineHeight) / 2 + 1;
        graphics.drawString(font, label, textX, textY, TEXT_COLOR, false);
    }
}
