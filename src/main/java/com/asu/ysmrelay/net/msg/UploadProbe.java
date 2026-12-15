package com.asu.ysmrelay.net.msg;

import com.asu.ysmrelay.upload.UploadService;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * 客户端 → 服务端：上传前探测。
 *
 * <p>只带固定长度的 relay 模型键、文件字节数和原始文件名。旧哈希保留原值，
 * 具名 ID 根据完整规范文本生成键。服务端会用收到的模型源再次计算并核对。
 */
public final class UploadProbe {
    /** 保留旧协议字段名，模型键固定 32 字节。 */
    public static final int HASH_BYTES = 32;
    /** 文件名只是给人看的，服务端不据此拼路径。 */
    public static final int FILE_NAME_MAX = 200;

    public final long requestId;
    public final boolean automatic;
    public final byte[] blake3;
    public final long size;
    public final String fileName;

    public UploadProbe(long requestId, boolean automatic, byte[] blake3, long size, String fileName) {
        this.requestId = requestId;
        this.automatic = automatic;
        this.blake3 = blake3;
        this.size = size;
        this.fileName = fileName == null ? "" : fileName;
    }

    public static void encode(UploadProbe message, FriendlyByteBuf buffer) {
        buffer.writeVarLong(message.requestId);
        buffer.writeBoolean(message.automatic);
        buffer.writeByteArray(message.blake3);
        buffer.writeVarLong(message.size);
        buffer.writeUtf(message.fileName, FILE_NAME_MAX);
    }

    public static UploadProbe decode(FriendlyByteBuf buffer) {
        long requestId = buffer.readVarLong();
        boolean automatic = buffer.readBoolean();
        var hash = buffer.readByteArray(HASH_BYTES);
        var size = buffer.readVarLong();
        var name = buffer.readUtf(FILE_NAME_MAX);
        return new UploadProbe(requestId, automatic, hash, size, name);
    }

    public static void handle(UploadProbe message, Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        var sender = context.getSender();
        if (sender == null) {
            return;
        }
        if (message.blake3.length != HASH_BYTES || message.size < 0) {
            return;
        }
        UploadService.instance().onProbe(sender, message);
    }

    @Override
    public String toString() {
        return "UploadProbe{size=" + size + ", file=" + fileName + ", blake3="
            + Arrays.toString(Arrays.copyOf(blake3, Math.min(blake3.length, 4))) + "...}";
    }
}
