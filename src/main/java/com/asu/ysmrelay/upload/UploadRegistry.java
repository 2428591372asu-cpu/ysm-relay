package com.asu.ysmrelay.upload;

import com.elfmcys.ysm.model.domain.Hash256;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 上传者台账：谁、什么时候、上传了哪个模型。
 *
 * <p>为什么要自己存：YSM 的 {@code CatalogRecord} 只有 modelId / 路径 / 访问策略 / 展示信息，
 * 没有「来源」这一维。服主问「这个模型是谁传的」时，目录里答不上来。
 *
 * <p>modelId 只是目录索引。旧台账没有文件凭据，仍显示和计费，但不能自行删除。
 *
 * <p>写入是整文件替换（先写临时文件再原子移动），因为条目数量在几十到几百量级，
 * 比维护增量日志简单且不会出现半截 JSON。
 */
public final class UploadRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger("ysm_relay");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final UploadRegistry INSTANCE = new UploadRegistry();

    public static UploadRegistry get() {
        return INSTANCE;
    }

    /** 一条上传记录。{@code modelId} 是 64 位十六进制，方便直接进 JSON 和对比。 */
    public record Entry(String modelId, String uploaderId, String uploaderName, String fileName, long size,
        long uploadedAt, SourceStamp source, boolean grantPending) {
        public Entry withSource(SourceStamp stamp, boolean pending) {
            return new Entry(modelId, uploaderId, uploaderName, fileName, size, uploadedAt, stamp, pending);
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final LedgerFile ledger = new LedgerFile();
    private boolean loaded;

    private UploadRegistry() {}

    public static Path stateDir() {
        return FMLPaths.CONFIGDIR.get().resolve("ysm-relay");
    }

    public static Path stateFile() {
        return stateDir().resolve("uploads.json");
    }

    /** 保存成功后才发布到内存。审批和迁移失败时可用原条目恢复。 */
    public synchronized void put(Entry entry) throws IOException {
        loadOnce();
        var next = new LinkedHashMap<>(entries);
        next.put(entry.modelId().toLowerCase(java.util.Locale.ROOT), entry);
        save(next);
    }

    public synchronized Optional<Entry> find(Hash256 modelId) {
        loadOnce();
        return Optional.ofNullable(entries.get(modelId.toString()));
    }

    /** 按上传时间倒序，新的在前。 */
    public synchronized Collection<Entry> all() {
        loadOnce();
        var snapshot = new ArrayList<>(entries.values());
        snapshot.sort(Comparator.comparingLong(Entry::uploadedAt).reversed());
        return snapshot;
    }

    /** 删掉一条记录；模型被服主删除时调用。 */
    public synchronized boolean remove(Hash256 modelId) throws IOException {
        loadOnce();
        var next = new LinkedHashMap<>(entries);
        if (next.remove(modelId.toString()) == null) {
            return false;
        }
        save(next);
        return true;
    }

    synchronized List<Entry> awaitingGrant(String uploaderId) {
        loadOnce();
        return entries.values().stream().filter(entry -> entry.grantPending()
            && entry.uploaderId().equalsIgnoreCase(uploaderId)).toList();
    }

    public synchronized long totalBytes() {
        loadOnce();
        long total = 0;
        for (var entry : entries.values()) {
            total = UploadQuota.add(total, entry.size());
        }
        return total;
    }

    /** 某个玩家上传过多少字节。用于配合上传配额。 */
    public synchronized long bytesBy(String uploaderId) {
        loadOnce();
        var total = 0L;
        for (var entry : entries.values()) {
            if (entry.uploaderId().equalsIgnoreCase(uploaderId)) {
                total = UploadQuota.add(total, entry.size());
            }
        }
        return total;
    }

    // ------------------------------------------------------------------

    private void loadOnce() {
        if (loaded) {
            return;
        }
        loaded = true;
        var file = stateFile();
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            var json = Files.readString(file, StandardCharsets.UTF_8);
            List<Entry> list = GSON.fromJson(json, new TypeToken<List<Entry>>() {}.getType());
            if (list == null) {
                ledger.markIncomplete();
                return;
            }
            for (var entry : list) {
                if (entry == null || entry.modelId() == null || !entry.modelId().matches("[0-9a-fA-F]{64}")
                    || entry.uploaderId() == null || entry.size() < 0) {
                    ledger.markIncomplete();
                    continue;
                }
                entries.put(entry.modelId().toLowerCase(java.util.Locale.ROOT), entry);
            }
        } catch (IOException | RuntimeException failure) {
            ledger.markIncomplete();
            LOGGER.warn("[ysm-relay] 读取上传台账失败，下次保存前将备份原文件 {}", file, failure);
        }
    }

    private void save(Map<String, Entry> next) throws IOException {
        ledger.write(stateFile(), GSON.toJson(new ArrayList<>(next.values())));
        entries.clear();
        entries.putAll(next);
    }
}
