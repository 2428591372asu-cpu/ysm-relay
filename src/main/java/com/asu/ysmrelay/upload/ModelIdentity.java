package com.asu.ysmrelay.upload;

import com.elfmcys.ysm.format.container.AssetContainerConstant;
import com.asu.ysmrelay.ysm.YsmAccess;
import com.elfmcys.ysm.format.parser.DefaultAnimationFilter;
import com.elfmcys.ysm.model.catalog.RawModelImporter;
import com.elfmcys.ysm.model.catalog.content.DirectContainerAdmission;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.format.vfs.Directory;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.natives.NativeArchive;
import com.elfmcys.ysm.natives.legacy.LegacyModelImporter;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * 算一个模型源的「模型标识」。
 *
 * <p>YSM 的模型文件分三种，各走各的读取路径，混用必错：
 * <ul>
 *   <li><b>当前资产容器</b>：头部 {@code EF BB BF YSGP2}，用 {@link ManagedContainer#openDirect} 直接读元数据；</li>
 *   <li><b>旧版 V3 加密容器</b>：头部 {@code EF BB BF YSGP} 但没有 {@code 2}，必须用
 *       {@link LegacyModelImporter#stage} 转成当前容器才能拿到标识；</li>
 *   <li><b>V1/V2 原始归档与 zip/7z</b>：交给 {@code NativeArchive} 打开后解析原始资源。</li>
 * </ul>
 *
 * <p>早期版本只实现了第三条，新格式与 V3 加密模型于是全被判「不支持」。
 */
public final class ModelIdentity {
    /** 文件格式分类。 */
    public enum Format {
        CURRENT_CONTAINER, LEGACY_V3, RAW_OR_ARCHIVE
    }

    private static final byte[] BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final byte[] YSGP = {'Y', 'S', 'G', 'P'};

    private ModelIdentity() {}

    /** 只读文件头判断格式，不解析内容。 */
    public static Format detect(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return Format.RAW_OR_ARCHIVE;
        }
        byte[] head;
        try (InputStream in = Files.newInputStream(file)) {
            head = in.readNBytes(16);
        } catch (IOException failure) {
            return Format.RAW_OR_ARCHIVE;
        }
        if (head.length >= AssetContainerConstant.HEAD.length
            && Arrays.equals(AssetContainerConstant.HEAD,
                Arrays.copyOfRange(head, 0, AssetContainerConstant.HEAD.length))) {
            return Format.CURRENT_CONTAINER;
        }
        if (head.length >= 7 && Arrays.equals(BOM, Arrays.copyOfRange(head, 0, 3))
            && Arrays.equals(YSGP, Arrays.copyOfRange(head, 3, 7))) {
            return Format.LEGACY_V3;
        }
        return Format.RAW_OR_ARCHIVE;
    }

    /**
     * 计算模型标识。
     *
     * @param source 模型文件（{@code .mxc/.ysm/.zip/.7z}）或含 {@code ysm.json}/{@code main.json} 的目录
     * @throws IOException 打不开、不是合法模型、或 native 不可用
     */
    public static Hash256 of(Path source) throws IOException {
        return YsmAccess.key(inspect(source, false));
    }

    /** 旧包和原始压缩包也必须用收到的文件重新计算身份，不能按客户端声明入账。 */
    static String inspect(Path source, boolean requirePreview) throws IOException {
        var api = YsmAccess.INSTANCE;
        if (Files.isDirectory(source)) {
            try (var directory = new Directory(source)) {
                return api.scan(directory);
            }
        }
        var format = detect(source);
        if (format == Format.RAW_OR_ARCHIVE) {
            try (var archive = NativeArchive.open(source.toString())) {
                return api.scan(archive);
            }
        }
        if (format == Format.LEGACY_V3) {
            var temporary = Files.createTempDirectory("ysm-relay-legacy-check");
            try {
                return api.identity(new LegacyModelImporter().stage(source, temporary));
            } finally {
                deleteQuietly(temporary);
            }
        }
        var content = api.open(source);
        try {
            if (requirePreview) {
                DirectContainerAdmission.requireEmbeddedPreview(content);
            }
            return api.identity(content);
        } finally {
            content.representation().close();
        }
    }

    /** 只借用直放文件。转换出的预览容器在独立临时目录中，绝不加入正式模型目录。 */
    public static PreviewSource preview(Path source) throws IOException {
        var format = detect(source);
        if (format == Format.CURRENT_CONTAINER) {
            return new PreviewSource(YsmAccess.INSTANCE.open(source), null);
        }
        var temporary = Files.createTempDirectory("ysm-relay-preview");
        try {
            Path staged;
            if (format == Format.LEGACY_V3) {
                staged = new LegacyModelImporter().stage(source, temporary).stagedContainer();
            } else {
                var importer = new RawModelImporter(DefaultAnimationFilter.keepAll());
                try (var captured = importer.capture(source)) {
                    staged = importer.convert(captured, temporary).stagedContainer();
                }
            }
            return new PreviewSource(YsmAccess.INSTANCE.open(staged), temporary);
        } catch (IOException | RuntimeException | Error failure) {
            deleteQuietly(temporary);
            throw failure;
        }
    }

    public record PreviewSource(ModelContent content, Path temporary) implements AutoCloseable {
        @Override
        public void close() {
            try {
                content.representation().close();
            } finally {
                if (temporary != null) {
                    deleteQuietly(temporary);
                }
            }
        }
    }

    private static void deleteQuietly(Path directory) {
        try (Stream<Path> stream = Files.walk(directory)) {
            stream.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException ignored) {
                    // 临时文件残留下次开机清
                }
            });
        } catch (IOException ignored) {
            // 目录已经不存在
        }
    }
}
