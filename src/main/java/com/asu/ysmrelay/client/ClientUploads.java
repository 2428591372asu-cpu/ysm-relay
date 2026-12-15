package com.asu.ysmrelay.client;

import com.asu.ysmrelay.net.RelayNetwork;
import com.asu.ysmrelay.net.msg.ProbeReply;
import com.asu.ysmrelay.net.msg.UploadAbort;
import com.asu.ysmrelay.net.msg.UploadChunk;
import com.asu.ysmrelay.net.msg.UploadProbe;
import com.asu.ysmrelay.net.msg.UploadProgress;
import com.asu.ysmrelay.net.msg.UploadResult;
import com.asu.ysmrelay.upload.ModelIdentity;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 每次探测独立编号，整批固定在发起连接上。只有当前任务可以推进队列。 */
public final class ClientUploads {
    private static final Logger LOGGER = LoggerFactory.getLogger("ysm_relay");

    public enum Phase {
        IDLE, HASHING, PROBING, SENDING, DONE
    }

    /** 单个文件在这一批里的结局。面板据此给每行画状态位。 */
    public enum Outcome {
        /** 已入队，还没轮到。 */
        QUEUED,
        /** 正在算标识 / 探测 / 传输。 */
        RUNNING,
        /** 服务端已入库。 */
        COMMITTED,
        /** 服务端已有同内容模型。 */
        ALREADY,
        /** 内容已收下，等服主审批。 */
        AWAITING,
        /** 被服务端拒绝（配额、策略、标识不符等）。 */
        REJECTED,
        /** 客户端或服务端出错。 */
        FAILED,
        /** 玩家主动取消。 */
        CANCELLED
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "ysm-relay-client-upload");
        thread.setDaemon(true);
        return thread;
    });

    /** 让出时单次最长睡多久。分段睡是为了取消能在一小段内生效。 */
    private static final long PACING_SLICE_MILLIS = 50L;

    // 作业的创建、退出与切换只发生在客户端线程。工作线程只写自己那一份进度。
    private static final ArrayDeque<Path> pending = new ArrayDeque<>();
    private static final Map<Path, Outcome> outcomes = new java.util.LinkedHashMap<>();
    private static long sequence;
    private static volatile Job active;
    private static int batchTotal;
    private static String statusLine = "";
    private static String lastDetail = "";

    private static final class Job {
        final long request = ++sequence;
        final Path file;
        final net.minecraft.network.Connection connection;
        final boolean automatic;
        Phase phase = Phase.HASHING;
        byte[] modelId;
        long transfer;
        volatile float progress;
        volatile String status;
        volatile long lastActivity = System.nanoTime();

        Job(Path file, net.minecraft.network.Connection connection, boolean automatic) {
            this.file = file;
            this.connection = connection;
            this.automatic = automatic;
            status = (batchTotal > 1 ? file.getFileName() + "：" : "") + "正在计算模型标识…";
        }

        boolean connected() {
            var listener = Minecraft.getInstance().getConnection();
            return listener != null && listener.getConnection() == connection && connection.isConnected();
        }

        void abort() {
            if (phase != Phase.HASHING && connected()) {
                try {
                    RelayNetwork.toServer(connection, new UploadAbort(request, transfer));
                } catch (RuntimeException failure) {
                    LOGGER.debug("[ysm-relay] 上传连接已关闭", failure);
                }
            }
        }
    }

    private ClientUploads() {}

    public static Phase phase() {
        return active == null ? Phase.IDLE : active.phase;
    }

    public static String statusLine() {
        return active == null ? statusLine : active.status;
    }

    public static float progress() {
        return active == null ? 0 : active.progress;
    }

    public static boolean busy() {
        return active != null;
    }

    public static int queuedCount() {
        return pending.size();
    }

    public static Outcome outcomeOf(Path file) {
        return file == null ? null : outcomes.get(file);
    }

    public static String start(Path file) {
        return file == null ? "找不到文件" : enqueue(List.of(file));
    }

    public static String enqueue(List<Path> files) {
        return enqueue(files, false);
    }

    static String enqueue(List<Path> files, boolean automatic) {
        if (busy()) return "已有一次上传在进行中";
        var listener = Minecraft.getInstance().getConnection();
        if (listener == null || ClientSettings.isRelayMissing()) return "服务器没有可用的 relay 连接";
        if (automatic && !ClientAutoUpload.allowed()) return "当前服务端未允许自动上传";
        var accepted = new java.util.LinkedHashSet<Path>();
        if (files != null) {
            for (var file : files) {
                if (file != null && Files.isRegularFile(file)) {
                    accepted.add(file);
                }
            }
        }
        if (accepted.isEmpty()) return "选中的文件都不存在了";
        outcomes.clear();
        pending.clear();
        pending.addAll(accepted);
        accepted.forEach(file -> outcomes.put(file, Outcome.QUEUED));
        batchTotal = accepted.size();
        lastDetail = "";
        advance(listener.getConnection(), automatic);
        return null;
    }

    public static void cancel() {
        stop("已停止上传");
    }

    static void cancelAutomatic() {
        if (active != null && active.automatic) stop("自动上传目录已更改，停止上传");
    }

    private static void stop(String reason) {
        var job = active;
        if (job == null) return;
        active = null;
        job.abort();
        for (var file : pending) {
            outcomes.put(file, Outcome.CANCELLED);
        }
        pending.clear();
        outcomes.put(job.file, Outcome.CANCELLED);
        lastDetail = reason;
        reportBatch();
    }

    /** 断开连接后不再往任何连接发送旧任务的消息。 */
    static void reset() {
        active = null;
        pending.clear();
        outcomes.clear();
        batchTotal = 0;
        statusLine = lastDetail = "";
    }

    static void tick() {
        var job = active;
        if (job == null) return;
        if (!job.connected()) {
            reset();
        } else if (ClientSettings.disabledByServer() || (job.automatic && !ClientAutoUpload.allowed())) {
            stop("服务器设置已改变，停止上传");
        } else if (System.nanoTime() - job.lastActivity >
                (job.phase == Phase.PROBING ? 45L : 180L) * 1_000_000_000L) {
            stop("上传超时，请刷新列表确认结果后重试");
        }
    }

    private static void advance(net.minecraft.network.Connection connection, boolean automatic) {
        var file = pending.poll();
        if (file == null) {
            reportBatch();
            return;
        }
        Job job = new Job(file, connection, automatic);
        active = job;
        outcomes.put(file, Outcome.RUNNING);
        IO.execute(() -> {
            try {
                var id = ModelIdentity.of(file).bytes();
                var size = Files.size(file);
                Minecraft.getInstance().execute(() -> probe(job, id, size));
            } catch (IOException | RuntimeException | LinkageError failure) {
                failed(job, "无法解析模型文件", failure);
            }
        });
    }

    private static void probe(Job job, byte[] id, long size) {
        if (job != active || !job.connected()) return;
        if (job.automatic && !ClientAutoUpload.allowed()) {
            stop("服务器未允许自动上传");
            return;
        }
        job.modelId = id;
        job.phase = Phase.PROBING;
        job.lastActivity = System.nanoTime();
        job.status = "正在询问服务端…";
        try {
            String name = job.file.getFileName().toString();
            if (name.length() > UploadProbe.FILE_NAME_MAX) {
                finish("模型文件名过长，请缩短后上传", Outcome.FAILED);
                return;
            }
            RelayNetwork.toServer(job.connection, new UploadProbe(job.request, job.automatic, id, size, name));
        } catch (RuntimeException failure) {
            failed(job, "上传探测失败", failure);
        }
    }

    public static void handleProbeReply(ProbeReply message) {
        var job = active;
        if (job == null || job.phase != Phase.PROBING || job.request != message.requestId || !job.connected()) {
            return;
        }
        if (message.allowed()) {
            if (message.transferId <= 0) {
                finish("无效的传输编号", Outcome.FAILED);
                return;
            }
            job.transfer = message.transferId;
            if (ClientSettings.disabledByServer() || (job.automatic && !ClientAutoUpload.allowed())) {
                stop("服务器设置已改变，停止上传");
                return;
            }
            int chunkSize = Math.max(4096, Math.min(16 * 1024, message.chunkSize));
            int limit = Math.max(0, message.rateLimitBytesPerSecond);
            job.phase = Phase.SENDING;
            job.lastActivity = System.nanoTime();
            job.status = limit > 0 ? "上传中（限速 " + mibPerSecond(limit) + "）…" : "上传中…";
            IO.execute(() -> sendChunks(job, chunkSize, limit));
            return;
        }
        switch (message.status) {
            case UploadResult.ALREADY_AVAILABLE -> finish("服务端已有相同内容的模型，无需上传", Outcome.ALREADY);
            case UploadResult.REJECTED_QUOTA -> finish(orDefault(message.message, "模型超过服务端允许的大小"), Outcome.REJECTED);
            case UploadResult.REJECTED_POLICY -> finish(orDefault(message.message, "服务端拒绝了这次上传"), Outcome.REJECTED);
            case UploadResult.REJECTED_BUSY -> finish("你已有一次上传在进行中", Outcome.REJECTED);
            case UploadResult.REJECTED_IDENTITY -> finish(orDefault(message.message, "服务端不认这个文件"), Outcome.REJECTED);
            case UploadResult.REJECTED_QUEUE_FULL ->
                finish(orDefault(message.message, "服务端待审队列已满，请稍后再试"), Outcome.REJECTED);
            default -> finish(orDefault(message.message, "服务端返回了无效响应"), Outcome.FAILED);
        }
    }

    public static void handleProgress(UploadProgress message) {
        var job = active;
        if (job != null && job.phase == Phase.SENDING && job.transfer == message.transferId && job.connected()) {
            job.progress = message.fraction();
            job.lastActivity = System.nanoTime();
        }
    }

    public static void handleResult(UploadResult message) {
        var job = active;
        if (job == null || job.phase != Phase.SENDING || job.transfer != message.transferId || !job.connected()) {
            return;
        }
        switch (message.status) {
            case UploadResult.COMMITTED -> finish("上传成功，模型已进入服务端目录", Outcome.COMMITTED);
            case UploadResult.ALREADY_AVAILABLE -> finish("服务端已有相同内容的模型，未重复保存", Outcome.ALREADY);
            case UploadResult.PENDING_REVIEW -> {
                if (job.file != null && message.modelId.length == UploadProbe.HASH_BYTES
                    && Arrays.equals(job.modelId, message.modelId)) {
                    LocalPreviews.supplement(job.file, message.location, java.util.HexFormat.of().formatHex(message.modelId));
                }
                finish("已收下，正在等服主审批", Outcome.AWAITING);
            }
            case UploadResult.REJECTED_BY_OWNER -> finish(orDefault(message.message, "服主拒绝了这次上传"), Outcome.REJECTED);
            case UploadResult.REJECTED_POLICY -> finish(orDefault(message.message, "服务端策略拒绝了这次上传"), Outcome.REJECTED);
            case UploadResult.REJECTED_QUOTA -> finish(orDefault(message.message, "超出服务端允许的配额"), Outcome.REJECTED);
            case UploadResult.REJECTED_BUSY -> finish("你已有一次上传在进行中", Outcome.REJECTED);
            case UploadResult.REJECTED_IDENTITY ->
                finish(orDefault(message.message, "服务端判定内容与服务端算出的标识不符"), Outcome.REJECTED);
            case UploadResult.REJECTED_QUEUE_FULL -> finish(orDefault(message.message, "服务端待审队列已满"), Outcome.REJECTED);
            case UploadResult.FAILED_CONVERSION -> finish(orDefault(message.message, "服务端导入失败"), Outcome.FAILED);
            case UploadResult.CANCELLED -> finish("上传已取消", Outcome.CANCELLED);
            default -> finish("上传结束：" + message.message, Outcome.FAILED);
        }
    }

    private static void sendChunks(Job job, int chunkSize, int limit) {
        long started = System.nanoTime();
        try (InputStream input = Files.newInputStream(job.file)) {
            long total = Files.size(job.file);
            if (total <= 0) throw new IOException("文件为空");
            byte[] buffer = new byte[chunkSize];
            int seq = 0;
            long sent = 0;
            while (active == job && job.connection.isConnected()) {
                int count = input.readNBytes(buffer, 0, chunkSize);
                if (count == 0 || count > total - sent) throw new IOException("传输期间文件大小发生变化");
                if (active != job) return;
                sent += count;
                boolean last = sent == total;
                RelayNetwork.toServer(job.connection, new UploadChunk(job.transfer, seq++, last,
                    Arrays.copyOf(buffer, count)));
                job.progress = (float) sent / total;
                job.lastActivity = System.nanoTime();
                if (last) {
                    job.status = "服务端正在导入…";
                    return;
                }
                if (limit > 0) {
                    long budget = (long) (sent * 1_000_000_000.0 / limit);
                    while (active == job) {
                        long wait = budget - (System.nanoTime() - started);
                        if (wait <= 0) break;
                        Thread.sleep(Math.max(1L, Math.min(PACING_SLICE_MILLIS, wait / 1_000_000L)));
                        job.lastActivity = System.nanoTime();
                    }
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            failed(job, "上传中断", interrupted);
        } catch (IOException | RuntimeException failure) {
            failed(job, "发送失败", failure);
        }
    }

    private static void failed(Job job, String reason, Throwable failure) {
        Minecraft.getInstance().execute(() -> {
            if (active != job) return;
            LOGGER.warn("[ysm-relay] {} {}", reason, job.file, failure);
            job.abort();
            finish(reason + "：" + failure.getMessage(), Outcome.FAILED);
        });
    }

    private static void finish(String line, Outcome outcome) {
        var job = active;
        if (job == null) return;
        active = null;
        outcomes.put(job.file, outcome);
        if (job.automatic && job.modelId != null && (outcome == Outcome.COMMITTED || outcome == Outcome.ALREADY
            || outcome == Outcome.AWAITING)) {
            ClientAutoUpload.acknowledge(java.util.HexFormat.of().formatHex(job.modelId));
        }
        lastDetail = line == null ? "" : line;
        if (!job.connected()) {
            reset();
        } else {
            advance(job.connection, job.automatic);
        }
    }

    private static void reportBatch() {
        var total = batchTotal;
        if (total <= 0) {
            return;
        }
        // 单文件批次直接报具体原因 —— 汇总里只有「失败 1」，说不清为什么。
        if (total == 1) {
            statusLine = lastDetail;
            say(statusLine);
            batchTotal = 0;
            return;
        }
        int ok = 0;
        int dup = 0;
        int wait = 0;
        int rejected = 0;
        int failed = 0;
        int cancelledCount = 0;
        for (var value : outcomes.values()) {
            switch (value) {
                case COMMITTED -> ok++;
                case ALREADY -> dup++;
                case AWAITING -> wait++;
                case REJECTED -> rejected++;
                case FAILED -> failed++;
                case CANCELLED -> cancelledCount++;
                default -> { }
            }
        }
        var parts = new StringBuilder();
        appendCount(parts, "成功", ok);
        appendCount(parts, "已有", dup);
        appendCount(parts, "待审", wait);
        appendCount(parts, "被拒", rejected);
        appendCount(parts, "失败", failed);
        appendCount(parts, "取消", cancelledCount);
        statusLine = "这一批 " + total + " 个：" + (parts.length() == 0 ? "无结果" : parts.toString());
        say(statusLine);
        batchTotal = 0;
    }

    private static void appendCount(StringBuilder builder, String label, int count) {
        if (count <= 0) {
            return;
        }
        if (builder.length() > 0) {
            builder.append("，");
        }
        builder.append(label).append(' ').append(count);
    }

    private static void say(String line) {
        if (line == null || line.isEmpty()) {
            return;
        }
        var player = Minecraft.getInstance().player;
        if (player != null) {
            player.displayClientMessage(Component.literal("[ysm-relay] " + line), false);
        }
    }

    private static String orDefault(String text, String fallback) {
        return text == null || text.isEmpty() ? fallback : text;
    }

    private static String mibPerSecond(int bytesPerSecond) {
        return String.format("%.1f MB/s", bytesPerSecond / (1024.0 * 1024.0));
    }
}
