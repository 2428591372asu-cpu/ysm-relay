package com.asu.ysmrelay.net.msg;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

/** 服务端 → 客户端：一份列表面。 */
public final class DataReply {
    // 即使三个文本字段全部占用 UTF-8 最坏长度，单页加协议头仍小于 24 KiB。
    public static final int PAGE_LIMIT = 15;
    public static final int MAX_BYTES = 24 * 1024;

    /** 一行。{@code extra} 对「我的上传」是空串，对待审是 reviewId。 */
    public record Entry(String modelId, String fileName, long size, String extra) {
        public Entry {
            // 裁剪展示文字时不能截断代理对。操作使用的完整模型键和审核号单独保存。
            fileName = fileName == null ? "" : fileName.replace('\n', ' ').replace('\r', ' ');
            if (fileName.length() > 256) {
                int end = Character.isHighSurrogate(fileName.charAt(254)) ? 254 : 255;
                fileName = fileName.substring(0, end) + "…";
            }
            extra = extra == null ? "" : extra;
            if (modelId == null || modelId.length() > 128 || extra.length() > 128) {
                throw new IllegalArgumentException("Invalid relay list identifiers");
            }
        }

        boolean matches(String needle) {
            return needle.isEmpty() || fileName.toLowerCase(java.util.Locale.ROOT).contains(needle)
                || extra.toLowerCase(java.util.Locale.ROOT).contains(needle)
                || modelId.toLowerCase(java.util.Locale.ROOT).contains(needle);
        }
    }

    public final int kind;
    public final long id;
    public final int page;
    public final int rows;
    public final int total;
    public final List<Entry> entries;

    private DataReply(int kind, long id, int page, int rows, int total, List<Entry> entries) {
        this.kind = kind;
        this.id = id;
        this.page = page;
        this.rows = rows;
        this.total = total;
        this.entries = List.copyOf(entries);
        if (kind < DataRequest.KIND_MINE || kind > DataRequest.KIND_BLOCKED || id < 0 || total < 0
            || rows < 1 || rows > PAGE_LIMIT || page < 0 || page >= pages()
            || entries.size() != Math.min(rows, total - page * rows)) {
            throw new IllegalArgumentException("Invalid list page");
        }
    }

    public int pages() {
        return Math.max(0, total - 1) / rows + 1;
    }

    /** id=0 只提示打开的列表重取当前页，不携带任何模型信息。 */
    public static DataReply changed(int kind) {
        return new DataReply(kind, 0, 0, 1, 0, List.of());
    }

    public static DataReply page(DataRequest request, List<Entry> source, int maxRows) {
        String query = request.query().strip().toLowerCase(java.util.Locale.ROOT);
        var filtered = query.isEmpty() ? source : source.stream().filter(row -> row.matches(query)).toList();
        int size = Math.min(request.rows(), Math.max(1, maxRows));
        int page = Math.min(request.page(), Math.max(0, filtered.size() - 1) / size);
        int start = page * size;
        return new DataReply(request.kind(), request.id(), page, size, filtered.size(),
            filtered.subList(start, start + Math.min(size, filtered.size() - start)));
    }

    public DataReply mapPage(java.util.function.UnaryOperator<Entry> mapper) {
        return new DataReply(kind, id, page, rows, total, entries.stream().map(mapper).toList());
    }

    public static void encode(DataReply message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.kind);
        buffer.writeVarLong(message.id);
        buffer.writeVarInt(message.page);
        buffer.writeVarInt(message.rows);
        buffer.writeVarInt(message.total);
        buffer.writeVarInt(message.entries.size());
        for (var entry : message.entries) {
            buffer.writeUtf(entry.modelId(), 128);
            buffer.writeUtf(entry.fileName(), 256);
            buffer.writeVarLong(entry.size());
            buffer.writeUtf(entry.extra(), 128);
        }
    }

    public static DataReply decode(FriendlyByteBuf buffer) {
        int kind = buffer.readVarInt();
        long id = buffer.readVarLong();
        int page = buffer.readVarInt();
        int rows = buffer.readVarInt();
        int total = buffer.readVarInt();
        int count = buffer.readVarInt();
        if (count < 0 || count > PAGE_LIMIT) throw new IllegalArgumentException("Invalid list count");
        var entries = new ArrayList<Entry>(count);
        for (int index = 0; index < count; index++) {
            entries.add(new Entry(buffer.readUtf(128), buffer.readUtf(256), buffer.readVarLong(),
                buffer.readUtf(128)));
        }
        return new DataReply(kind, id, page, rows, total, entries);
    }

    public static void handle(DataReply message, Supplier<NetworkEvent.Context> contextSupplier) {
        if (com.asu.ysmrelay.client.ClientSettings.connected(contextSupplier.get().getNetworkManager())) {
            com.asu.ysmrelay.client.ClientLists.accept(message);
        }
    }
}
