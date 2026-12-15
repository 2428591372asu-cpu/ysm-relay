package com.asu.ysmrelay.upload;

import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.natives.image.Image;
import java.io.IOException;
import org.jetbrains.annotations.Nullable;

public final class PreviewImages {
    private PreviewImages() {}

    /** 专用服务器也能读取。只有明确缺少预览图时才尝试模型图标。 */
    public static @Nullable PreviewImage embedded(ModelContent content) throws IOException {
        var view = content.modelFile();
        try (var image = view.readThumbnail(() -> false, content.chunks())) {
            if (image != null) {
                return decode(image, false);
            }
        }
        try (var icon = view.readIcon(() -> false, content.chunks())) {
            return icon == null ? null : decode(icon, true);
        }
    }

    public static PreviewImage decode(Image image, boolean icon) throws IOException {
        // 先检查大小，再让 native 解码，限制单次解码的临时 RGBA 占用。
        if (image.width() <= 0 || image.height() <= 0 || (long) image.width() * image.height() > 4096L * 4096) {
            throw new IOException("Invalid preview size");
        }
        try (var pixels = image.decodeToBuffer()) {
            return PreviewImage.copy(pixels.nio(), image.width(), image.height(), icon);
        }
    }
}
