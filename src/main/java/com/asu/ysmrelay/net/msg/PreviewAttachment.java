package com.asu.ysmrelay.net.msg;

import com.asu.ysmrelay.upload.PendingPreviews;
import com.asu.ysmrelay.upload.PreviewImage;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

/** 只有服务端已确认的待审上传才会补图。内容是有界像素，不传模型或文件路径。 */
public record PreviewAttachment(String reviewId, String modelId, byte[] pixels) {
    public PreviewAttachment {
        if (!reviewId.matches("[0-9a-f]{8}") || !modelId.matches("[0-9a-f]{64}")
            || pixels.length == 0 || pixels.length > PreviewImage.ATTACHMENT_BYTES) {
            throw new IllegalArgumentException("Invalid review attachment");
        }
    }

    public static void encode(PreviewAttachment value, FriendlyByteBuf buffer) {
        buffer.writeUtf(value.reviewId, 8);
        buffer.writeUtf(value.modelId, 64);
        buffer.writeByteArray(value.pixels);
    }

    public static PreviewAttachment decode(FriendlyByteBuf buffer) {
        String review = buffer.readUtf(8);
        String key = buffer.readUtf(64);
        return new PreviewAttachment(review, key, buffer.readByteArray(PreviewImage.ATTACHMENT_BYTES));
    }

    public static void handle(PreviewAttachment message, Supplier<NetworkEvent.Context> context) {
        var player = context.get().getSender();
        if (player != null) {
            PendingPreviews.supplement(player, message);
        }
    }
}
