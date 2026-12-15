package com.asu.ysmrelay.client;

import java.util.Locale;
import net.minecraft.client.gui.Font;

final class RelayUi {
    private RelayUi() {}

    static String size(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0);
    }

    static String shortKey(String id) {
        return id.length() > 12 ? id.substring(0, 12) + "…" : id;
    }

    static String trim(Font font, String text, int pixels) {
        if (font.width(text) <= pixels) {
            return text;
        }
        return font.plainSubstrByWidth(text, Math.max(0, pixels - font.width("…"))) + "…";
    }
}
