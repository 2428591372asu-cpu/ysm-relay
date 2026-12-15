package com.asu.ysmrelay.net.msg;

import com.asu.ysmrelay.upload.PendingPreviews;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

/** 请求只接受审核编号和列表里的模型键。传输序号用于淘汰快速换行时迟到的结果。 */
public record PreviewRequest(long requestId, String reviewId, String modelId, int view) {
    public PreviewRequest {
        if (view < 0 || view > 4) throw new IllegalArgumentException("Unknown review view");
    }

    public static void encode(PreviewRequest request, FriendlyByteBuf buffer) {
        buffer.writeVarLong(request.requestId);
        buffer.writeUtf(request.reviewId, 8);
        buffer.writeUtf(request.modelId, 64);
        buffer.writeByte(request.view);
    }

    public static PreviewRequest decode(FriendlyByteBuf buffer) {
        return new PreviewRequest(buffer.readVarLong(), buffer.readUtf(8), buffer.readUtf(64), buffer.readUnsignedByte());
    }

    public static void handle(PreviewRequest request, Supplier<NetworkEvent.Context> context) {
        var player = context.get().getSender();
        if (player != null) {
            PendingPreviews.request(player, request);
        }
    }
}
