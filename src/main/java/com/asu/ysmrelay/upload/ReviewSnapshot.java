package com.asu.ysmrelay.upload;

import com.asu.ysmrelay.ysm.YsmAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 只在工作线程读取待审原件。审批与预览检查同一个摘要，绝不按文件时间推断相等。 */
record ReviewSnapshot(Path file, String identity, String sha256) implements AutoCloseable {
    static ReviewSnapshot open(PendingQueue.Entry entry) throws IOException {
        var pending = PendingQueue.get();
        if (!pending.current(entry)) {
            throw new IOException("申请已处理");
        }
        Path source = PendingQueue.sourceFile(entry);
        String name = source.getFileName().toString();
        String suffix = name.lastIndexOf('.') < 0 ? ".ysm" : name.substring(name.lastIndexOf('.'));
        Files.createDirectories(RelayPaths.stagingRoot());
        Path copy = Files.createTempFile(RelayPaths.stagingRoot(), "review-", suffix);
        boolean retained = false;
        try {
            String digest = SourceStamp.snapshot(source, copy, entry.size(), entry.sha256());
            String identity = entry.identity();
            if (identity == null || entry.sha256() == null) {
                if (Files.getLastModifiedTime(source).toMillis() > entry.createdAt() + 2000L) {
                    throw SourceStamp.changed();
                }
                identity = ModelIdentity.inspect(copy, true);
            }
            if (!YsmAccess.key(identity).toString().equalsIgnoreCase(entry.modelId())) {
                throw SourceStamp.changed();
            }
            if (entry.sha256() == null) {
                pending.pin(entry, digest);
            }
            retained = true;
            return new ReviewSnapshot(copy, identity, digest);
        } finally {
            if (!retained) {
                Files.deleteIfExists(copy);
            }
        }
    }

    @Override
    public void close() {
        try {
            Files.deleteIfExists(file);
        } catch (IOException failure) {
            com.asu.ysmrelay.YsmRelay.LOGGER.warn("[ysm-relay] 审核快照清理失败 {}", file, failure);
        }
    }
}
