package com.asu.ysmrelay.ysm;

import com.elfmcys.ysm.format.parser.RawCompileResult;
import com.elfmcys.ysm.format.vfs.VirtualFileSystem;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogRecord;
import com.elfmcys.ysm.model.domain.Hash256;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerPlayer;
import org.jetbrains.annotations.Nullable;

/** 兼容两个都标为 3.0-dev 的 YSM API。共用的服务端入口不能引用客户端类型。 */
public interface YsmAccess {
    YsmAccess INSTANCE = load("com.asu.ysmrelay.ysm.CurrentYsmAccess", LegacyYsmAccess::new);

    static <T> T load(String currentClass, Supplier<T> legacy) {
        var loader = YsmAccess.class.getClassLoader();
        try {
            Class.forName("com.elfmcys.ysm.model.domain.ModelId", false, loader);
        } catch (ClassNotFoundException oldApi) {
            return legacy.get();
        }
        try {
            @SuppressWarnings("unchecked")
            var current = (T) Class.forName(currentClass, true, loader).getConstructor().newInstance();
            return current;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("缺少 YSM ModelId 适配层 " + currentClass, failure);
        }
    }

    /** 旧哈希仍用原 32 字节。具名 ID 以规范文本生成固定长度的 relay 索引，授权时使用原 ID。 */
    static Hash256 key(String identity) {
        if (identity.startsWith("hash:")) {
            return Hash256.parse(identity.substring(5));
        }
        if (identity.indexOf('/') < 0) {
            return Hash256.parse(identity);
        }
        try {
            var text = "ysm-relay:model-id:" + identity;
            return new Hash256(MessageDigest.getInstance("SHA-256").digest(
                text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    record Reload(boolean success, int modelCount, int errorCount) {}

    Path uploadRoot();
    Path authRoot();
    void checkDestination(Path destination, String identity, boolean restricted) throws IOException;

    ModelContent open(Path file) throws IOException;
    ModelContent bindLocalPreview(ModelContent content) throws IOException;
    String identity(ModelContent content);
    String identity(RawCompileResult compiled);
    String scan(VirtualFileSystem source) throws IOException;
    @Nullable Path sourceFile(CatalogRecord record);
    CompletableFuture<Reload> reload();
    boolean grant(ServerPlayer player, String identity);
    boolean revoke(ServerPlayer player, String identity);
}
