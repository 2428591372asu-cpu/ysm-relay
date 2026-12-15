package com.asu.ysmrelay.admin;

import com.asu.ysmrelay.YsmRelay;
import com.asu.ysmrelay.upload.RelayPaths;
import com.asu.ysmrelay.upload.SourceStamp;
import com.asu.ysmrelay.upload.UploadRegistry;
import com.asu.ysmrelay.ysm.YsmBridge;
import com.asu.ysmrelay.ysm.YsmAccess;
import com.elfmcys.ysm.model.domain.Hash256;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;

/** 只操作目录快照指向的逻辑源文件。缓存、目录型模型、其他根和同名副本均由 YSM 管理。 */
public final class ModelPlacement {
    /** 模型可能所处的目录根。UNKNOWN 表示不在 relay 认得的两个根里（例如 builtin 或另一个全局根）。 */
    public enum Root {
        CUSTOM,
        AUTH,
        UNKNOWN
    }

    /**
     * 一次搬迁的结果。
     *
     * @param moved  是否真的发生了移动
     * @param from   移动前的根
     * @param to     目标根
     * @param file   当前磁盘上的文件；模型没有文件支撑时为空
     * @param message 给人看的结论，可直接回显到命令
     */
    public record Result(boolean moved, Root from, Root to, Path file, String message) {}

    private ModelPlacement() {}

    /** 模型当前所在的根。 */
    public static Root rootOf(Hash256 modelId) {
        var file = YsmBridge.modelFile(modelId).orElse(null);
        return file == null ? Root.UNKNOWN : rootOfFile(file);
    }

    /** 按磁盘路径判断根；不查目录，纯路径比较。 */
    public static Root rootOfFile(Path file) {
        var absolute = file.toAbsolutePath().normalize();
        if (absolute.startsWith(normalized(RelayPaths.authRoot()))) {
            return Root.AUTH;
        }
        if (absolute.startsWith(normalized(RelayPaths.uploadRoot()))) {
            return Root.CUSTOM;
        }
        return Root.UNKNOWN;
    }

    /**
     * 把模型搬到目标根，然后触发重扫。
     *
     * <p>不覆盖同名目标文件：目标已存在直接失败，避免把别的模型的容器顶掉。
     */
    public static Result moveTo(Hash256 modelId, Root target) {
        if (target == Root.UNKNOWN) {
            return new Result(false, Root.UNKNOWN, target, null, "目标根不能是 unknown");
        }
        var source = YsmBridge.modelFile(modelId).orElse(null);
        if (source == null) {
            return new Result(false, Root.UNKNOWN, target, null, "该模型没有文件支撑（内置模型），无法搬迁");
        }
        source = source.toAbsolutePath().normalize();
        var from = rootOfFile(source);
        if (from == target) {
            return new Result(false, from, target, source, "模型已经在 " + target.name().toLowerCase() + " 根，无需迁移");
        }
        if (from == Root.UNKNOWN) {
            return new Result(false, from, target, source,
                "模型不在 relay 认得的 custom/auth 根内（当前路径 " + source + "），拒绝迁移");
        }

        var targetRoot = normalized(target == Root.AUTH ? RelayPaths.authRoot() : RelayPaths.uploadRoot());
        var sourceRoot = normalized(from == Root.AUTH ? RelayPaths.authRoot() : RelayPaths.uploadRoot());
        Path relative;
        try {
            relative = sourceRoot.relativize(source);
        } catch (IllegalArgumentException notChild) {
            relative = source.getFileName();
        }
        var destination = targetRoot.resolve(relative);

        try {
            if (!isModelSource(source, sourceRoot)) {
                return new Result(false, from, target, source, "仅支持搬迁模型根内的普通文件");
            }
            YsmAccess.INSTANCE.checkDestination(destination, YsmBridge.identity(modelId).orElseThrow(),
                target == Root.AUTH);
            Files.createDirectories(destination.getParent());
            if (!destination.getParent().toRealPath().startsWith(targetRoot.toRealPath())) {
                return new Result(false, from, target, source, "迁移目标超出模型根");
            }
            if (Files.exists(destination)) {
                return new Result(false, from, target, source,
                    "目标位置已被占用：" + destination + "（未覆盖）");
            }
            var entry = UploadRegistry.get().find(modelId).orElse(null);
            boolean bound = entry != null && entry.source() != null && entry.source().matches(source);
            Files.move(source, destination);
            if (bound) {
                try {
                    UploadRegistry.get().put(entry.withSource(SourceStamp.bind(destination, entry.source().sha256()),
                        target == Root.AUTH && entry.grantPending()));
                } catch (IOException | RuntimeException failure) {
                    restore(destination, source, failure);
                    throw failure;
                }
            }
        } catch (IOException failure) {
            YsmRelay.LOGGER.warn("[ysm-relay] 迁移模型文件失败 {} -> {}", source, destination, failure);
            return new Result(false, from, target, source,
                "迁移失败：" + failure.getMessage() + "（文件可能正被 YSM 占用；建议在上传时就选好根）");
        }

        reloadQuietly("迁移模型 " + shortId(modelId) + " 到 " + target.name().toLowerCase());
        return new Result(true, from, target, destination,
            "已迁移到 " + target.name().toLowerCase() + " 根：" + destination.getFileName());
    }

    /** 一次删除的结果。 */
    public record DeleteResult(boolean deleted, Path file, String message) {}

    public static DeleteResult deleteOwn(Hash256 modelId, java.util.UUID owner) {
        var record = UploadRegistry.get().find(modelId).orElse(null);
        if (record == null || !owner.toString().equalsIgnoreCase(record.uploaderId()) || record.source() == null) {
            return new DeleteResult(false, null, "上传归属缺少文件凭据，请联系管理员核对");
        }
        return delete(modelId, record);
    }

    public static DeleteResult delete(Hash256 modelId) {
        return delete(modelId, null);
    }

    private static DeleteResult delete(Hash256 modelId, UploadRegistry.Entry owner) {
        var file = YsmBridge.modelFile(modelId).orElse(null);
        if (file == null) {
            return new DeleteResult(false, null, "没有可删除的模型源文件");
        }
        var root = rootOfFile(file);
        try {
            if (root == Root.UNKNOWN || !isModelSource(file, root == Root.AUTH
                ? RelayPaths.authRoot() : RelayPaths.uploadRoot())) {
                return new DeleteResult(false, file, "仅支持删除模型根内的普通源文件");
            }
            if (owner != null && !owner.source().at(file)) {
                return new DeleteResult(false, file, "目录当前指向其他文件，请联系管理员核对");
            }
            // 隔离已选中的实际文件后校验，避免摘要计算期间原路径被其他文件替换。
            var held = file.resolveSibling(".relay-delete-" + java.util.UUID.randomUUID() + ".tmp");
            var registry = UploadRegistry.get();
            var before = registry.find(modelId).orElse(null);
            Files.move(file, held);
            boolean removed = false;
            try {
                if (owner != null && (!owner.equals(before) || !owner.source().sha256().equals(SourceStamp.digest(held)))) {
                    throw new IOException("模型源文件已变更，请联系管理员核对");
                }
                removed = registry.remove(modelId);
                Files.delete(held);
            } catch (IOException | RuntimeException failure) {
                restore(held, file, failure);
                if (removed && before != null) {
                    try {
                        registry.put(before);
                    } catch (IOException rollback) {
                        failure.addSuppressed(rollback);
                    }
                }
                throw failure;
            }
            return new DeleteResult(true, file, "已删除 " + file.getFileName());
        } catch (IOException | RuntimeException failure) {
            YsmRelay.LOGGER.warn("[ysm-relay] 删除源文件失败 {}", file, failure);
            return new DeleteResult(false, file, "文件校验或台账更新失败，请联系管理员核对");
        }
    }

    private static void restore(Path held, Path original, Throwable failure) {
        try {
            Files.move(held, original);
        } catch (IOException rollback) {
            failure.addSuppressed(rollback);
            YsmRelay.LOGGER.error("[ysm-relay] 还原失败，请手动核对 {} 和 {}", held, original, rollback);
        }
    }

    static boolean isModelSource(Path file, Path root) throws IOException {
        return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
            && normalized(file).startsWith(normalized(root))
            && file.toRealPath().startsWith(root.toRealPath());
    }

    /** 触发一次目录重扫；失败只记日志，不抛给命令调用方。 */
    public static void reloadQuietly(String reason) {
        try {
            YsmBridge.reloadServerCatalog().whenComplete((outcome, failure) -> {
                if (failure != null) {
                    YsmRelay.LOGGER.error("[ysm-relay] {} 后重扫目录失败", reason, failure);
                    return;
                }
                YsmRelay.LOGGER.info("[ysm-relay] {} 后重扫目录：{} 个模型，{} 个错误", reason, outcome.modelCount(),
                    outcome.errorCount());
            });
        } catch (RuntimeException failure) {
            YsmRelay.LOGGER.error("[ysm-relay] {} 后无法触发重扫（服务端模型服务未就绪？）", reason, failure);
        }
    }

    private static Path normalized(Path path) {
        return path.toAbsolutePath().normalize();
    }

    private static String shortId(Hash256 modelId) {
        return modelId.toString().substring(0, 12);
    }
}
