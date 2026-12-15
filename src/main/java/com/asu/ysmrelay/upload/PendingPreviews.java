package com.asu.ysmrelay.upload;

import com.asu.ysmrelay.YsmRelay;
import com.asu.ysmrelay.config.RelayPermissions;
import com.asu.ysmrelay.net.RelayNetwork;
import com.asu.ysmrelay.net.msg.PreviewAttachment;
import com.asu.ysmrelay.net.msg.PreviewReply;
import com.asu.ysmrelay.net.msg.PreviewReceipt;
import com.asu.ysmrelay.net.msg.PreviewReply.Status;
import com.asu.ysmrelay.net.msg.PreviewRequest;
import com.asu.ysmrelay.ysm.YsmAccess;
import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.level.ServerPlayer;

/** 解析工作有界排队，玩家归属和审批资格在服务器线程的请求与回包两端复核。 */
public final class PendingPreviews {
    private static final Set<UUID> ACTIVE = ConcurrentHashMap.newKeySet();
    private static final Set<String> SAVING = ConcurrentHashMap.newKeySet();
    private static final ThreadPoolExecutor WORKER = worker("preview", 8);
    private static final ThreadPoolExecutor SAVER = worker("picture", 32);

    private static ThreadPoolExecutor worker(String name, int capacity) {
        return new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(capacity), task -> {
            var thread = new Thread(task, "ysm-relay-review-" + name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private PendingPreviews() {}

    private static void receipt(ServerPlayer player, PreviewAttachment request, PreviewReceipt.Status status) {
        RelayNetwork.toPlayer(player, new PreviewReceipt(request.reviewId(), request.modelId(), status));
    }

    public static void supplement(ServerPlayer player, PreviewAttachment request) {
        var server = player.getServer();
        var pending = PendingQueue.get();
        var entry = pending.find(request.reviewId());
        if (server == null || entry == null || !entry.modelId().equals(request.modelId())
            || !RelayPermissions.canUseMod(player) || !player.getUUID().toString().equalsIgnoreCase(entry.uploaderId())) {
            receipt(player, request, PreviewReceipt.Status.CLOSED);
            return;
        }
        if (!SAVING.add(entry.reviewId())) {
            receipt(player, request, PreviewReceipt.Status.RETRY);
            return;
        }
        try {
            SAVER.execute(() -> {
                boolean saved = false;
                boolean stored = false;
                try {
                    if (pending.current(entry)) {
                        var file = PendingQueue.sourceFile(entry);
                        saved = ReviewPicture.save(file, request.pixels());
                        stored = saved || ReviewPicture.load(file) != null;
                        if (saved && pending.find(entry.reviewId()) == null) {
                            ReviewPicture.afterApproval(file.getParent());
                        }
                    }
                } catch (IOException | RuntimeException failure) {
                    if (pending.current(entry)) {
                        YsmRelay.LOGGER.warn("[ysm-relay] 待审补图未写入 review={}", entry.reviewId(), failure);
                    }
                } finally {
                    SAVING.remove(entry.reviewId());
                }
                boolean changed = saved;
                var status = stored ? PreviewReceipt.Status.STORED : PreviewReceipt.Status.RETRY;
                server.execute(() -> {
                    boolean current = pending.current(entry);
                    if (server.getPlayerList().getPlayer(player.getUUID()) == player) {
                        receipt(player, request, current ? status : PreviewReceipt.Status.CLOSED);
                    }
                    if (changed && current) {
                        com.asu.ysmrelay.config.RelayLists.reviewChanged(server, entry, false);
                    }
                });
            });
        } catch (RejectedExecutionException full) {
            SAVING.remove(entry.reviewId());
            receipt(player, request, PreviewReceipt.Status.RETRY);
        }
    }

    public static void request(ServerPlayer player, PreviewRequest request) {
        var server = player.getServer();
        if (server == null) {
            return;
        }
        var pending = PendingQueue.get();
        var entry = PendingQueue.validReviewId(request.reviewId()) ? pending.find(request.reviewId()) : null;
        long id = request.requestId();
        if (entry == null || !request.modelId().equals(entry.modelId()) || !allowed(player, entry)) {
            RelayNetwork.toPlayer(player, new PreviewReply(id, Status.UNAVAILABLE, null));
            return;
        }
        var playerId = player.getUUID();
        if (!ACTIVE.add(playerId)) {
            RelayNetwork.toPlayer(player, new PreviewReply(id, Status.BUSY, null));
            return;
        }
        try {
            WORKER.execute(() -> {
                PreviewReply result;
                try {
                    result = read(entry, id, request.view());
                } finally {
                    ACTIVE.remove(playerId);
                }
                server.execute(() -> {
                    if (server.getPlayerList().getPlayer(playerId) != player) {
                        return;
                    }
                    boolean current = pending.current(entry) && allowed(player, entry);
                    RelayNetwork.toPlayer(player, current ? result : new PreviewReply(id, Status.UNAVAILABLE, null));
                });
            });
        } catch (RejectedExecutionException full) {
            ACTIVE.remove(playerId);
            RelayNetwork.toPlayer(player, new PreviewReply(id, Status.BUSY, null));
        }
    }

    private static boolean allowed(ServerPlayer player, PendingQueue.Entry entry) {
        return RelayPermissions.canUseMod(player) && (RelayPermissions.canApprove(player)
            || player.getUUID().toString().equalsIgnoreCase(entry.uploaderId()));
    }

    private static PreviewReply read(PendingQueue.Entry entry, long requestId, int view) {
        if (!PendingQueue.get().current(entry)) {
            return new PreviewReply(requestId, Status.UNAVAILABLE, null);
        }
        try {
            var file = PendingQueue.sourceFile(entry);
            try (var snapshot = ReviewSnapshot.open(entry);
                 var source = ModelIdentity.preview(snapshot.file())) {
                var key = YsmAccess.key(YsmAccess.INSTANCE.identity(source.content()));
                if (!entry.modelId().equals(key.toString())) {
                    return new PreviewReply(requestId, Status.UNAVAILABLE, null);
                }
                if (view != 0) {
                    return new PreviewReply(requestId, Status.RENDERED, ReviewRenderer.render(source.content(), view));
                }
                var image = PreviewImages.embedded(source.content());
                if (image == null || image.icon()) {
                    var supplied = ReviewPicture.load(file);
                    if (supplied != null) {
                        return new PreviewReply(requestId, Status.SUPPLIED, supplied);
                    }
                }
                return new PreviewReply(requestId, image == null ? Status.MISSING : Status.READY, image);
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            YsmRelay.LOGGER.warn("[ysm-relay] 读取待审预览失败 review={}", entry.reviewId(), failure);
            return new PreviewReply(requestId, Status.FAILED, null);
        }
    }
}
