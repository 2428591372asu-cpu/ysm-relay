package com.asu.ysmrelay.net.msg;

import com.asu.ysmrelay.upload.PreviewImage;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import org.jetbrains.annotations.Nullable;

public record PreviewReply(long requestId, Status status, @Nullable PreviewImage image) {
    public enum Status {
        READY, MISSING, UNAVAILABLE, BUSY, FAILED, SUPPLIED, RENDERED
    }

    public PreviewReply {
        if ((status == Status.READY || status == Status.SUPPLIED || status == Status.RENDERED) != (image != null)) {
            throw new IllegalArgumentException("Unexpected preview payload");
        }
    }

    public static void encode(PreviewReply message, FriendlyByteBuf buffer) {
        buffer.writeVarLong(message.requestId);
        buffer.writeEnum(message.status);
        if (message.image != null) {
            buffer.writeVarInt(message.image.width());
            buffer.writeVarInt(message.image.height());
            buffer.writeBoolean(message.image.icon());
            buffer.writeByteArray(message.image.rgba());
        }
    }

    public static PreviewReply decode(FriendlyByteBuf buffer) {
        var requestId = buffer.readVarLong();
        var status = buffer.readEnum(Status.class);
        PreviewImage image = null;
        if (status == Status.READY || status == Status.SUPPLIED || status == Status.RENDERED) {
            int width = buffer.readVarInt();
            int height = buffer.readVarInt();
            boolean icon = buffer.readBoolean();
            image = new PreviewImage(width, height, buffer.readByteArray(PreviewImage.MAX_BYTES), icon);
        }
        return new PreviewReply(requestId, status, image);
    }

    public static void handle(PreviewReply message, Supplier<NetworkEvent.Context> context) {
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
            () -> () -> com.asu.ysmrelay.client.PreviewListScreen.accept(message));
    }
}
