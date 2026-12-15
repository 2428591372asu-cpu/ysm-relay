package com.asu.ysmrelay.net.msg;

import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

/** 回执绑定到审核号和模型键。队列繁忙时才需要再次发送。 */
public record PreviewReceipt(String reviewId, String modelId, Status status) {
    public enum Status { STORED, RETRY, CLOSED }

    public static void encode(PreviewReceipt receipt, FriendlyByteBuf out) {
        out.writeUtf(receipt.reviewId, 8);
        out.writeUtf(receipt.modelId, 64);
        out.writeEnum(receipt.status);
    }

    public static PreviewReceipt decode(FriendlyByteBuf in) {
        return new PreviewReceipt(in.readUtf(8), in.readUtf(64), in.readEnum(Status.class));
    }

    public static void handle(PreviewReceipt message, Supplier<NetworkEvent.Context> context) {
        if (com.asu.ysmrelay.client.ClientSettings.connected(context.get().getNetworkManager())) {
            com.asu.ysmrelay.client.LocalPreviews.confirm(message);
        }
    }
}
