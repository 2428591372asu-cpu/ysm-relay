package com.asu.ysmrelay.upload;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 逻辑 ModelId 允许复用。归属和审批需要同时绑定实际源文件与内容。 */
public record SourceStamp(String path, String sha256) {
    public static SourceStamp bind(Path file, String digest) throws IOException {
        if (digest == null || !digest.matches("[a-f0-9]{64}") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("无法确认模型源文件");
        }
        return new SourceStamp(file.toRealPath().toString(), digest);
    }

    public boolean at(Path file) throws IOException {
        return path != null && sha256 != null && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
            && file.toRealPath().equals(Path.of(path));
    }

    public boolean matches(Path file) throws IOException {
        return at(file) && sha256.equals(digest(file));
    }

    public static String digest(Path file) throws IOException {
        return read(file, OutputStream.nullOutputStream(), Long.MAX_VALUE);
    }

    /** 只批准已经验过的这份快照。原件保持在待审目录，直到两个台账都已写入。 */
    public static String snapshot(Path file, Path copy, long size, String expected) throws IOException {
        if (Files.size(file) != size) {
            throw changed();
        }
        try (var out = Files.newOutputStream(copy, StandardOpenOption.WRITE,
                StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS)) {
            String actual = read(file, out, size);
            if (expected != null && !actual.equals(expected)) {
                throw changed();
            }
            return actual;
        }
    }

    private static String read(Path file, OutputStream out, long size) throws IOException {
        try (var input = new DigestInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS),
                MessageDigest.getInstance("SHA-256"))) {
            byte[] buffer = new byte[64 * 1024];
            long remaining = size;
            for (int n; (n = input.read(buffer)) != -1;) {
                if (n > remaining) {
                    throw changed();
                }
                out.write(buffer, 0, n);
                remaining -= n;
            }
            if (size != Long.MAX_VALUE && remaining != 0) {
                throw changed();
            }
            return HexFormat.of().formatHex(input.getMessageDigest().digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static IOException changed() {
        return new IOException("待审文件已变更，请撤回后重新提交");
    }
}
