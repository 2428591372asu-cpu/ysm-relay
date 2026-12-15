package com.asu.ysmrelay.config;

import com.asu.ysmrelay.net.RelayNetwork;
import com.asu.ysmrelay.net.msg.DataReply;
import com.asu.ysmrelay.net.msg.DataRequest;
import com.asu.ysmrelay.upload.PendingQueue;
import com.asu.ysmrelay.upload.UploadRegistry;
import com.asu.ysmrelay.ysm.YsmBridge;
import com.elfmcys.ysm.model.domain.Hash256;
import java.util.ArrayList;
import java.util.Comparator;
import net.minecraft.server.MinecraftServer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** 先限定可见范围，再搜索、稳定排序和分页。只为当前页查询磁盘大小。 */
public final class RelayLists {
    private RelayLists() {}

    public static void reply(ServerPlayer player, DataRequest request) {
        int kind = request.kind();
        var entries = new ArrayList<DataReply.Entry>();
        var mine = RelayPermissions.uuidOf(player);
        if (kind == DataRequest.KIND_MINE) {
            for (var entry : UploadRegistry.get().all()) {
                if (entry.uploaderId().equalsIgnoreCase(mine)) {
                    entries.add(new DataReply.Entry(entry.modelId(), entry.fileName(), entry.size(), ""));
                }
            }
        } else if (RelayPermissions.canUseMod(player)) {
            if (kind == DataRequest.KIND_MY_PENDING || kind == DataRequest.KIND_PENDING && RelayPermissions.canApprove(player)) {
                boolean own = kind == DataRequest.KIND_MY_PENDING;
                for (var entry : PendingQueue.get().list()) {
                    if (own && !entry.uploaderId().equalsIgnoreCase(mine)) continue;
                    var name = own || entry.uploaderName() == null || entry.uploaderName().isBlank()
                        ? entry.fileName() : entry.uploaderName() + " · " + entry.fileName();
                    entries.add(new DataReply.Entry(entry.modelId(), name, entry.size(), entry.reviewId()));
                }
            } else if (kind == DataRequest.KIND_MANAGED && RelayPermissions.canManage(player)) {
                YsmBridge.serverFiles().forEach((id, file) -> {
                    var uploaded = UploadRegistry.get().find(id);
                    var label = YsmBridge.displayName(id).filter(name -> !name.isBlank())
                        .or(() -> uploaded.map(UploadRegistry.Entry::fileName).filter(name -> !name.isBlank()))
                        .orElseGet(() -> file.getFileName().toString());
                    entries.add(new DataReply.Entry(id.toString(), label, 0L,
                        uploaded.map(UploadRegistry.Entry::uploaderName).orElse("")));
                });
                entries.sort(Comparator.comparing(DataReply.Entry::extra, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(DataReply.Entry::fileName, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(DataReply.Entry::modelId));
            } else if (kind == DataRequest.KIND_BLOCKED && RelayPermissions.canManage(player)) {
                var admin = com.asu.ysmrelay.admin.AuthAdmin.get();
                for (var id : admin.blockedModels()) {
                    var name = admin.blockedName(id);
                    entries.add(new DataReply.Entry(id.toString(), name.isBlank()
                        ? Component.translatable("screen.ysm_relay.manage.no_name").getString() : name, 0L,
                        UploadRegistry.get().find(id).map(UploadRegistry.Entry::uploaderName).orElse("")));
                }
                entries.sort(Comparator.comparing(DataReply.Entry::fileName, String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(DataReply.Entry::modelId));
            }
        }
        var page = DataReply.page(request, entries, RelayConfig.listMaxEntries());
        RelayNetwork.toPlayer(player, kind == DataRequest.KIND_MANAGED ? page.mapPage(RelayLists::withSize) : page);
    }

    private static DataReply.Entry withSize(DataReply.Entry item) {
        var file = YsmBridge.modelFile(Hash256.parse(item.modelId())).orElse(null);
        if (file == null) return item;
        try {
            return new DataReply.Entry(item.modelId(), item.fileName(), java.nio.file.Files.size(file), item.extra());
        } catch (java.io.IOException unavailable) {
            return item;
        }
    }

    public static void reviewChanged(MinecraftServer server, PendingQueue.Entry entry, boolean published) {
        if (server == null) return;
        for (var player : server.getPlayerList().getPlayers()) {
            try {
                if (!RelayNetwork.isAvailable(player.connection.connection)) continue;
                if (RelayPermissions.canUseMod(player) && RelayPermissions.canApprove(player)) {
                    RelayNetwork.toPlayer(player, DataReply.changed(DataRequest.KIND_PENDING));
                }
                if (player.getUUID().toString().equalsIgnoreCase(entry.uploaderId())) {
                    RelayNetwork.toPlayer(player, DataReply.changed(DataRequest.KIND_MY_PENDING));
                    if (published) RelayNetwork.toPlayer(player, DataReply.changed(DataRequest.KIND_MINE));
                }
            } catch (RuntimeException ignored) {
                // 玩家可能在异步审批完成前离开。
            }
        }
    }
}
