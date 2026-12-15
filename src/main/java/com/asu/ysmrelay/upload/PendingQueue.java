package com.asu.ysmrelay.upload;

import com.asu.ysmrelay.config.RelayConfig;
import com.elfmcys.ysm.model.domain.Hash256;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 待审队列：上传收妥但服主还没决定的那批内容。
 *
 * <p>文件落在 {@code relay-pending/<reviewId>/}，与传输残片的 {@code relay-staging/} 物理分开：
 * 前者按天级 TTL，后者按分钟级，混在一起会被传输清理顺手删掉。
 *
 * <p>本类同时实现 {@link PendingIndex}，探测阶段的「第四处判重」直接查它。
 */
public final class PendingQueue implements PendingIndex {
    private static final Logger LOGGER = LoggerFactory.getLogger("ysm_relay");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final PendingQueue INSTANCE = new PendingQueue();

    /** 一条待审记录。{@code relative} 是相对待审根目录的路径，便于整体搬迁。 */
    public record Entry(String reviewId, String modelId, String uploaderId, String uploaderName, String fileName,
        long size, String relative, long createdAt, String identity, String sha256) {
        Entry withDigest(String digest) {
            return new Entry(reviewId, modelId, uploaderId, uploaderName, fileName, size, relative, createdAt,
                identity, digest);
        }
    }

    private final Map<String, Entry> byReview = new LinkedHashMap<>();
    private final Map<String, String> reviewByModel = new LinkedHashMap<>();
    private final LedgerFile ledger = new LedgerFile();
    private boolean loaded;

    public static PendingQueue get() {
        return INSTANCE;
    }

    private PendingQueue() {}

    public static Path root() {
        return RelayPaths.pendingRoot();
    }

    public static Path stateFile() {
        return FMLPaths.CONFIGDIR.get().resolve("ysm-relay").resolve("pending.json");
    }

    public static Path directoryOf(String reviewId) {
        if (!validReviewId(reviewId)) {
            throw new IllegalArgumentException("Invalid review ID");
        }
        return root().resolve(reviewId);
    }

    /** 预览与审批读取同一条台账指向的文件，兼容 1.5.x 的相对路径。 */
    public static Path sourceFile(Entry entry) throws IOException {
        if (!validReviewId(entry.reviewId()) || entry.relative() == null) {
            throw new IOException("待审记录无效");
        }
        var directory = directoryOf(entry.reviewId()).toAbsolutePath().normalize();
        var source = root().resolve(entry.relative()).toAbsolutePath().normalize();
        if (!directory.equals(source.getParent()) || !Files.isRegularFile(source, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            || !directory.toRealPath().equals(root().toRealPath().resolve(entry.reviewId()))
            || !source.toRealPath().getParent().equals(directory.toRealPath())) {
            throw new IOException("未找到对应的待审模型");
        }
        return source;
    }

    public synchronized void discard(Entry entry) throws IOException {
        if (!validReviewId(entry.reviewId()) || !current(entry)) {
            throw new IOException("该申请已处理或内容已变更");
        }
        removeEntry(entry.reviewId());
        deleteQuietly(directoryOf(entry.reviewId()));
    }

    public synchronized void loadOnce() {
        if (loaded) {
            return;
        }
        loaded = true;
        var file = stateFile();
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            List<Entry> list = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8),
                new TypeToken<List<Entry>>() {}.getType());
            if (list == null) {
                ledger.markIncomplete();
                return;
            }
            var now = System.currentTimeMillis();
            var ttl = RelayConfig.pendingTtlHours() * 3600_000L;
            for (var entry : list) {
                if (entry == null || !validReviewId(entry.reviewId()) || entry.modelId() == null
                    || !entry.modelId().matches("[0-9a-fA-F]{64}") || entry.uploaderId() == null
                    || entry.relative() == null || entry.size() < 0 || byReview.containsKey(entry.reviewId())
                    || reviewByModel.containsKey(entry.modelId().toLowerCase(Locale.ROOT))) {
                    ledger.markIncomplete();
                    continue;
                }
                if (ttl > 0L && now - entry.createdAt() > ttl) {
                    deleteQuietly(directoryOf(entry.reviewId()));
                    continue;
                }
                byReview.put(entry.reviewId(), entry);
                reviewByModel.put(entry.modelId().toLowerCase(Locale.ROOT), entry.reviewId());
            }
        } catch (IOException | RuntimeException failure) {
            ledger.markIncomplete();
            LOGGER.warn("[ysm-relay] 读取待审队列失败，下次保存前将备份原文件", failure);
        }
    }

    public synchronized void add(Entry entry) throws IOException {
        loadOnce();
        var key = entry.modelId().toLowerCase(Locale.ROOT);
        if (!validReviewId(entry.reviewId()) || byReview.containsKey(entry.reviewId()) || reviewByModel.containsKey(key)) {
            throw new IOException("审核号或模型已在队列中");
        }
        var next = new LinkedHashMap<>(byReview);
        next.put(entry.reviewId(), entry);
        save(next);
        reviewByModel.put(key, entry.reviewId());
    }

    /** 旧记录首次通过内容标识校验时保存摘要，以后只接受这份字节。 */
    synchronized void pin(Entry entry, String digest) throws IOException {
        var current = find(entry.reviewId());
        if (entry.withDigest(digest).equals(current)) {
            return;
        }
        if (!entry.equals(current) || entry.sha256() != null) {
            throw SourceStamp.changed();
        }
        var next = new LinkedHashMap<>(byReview);
        next.put(entry.reviewId(), entry.withDigest(digest));
        save(next);
    }

    synchronized boolean current(Entry entry) {
        var stored = find(entry.reviewId());
        return stored != null && (entry.equals(stored)
            || entry.sha256() == null && entry.equals(stored.withDigest(null)));
    }

    /** 按 reviewId 查。 */
    public synchronized Entry find(String reviewId) {
        loadOnce();
        return byReview.get(reviewId);
    }

    /** 按创建时间倒序的快照。 */
    public synchronized List<Entry> list() {
        loadOnce();
        var snapshot = new ArrayList<>(byReview.values());
        snapshot.sort(Comparator.comparingLong(Entry::createdAt).reversed());
        return snapshot;
    }

    private void removeEntry(String reviewId) throws IOException {
        var next = new LinkedHashMap<>(byReview);
        var entry = next.remove(reviewId);
        if (entry != null) {
            save(next);
            reviewByModel.remove(entry.modelId().toLowerCase(Locale.ROOT));
        }
    }

    /** reviewId 只允许 8 位小写十六进制：它会被拼进路径，必须挡住路径穿越。 */
    public static boolean validReviewId(String reviewId) {
        if (reviewId == null || reviewId.length() != 8) {
            return false;
        }
        for (var index = 0; index < 8; index++) {
            var ch = reviewId.charAt(index);
            if (!((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    /** 本人撤回：只删自己的、且 reviewId 合法。成功返回被删的条目。 */
    public synchronized Entry withdraw(String reviewId, String uploaderId) throws IOException {
        loadOnce();
        if (!validReviewId(reviewId) || uploaderId == null) {
            return null;
        }
        var entry = byReview.get(reviewId);
        if (entry == null || entry.uploaderId() == null
            || !entry.uploaderId().equalsIgnoreCase(uploaderId)) {
            return null;
        }
        removeEntry(reviewId);
        deleteQuietly(directoryOf(reviewId));
        return entry;
    }

    /** 某个人当前有多少条在等待审核。 */
    public synchronized int countByUploader(String uploaderId) {
        loadOnce();
        if (uploaderId == null || uploaderId.isEmpty()) {
            return 0;
        }
        var needle = uploaderId.toLowerCase(Locale.ROOT);
        var count = 0;
        for (var entry : byReview.values()) {
            if (entry.uploaderId() != null && entry.uploaderId().toLowerCase(Locale.ROOT).equals(needle)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public synchronized boolean contains(Hash256 modelId) {
        loadOnce();
        return reviewByModel.containsKey(modelId.toString().toLowerCase(Locale.ROOT));
    }

    @Override
    public synchronized int size() {
        loadOnce();
        return byReview.size();
    }

    private void save(Map<String, Entry> next) throws IOException {
        ledger.write(stateFile(), GSON.toJson(new ArrayList<>(next.values())));
        byReview.clear();
        byReview.putAll(next);
    }

    private static void deleteQuietly(Path path) {
        try (var stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException ignored) {
                    // 残留由下次 TTL 清理兜底
                }
            });
        } catch (IOException ignored) {
            // 目录本来就不存在
        }
    }
}
