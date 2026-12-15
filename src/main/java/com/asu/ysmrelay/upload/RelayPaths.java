package com.asu.ysmrelay.upload;

import com.asu.ysmrelay.ysm.YsmAccess;
import java.nio.file.Path;

/** 由当前 YSM 提供扫描根。暂存和待审均为根外的独立目录。 */
public final class RelayPaths {
    private RelayPaths() {}

    /** 由 YSM 决定使用全局还是本地的默认模型根。 */
    public static Path uploadRoot() {
        return YsmAccess.INSTANCE.uploadRoot();
    }

    /** 双根版使用 auth 根，单根版使用模型根下的 relay-auth 目录。 */
    public static Path authRoot() {
        return YsmAccess.INSTANCE.authRoot();
    }

    /**
     * 未完成上传的暂存目录。
     *
     * <p>必须放在模型根的外面：模型根会被 YSM 递归扫描，半截文件虽然因为扩展名不会被认成模型，
     * 但也没有理由让它出现在会被扫描的树里。
     */
    public static Path stagingRoot() {
        var root = uploadRoot();
        var parent = root.getParent();
        return (parent == null ? root : parent).resolve("relay-staging");
    }

    /**
     * 待审内容的独立目录，{@code relay-pending/<reviewId>/}。
     *
     * <p><b>必须与 {@link #stagingRoot()} 分开</b>，这不是洁癖：staging 有 600 秒的
     * {@code sweepStagingOnce}，「服务器重启 + 待审超过 10 分钟」之后任意玩家上传一次就会把
     * 待审文件删掉，而 pending.json 的记录还在 —— 服主批准时文件已经不存在。
     * 两个目录的 TTL 语义不同（分钟级 vs 天级），所以物理上必须分开。
     *
     * <p>暂存总量上限 {@code maxStagingBytes} 统计的是两者之和：它们吃的是同一块磁盘。
     */
    public static Path pendingRoot() {
        var root = uploadRoot();
        var parent = root.getParent();
        return (parent == null ? root : parent).resolve("relay-pending");
    }
}
