package com.asu.ysmrelay.upload;

import com.asu.ysmrelay.YsmRelay;
import com.asu.ysmrelay.config.RelayConfig;
import com.asu.ysmrelay.config.RelayLists;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.minecraft.server.MinecraftServer;

/** 耗时读取走工作线程。队列、权限、配额的最终判断，以及入库都在服务器线程串行执行。 */
public final class ReviewApprovals {
    private static final Set<String> ACTIVE = ConcurrentHashMap.newKeySet();

    private ReviewApprovals() {}

    public record Result(boolean approved, String message) {}

    public static void approve(MinecraftServer server, String id, BooleanSupplier permitted, Consumer<Result> done) {
        var entry = PendingQueue.validReviewId(id) ? PendingQueue.get().find(id) : null;
        if (entry == null || !ACTIVE.add(id)) {
            done.accept(new Result(false, entry == null ? "没有这个待审条目" : "该申请正在校验中"));
            return;
        }
        UploadService.instance().conversions().execute(() -> {
            ReviewSnapshot snapshot;
            try {
                snapshot = ReviewSnapshot.open(entry);
            } catch (IOException | RuntimeException | LinkageError error) {
                ACTIVE.remove(id);
                YsmRelay.LOGGER.warn("[ysm-relay] 核验待审原件失败 {}", id, error);
                server.execute(() -> done.accept(new Result(false, "核验失败，请检查待审原件或重新提交 " + id)));
                return;
            }
            if (!server.isRunning()) {
                snapshot.close();
                ACTIVE.remove(id);
                return;
            }
            server.execute(() -> {
                String failure;
                try (snapshot) {
                    failure = permitted.getAsBoolean() ? UploadService.instance().commitReview(entry, snapshot)
                        : "审批权限或处理模式已改变";
                } catch (IOException | RuntimeException | LinkageError error) {
                    YsmRelay.LOGGER.warn("[ysm-relay] 批准待审失败 {}", id, error);
                    failure = "批准失败，请检查模型目录和台账写入权限";
                } finally {
                    ACTIVE.remove(id);
                }
                if (failure == null) {
                    RelayLists.reviewChanged(server, entry, true);
                }
                done.accept(new Result(failure == null, failure == null
                    ? "已批准 " + id + "（" + entry.fileName() + "）" : failure));
            });
        });
    }

    public static void drain(MinecraftServer server, String mode, Consumer<String> done) {
        new Batch(server, mode, done).next();
    }

    /** 每次只准备一份快照，避免批量批准耗尽暂存空间。 */
    private static final class Batch {
        final MinecraftServer server;
        final String mode;
        final Consumer<String> done;
        final ArrayDeque<PendingQueue.Entry> remaining = new ArrayDeque<>(PendingQueue.get().list());
        int approved, rejected, kept;

        Batch(MinecraftServer server, String mode, Consumer<String> done) {
            this.server = server;
            this.mode = mode;
            this.done = done;
        }

        boolean current() {
            return server.isRunning() && mode.equals(RelayConfig.uploadMode());
        }

        void next() {
            while (!remaining.isEmpty() && current()) {
                var entry = remaining.removeFirst();
                var id = entry.reviewId();
                if (!PendingQueue.get().current(entry)) {
                    continue;
                }
                var cap = RelayConfig.autoApproveMaxBytes();
                if (cap > 0 && entry.size() > cap) {
                    if (mode.equals("full") && !ACTIVE.contains(id) && UploadService.instance().reject(id).removed()) {
                        rejected++;
                        continue;
                    }
                    kept++;
                    continue;
                }
                approve(server, id, () -> current() && (RelayConfig.autoApproveMaxBytes() <= 0
                    || entry.size() <= RelayConfig.autoApproveMaxBytes()), result -> {
                    if (result.approved()) approved++;
                    else kept++;
                    next();
                });
                return;
            }
            String summary = "[ysm-relay] 队列处理完成，批准 " + approved + "，拒绝 " + rejected
                + "，仍需人工 " + (kept + remaining.size());
            YsmRelay.LOGGER.info(summary);
            done.accept(summary);
        }
    }
}
