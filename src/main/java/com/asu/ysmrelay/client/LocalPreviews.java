package com.asu.ysmrelay.client;

import com.asu.ysmrelay.YsmRelay;
import com.asu.ysmrelay.net.RelayNetwork;
import com.asu.ysmrelay.net.msg.PreviewAttachment;
import com.asu.ysmrelay.net.msg.PreviewReceipt;
import com.asu.ysmrelay.upload.ModelIdentity;
import com.asu.ysmrelay.upload.ModelIdentity.PreviewSource;
import com.asu.ysmrelay.upload.PreviewImage;
import com.asu.ysmrelay.upload.PreviewImages;
import com.asu.ysmrelay.upload.ReviewPicture;
import com.asu.ysmrelay.ysm.YsmAccess;
import com.elfmcys.ysm.model.service.ClientModelService;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;

/** 上传列表与待审补图共用 YSM 预览服务。临时容器由正在执行的任务持有到读取结束。 */
public final class LocalPreviews {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "ysm-relay-local-preview");
        thread.setDaemon(true);
        return thread;
    });
    private static volatile long latest;
    private static final ArrayDeque<Job> supplements = new ArrayDeque<>();

    private static PreviewAttachment sending;
    private static int attempts;
    private static int remaining;

    private LocalPreviews() {}

    static void reset() {
        latest = 0;
        supplements.clear();
        sending = null;
        attempts = remaining = 0;
    }

    private static void next(Job job) {
        if (supplements.peekFirst() != job) return;
        sending = null;
        supplements.removeFirst();
        while (!supplements.isEmpty() && !supplements.getFirst().current()) {
            supplements.removeFirst();
        }
        if (!supplements.isEmpty()) {
            supplements.getFirst().start();
        }
    }

    static void tick() {
        Job job = supplements.peekFirst();
        if (job == null) return;
        if (!job.current()) {
            next(job);
        } else if (--remaining <= 0) {
            if (sending == null || attempts >= 5) {
                YsmRelay.LOGGER.warn("[ysm-relay] 待审补图超时 review={}", job.review());
                next(job);
                return;
            }
            attempts++;
            remaining = 20 * (1 << Math.min(3, attempts - 1));
            try {
                RelayNetwork.toServer(sending);
            } catch (RuntimeException failure) {
                YsmRelay.LOGGER.debug("[ysm-relay] 待审补图发送失败，稍后重试", failure);
            }
        }
    }

    public static void confirm(PreviewReceipt receipt) {
        Job job = supplements.peekFirst();
        if (job != null && sending != null && sending.reviewId().equals(receipt.reviewId())
            && sending.modelId().equals(receipt.modelId()) && receipt.status() != PreviewReceipt.Status.RETRY) {
            next(job);
        }
    }

    static void cancel(long requestId) {
        if (latest == requestId) {
            latest = 0;
        }
    }

    static void load(long requestId, Path file) {
        latest = requestId;
        new Job(requestId, file, "", "", null).start();
    }

    /** 只有收到自己的待审回执才允许发送补图。点击上传列表的预览按钮没有网络副作用。 */
    static void supplement(Path file, String review, String key) {
        var connection = Minecraft.getInstance().getConnection();
        if (connection == null || !review.matches("[0-9a-f]{8}") || supplements.size() >= 256) {
            return;
        }
        supplements.addLast(new Job(0, file, review, key, new WeakReference<>(connection)));
        if (supplements.size() == 1) {
            supplements.getFirst().start();
        }
    }

    private record Job(long request, Path file, String review, String key,
                       WeakReference<ClientPacketListener> connection) {
        boolean uploading() {
            return connection != null;
        }

        boolean current() {
            if (!uploading()) {
                return PreviewListScreen.active(request) != null;
            }
            var client = Minecraft.getInstance().getConnection();
            return client != null && connection.get() == client && !ClientSettings.disabledByServer();
        }

        void start() {
            if (uploading()) remaining = 20 * 45;
            CompletableFuture.supplyAsync(this::open, IO)
                .thenComposeAsync(this::preview, Minecraft.getInstance())
                .whenCompleteAsync(this::deliver, Minecraft.getInstance());
        }

        PreviewSource open() {
            if (!uploading() && request != latest) {
                return null;
            }
            // 直放容器已在服务端强制验证过内嵌预览。
            if (uploading() && ModelIdentity.detect(file) == ModelIdentity.Format.CURRENT_CONTAINER) {
                return null;
            }
            try {
                var source = ModelIdentity.preview(file);
                boolean retained = false;
                try {
                    var content = source.content();
                    if (uploading() && (!key.equals(YsmAccess.key(YsmAccess.INSTANCE.identity(content)).toString())
                        || content.modelFile().thumbnailSource(content.chunks()) != null)) {
                        return null;
                    }
                    retained = true;
                    return source;
                } finally {
                    if (!retained) {
                        source.close();
                    }
                }
            } catch (IOException error) {
                throw new CompletionException(error);
            }
        }

        CompletableFuture<PreviewImage> preview(PreviewSource source) {
            if (source == null) {
                return CompletableFuture.completedFuture(null);
            }
            try {
                var screen = uploading() ? null : PreviewListScreen.active(request);
                if (!current() || (screen != null && screen.showMatchingModel(source.content()))) {
                    IO.execute(source::close);
                    return CompletableFuture.completedFuture(null);
                }
                var content = YsmAccess.INSTANCE.bindLocalPreview(source.content());
                return ClientModelService.instance().managementPreview(content, null).handleAsync((encoded, error) -> {
                    try (source; encoded) {
                        if (!uploading() && request != latest) {
                            return null;
                        }
                        if (error == null && encoded != null) {
                            try (var image = encoded.open()) {
                                var decoded = PreviewImages.decode(image, false);
                                return decoded;
                            }
                        }
                        return fallback(source, error);
                    } catch (IOException failure) {
                        throw new CompletionException(failure);
                    }
                }, IO);
            } catch (IOException | RuntimeException | LinkageError failure) {
                return CompletableFuture.supplyAsync(() -> {
                    try (source) {
                        return fallback(source, failure);
                    } catch (IOException error) {
                        throw new CompletionException(error);
                    }
                }, IO);
            }
        }

        PreviewImage fallback(PreviewSource source, Throwable error) throws IOException {
            var image = uploading() ? null : PreviewImages.embedded(source.content());
            if (image == null && error != null) {
                throw new CompletionException(error);
            }
            return image;
        }

        void deliver(PreviewImage image, Throwable failure) {
            if (!uploading()) {
                PreviewListScreen.localResult(request, image, failure);
                return;
            }
            if (supplements.peekFirst() != this) return;
            if (!current() || image == null) {
                if (failure != null) {
                    YsmRelay.LOGGER.debug("[ysm-relay] 未能生成待审补图 review={}", review, failure);
                }
                next(this);
                return;
            }
            CompletableFuture.supplyAsync(() -> ReviewPicture.pack(image), IO).whenCompleteAsync((pixels, error) -> {
                if (supplements.peekFirst() != this) return;
                if (error != null || !current()) {
                    next(this);
                    return;
                }
                sending = new PreviewAttachment(review, key, pixels);
                attempts = remaining = 0;
            }, Minecraft.getInstance());
        }
    }
}
