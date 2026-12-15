package com.asu.ysmrelay.upload;

import java.nio.ByteBuffer;

/** 预览通信只传有明确尺寸上限的 RGBA 像素，不向审核者发送源模型或服务器路径。 */
public record PreviewImage(int width, int height, byte[] rgba, boolean icon) {
    public static final int MAX_SIDE = 320;
    public static final int MAX_BYTES = MAX_SIDE * MAX_SIDE * 4;
    // 单个客户端上行包限制为 32 KiB，保留足够的协议开销。
    public static final int ATTACHMENT_BYTES = 28 * 1024;

    public PreviewImage {
        if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE
            || rgba.length != width * height * 4) {
            throw new IllegalArgumentException("Invalid preview dimensions");
        }
    }

    public static PreviewImage copy(ByteBuffer source, int width, int height, boolean icon) {
        return scaled(source, width, height, icon, MAX_SIDE, MAX_BYTES);
    }

    public PreviewImage attachment() {
        return scaled(ByteBuffer.wrap(rgba), width, height, false, 128, ATTACHMENT_BYTES - 5);
    }

    private static PreviewImage scaled(ByteBuffer source, int width, int height, boolean icon, int side, int bytes) {
        if (width <= 0 || height <= 0 || (long) width * height > source.remaining() / 4) {
            throw new IllegalArgumentException("Truncated preview pixels");
        }
        double factor = Math.min(Math.min(1.0, (double) side / Math.max(width, height)),
            Math.sqrt(bytes / (4.0 * width * height)));
        int scaledWidth = Math.max(1, (int) (width * factor));
        int scaledHeight = Math.max(1, (int) (height * factor));
        var rgba = new byte[scaledWidth * scaledHeight * 4];
        if (factor == 1.0) {
            source.get(source.position(), rgba);
        } else {
            for (int y = 0; y < scaledHeight; y++) {
                int sourceRow = (int) ((y + 0.5) * height / scaledHeight);
                for (int x = 0; x < scaledWidth; x++) {
                    int sourceCol = (int) ((x + 0.5) * width / scaledWidth);
                    int offset = source.position() + (sourceRow * width + sourceCol) * 4;
                    source.get(offset, rgba, (y * scaledWidth + x) * 4, 4);
                }
            }
        }
        return new PreviewImage(scaledWidth, scaledHeight, rgba, icon);
    }
}
