package com.asu.ysmrelay.upload;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import org.jetbrains.annotations.Nullable;

/** 补图只保存一帧定长像素，尺寸与压缩输入各有独立上限。 */
public final class ReviewPicture {
    private static final String FILE = ".relay-preview.rgba";
    private static final int HEADER = 5;
    private static final int RAW = 0;
    private static final int DEFLATE = 1;

    private ReviewPicture() {}

    /** 优先保留 YSM 原图的分辨率。压缩后仍超出单包预算时才缩小。 */
    public static byte[] pack(PreviewImage source) {
        var output = new byte[PreviewImage.ATTACHMENT_BYTES];
        var compressor = new Deflater();
        try {
            compressor.setInput(source.rgba());
            compressor.finish();
            int length = compressor.deflate(output, HEADER, output.length - HEADER);
            if (compressor.finished()) {
                header(output, source, DEFLATE);
                return Arrays.copyOf(output, length + HEADER);
            }
        } finally {
            compressor.end();
        }
        var small = source.attachment();
        header(output, small, RAW);
        System.arraycopy(small.rgba(), 0, output, HEADER, small.rgba().length);
        return Arrays.copyOf(output, HEADER + small.rgba().length);
    }

    private static void header(byte[] output, PreviewImage image, int format) {
        ByteBuffer.wrap(output).put((byte) format).putShort((short) image.width()).putShort((short) image.height());
    }

    static @Nullable PreviewImage unpack(byte[] bytes) {
        if (bytes.length <= HEADER || bytes.length > PreviewImage.ATTACHMENT_BYTES) {
            return null;
        }
        var buffer = ByteBuffer.wrap(bytes);
        int format = buffer.get();
        int width = buffer.getShort();
        int height = buffer.getShort();
        if (width < 1 || width > PreviewImage.MAX_SIDE || height < 1 || height > PreviewImage.MAX_SIDE) {
            return null;
        }
        int length = width * height * 4;
        if (format == RAW && buffer.remaining() == length) {
            return new PreviewImage(width, height, Arrays.copyOfRange(bytes, HEADER, bytes.length), false);
        }
        if (format != DEFLATE) {
            return null;
        }
        byte[] rgba = new byte[length];
        var inflater = new Inflater();
        try {
            inflater.setInput(bytes, HEADER, bytes.length - HEADER);
            if (inflater.inflate(rgba) != length || !inflater.finished() || inflater.getRemaining() != 0) {
                return null;
            }
            return new PreviewImage(width, height, rgba, false);
        } catch (DataFormatException invalid) {
            return null;
        } finally {
            inflater.end();
        }
    }

    static boolean save(Path source, byte[] bytes) throws IOException {
        var file = source.resolveSibling(FILE);
        if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) || unpack(bytes) == null) {
            return false;
        }
        var temporary = Files.createTempFile(file.getParent(), ".picture-", ".tmp");
        try {
            Files.write(temporary, bytes, StandardOpenOption.WRITE);
            Files.move(temporary, file);
            return true;
        } catch (FileAlreadyExistsException ignored) {
            return false;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static @Nullable PreviewImage load(Path source) throws IOException {
        var path = source.resolveSibling(FILE);
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            return unpack(input.readNBytes(PreviewImage.ATTACHMENT_BYTES + 1));
        }
    }

    /** 只清理已经移走源模型的审批目录。目录中有其他内容时保留它们。 */
    static void afterApproval(Path directory) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Files.deleteIfExists(directory.resolve(FILE));
        Files.deleteIfExists(directory);
    }
}
