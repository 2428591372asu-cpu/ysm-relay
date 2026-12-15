package com.asu.ysmrelay.upload;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** 保存前保留无法完整读取的原始台账，防止下一次写入把可恢复的记录覆盖。调用方持有台账锁。 */
final class LedgerFile {
    private boolean incomplete;

    void markIncomplete() {
        incomplete = true;
    }

    void write(Path file, String json) throws IOException {
        Files.createDirectories(file.getParent());
        if (incomplete && Files.exists(file)) {
            var backup = file.resolveSibling(file.getFileName() + ".invalid-" + System.currentTimeMillis() + ".bak");
            Files.copy(file, backup);
            incomplete = false;
        }
        var temporary = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, json, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
