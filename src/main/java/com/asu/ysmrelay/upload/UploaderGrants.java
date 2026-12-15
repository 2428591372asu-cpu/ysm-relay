package com.asu.ysmrelay.upload;

import com.asu.ysmrelay.YsmRelay;
import com.asu.ysmrelay.admin.AuthAdmin;
import com.asu.ysmrelay.ysm.YsmBridge;
import com.elfmcys.ysm.model.domain.Hash256;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.level.ServerPlayer;

/** 私有模型的首次授权随上传记录持久化。明确的管理员策略始终优先。 */
public final class UploaderGrants {
    private static final Set<UploadRegistry.Entry> VERIFYING = ConcurrentHashMap.newKeySet();

    private UploaderGrants() {}

    public static void check(ServerPlayer player) {
        var server = player.getServer();
        if (server == null) {
            return;
        }
        for (var entry : UploadRegistry.get().awaitingGrant(player.getUUID().toString())) {
            var id = Hash256.parse(entry.modelId());
            if (AuthAdmin.get().manages(id)) {
                clear(entry);
                continue;
            }
            var file = YsmBridge.modelFile(id).orElse(null);
            if (file == null || entry.source() == null || !YsmBridge.restricted(id) || !VERIFYING.add(entry)) {
                continue;
            }
            UploadService.instance().conversions().execute(() -> {
                boolean matched = false;
                try {
                    matched = entry.source().matches(file);
                } catch (IOException | RuntimeException error) {
                    YsmRelay.LOGGER.warn("[ysm-relay] 无法核对私有上传 {}", id, error);
                } finally {
                    if (!matched || !server.isRunning()) {
                        VERIFYING.remove(entry);
                    } else {
                        server.execute(() -> {
                            try {
                                if (server.getPlayerList().getPlayer(player.getUUID()) == player) {
                                    deliver(player, entry, id, file);
                                }
                            } finally {
                                VERIFYING.remove(entry);
                            }
                        });
                    }
                }
            });
        }
    }

    private static void deliver(ServerPlayer player, UploadRegistry.Entry entry, Hash256 id, Path file) {
        if (!UploadRegistry.get().find(id).filter(entry::equals).isPresent()
            || !YsmBridge.modelFile(id).filter(file::equals).isPresent() || !YsmBridge.restricted(id)) {
            return;
        }
        try {
            if (!AuthAdmin.get().manages(id)) {
                YsmBridge.grant(player, List.of(id));
                if (!YsmBridge.grantsOf(player).contains(id)) {
                    return;
                }
            }
            clear(entry);
        } catch (RuntimeException failure) {
            YsmRelay.LOGGER.warn("[ysm-relay] 给上传者补发授权失败 {}", id, failure);
        }
    }

    private static void clear(UploadRegistry.Entry entry) {
        try {
            UploadRegistry.get().put(entry.withSource(entry.source(), false));
        } catch (IOException failure) {
            YsmRelay.LOGGER.warn("[ysm-relay] 上传授权状态未能写入台账 {}", entry.modelId(), failure);
        }
    }
}
