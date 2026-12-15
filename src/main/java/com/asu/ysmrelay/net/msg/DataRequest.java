package com.asu.ysmrelay.net.msg;

import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

/** 客户端 → 服务端：请求一份列表面（自己的上传 / 待审队列）。 */
public record DataRequest(int kind, long id, int page, int rows, String query) {
    public static final int MAX_QUERY = 194;

    public DataRequest {
        if (kind < KIND_MINE || kind > KIND_BLOCKED || id <= 0 || page < 0 || rows < 1
            || rows > DataReply.PAGE_LIMIT || query == null || query.length() > MAX_QUERY) {
            throw new IllegalArgumentException("Invalid list request");
        }
    }
    public static final int KIND_MINE = 0;
    public static final int KIND_PENDING = 1;
    public static final int KIND_MY_PENDING = 2;
    /** 服主「模型管理」列表：目录里所有模型 + 上传者。 */
    public static final int KIND_MANAGED = 3;
    /** 服主「拉黑名单」：被禁止再次上传的模型。 */
    public static final int KIND_BLOCKED = 4;

    public static void encode(DataRequest message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.kind);
        buffer.writeVarLong(message.id);
        buffer.writeVarInt(message.page);
        buffer.writeVarInt(message.rows);
        buffer.writeUtf(message.query, MAX_QUERY);
    }

    public static DataRequest decode(FriendlyByteBuf buffer) {
        return new DataRequest(buffer.readVarInt(), buffer.readVarLong(), buffer.readVarInt(),
            buffer.readVarInt(), buffer.readUtf(MAX_QUERY));
    }

    public static void handle(DataRequest message, Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        var sender = context.getSender();
        if (sender == null) {
            return;
        }
        com.asu.ysmrelay.config.RelayLists.reply(sender, message);
    }
}
