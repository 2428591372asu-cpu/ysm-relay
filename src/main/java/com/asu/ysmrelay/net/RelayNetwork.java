package com.asu.ysmrelay.net;

import com.asu.ysmrelay.net.msg.ConfigRequest;
import com.asu.ysmrelay.net.msg.ConfigSnapshot;
import com.asu.ysmrelay.net.msg.ConfigUpdate;
import com.asu.ysmrelay.net.msg.DataReply;
import com.asu.ysmrelay.net.msg.DataRequest;
import com.asu.ysmrelay.net.msg.PreviewAttachment;
import com.asu.ysmrelay.net.msg.PreviewReply;
import com.asu.ysmrelay.net.msg.PreviewReceipt;
import com.asu.ysmrelay.net.msg.PreviewRequest;
import com.asu.ysmrelay.net.msg.ProbeReply;
import com.asu.ysmrelay.net.msg.UploadAbort;
import com.asu.ysmrelay.net.msg.UploadChunk;
import com.asu.ysmrelay.net.msg.UploadProbe;
import com.asu.ysmrelay.net.msg.UploadProgress;
import com.asu.ysmrelay.net.msg.UploadResult;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

/**
 * relay 自己的上传通道。
 *
 * <p>为什么不用 YSM 的 {@code ysm:protocol}：那边的 {@code ProtocolMessageRegistry} 是
 * {@code Map.copyOf} 造出来的不可变表，外部没有插入消息 id 的入口；硬插会让整条会话被判
 * {@code SESSION_DECISION_DECLINE}。所以上传走独立 channel，和 YSM 协议零耦合。
 *
 * <p>版本策略：用 {@link NetworkRegistry#acceptMissingOr(String)}。装了 relay 的双方要求版本
 * 相同；只服务端装了 relay 的客户端不会被踢出服务器，只是用不了上传功能。
 */
public final class RelayNetwork {
    /**
     * 通道协议版本。加减消息或改字段都要 +1。
     *
     * <p>v12 允许上传者为缺图的待审模型补交一张小图，标记图片来源。
     * 没有安装 relay 的对端仍可加入。安装了 relay 时，两端需要使用相同的通道版本。
     */
    public static final String PROTOCOL_VERSION = "13";

    public static final ResourceLocation CHANNEL_NAME = new ResourceLocation("ysm_relay", "upload");

    private static final int ID_PROBE = 0;
    private static final int ID_CHUNK = 1;
    private static final int ID_PROBE_REPLY = 2;
    private static final int ID_PROGRESS = 3;
    private static final int ID_RESULT = 4;
    private static final int ID_ABORT = 5;
    private static final int ID_CONFIG_REQUEST = 6;
    private static final int ID_CONFIG_SNAPSHOT = 7;
    private static final int ID_CONFIG_UPDATE = 8;
    private static final int ID_DATA_REQUEST = 9;
    private static final int ID_DATA_REPLY = 10;
    private static final int ID_PREVIEW_REQUEST = 11;
    private static final int ID_PREVIEW_REPLY = 12;
    private static final int ID_PREVIEW_ATTACHMENT = 13;
    private static final int ID_PREVIEW_RECEIPT = 14;

    private static SimpleChannel channel;

    private RelayNetwork() {}

    /** 在 mod 构造函数里调用一次。重复调用是 no-op。 */
    public static synchronized void init() {
        if (channel != null) {
            return;
        }
        var accept = NetworkRegistry.acceptMissingOr(PROTOCOL_VERSION);
        var created = NetworkRegistry.newSimpleChannel(CHANNEL_NAME, () -> PROTOCOL_VERSION, accept, accept);

        created.messageBuilder(UploadProbe.class, ID_PROBE, NetworkDirection.PLAY_TO_SERVER)
            .encoder(UploadProbe::encode)
            .decoder(UploadProbe::decode)
            .consumerMainThread(UploadProbe::handle)
            .add();

        created.messageBuilder(UploadChunk.class, ID_CHUNK, NetworkDirection.PLAY_TO_SERVER)
            .encoder(UploadChunk::encode)
            .decoder(UploadChunk::decode)
            .consumerMainThread(UploadChunk::handle)
            .add();

        created.messageBuilder(ProbeReply.class, ID_PROBE_REPLY, NetworkDirection.PLAY_TO_CLIENT)
            .encoder(ProbeReply::encode)
            .decoder(ProbeReply::decode)
            .consumerMainThread(ProbeReply::handle)
            .add();

        created.messageBuilder(UploadProgress.class, ID_PROGRESS, NetworkDirection.PLAY_TO_CLIENT)
            .encoder(UploadProgress::encode)
            .decoder(UploadProgress::decode)
            .consumerMainThread(UploadProgress::handle)
            .add();

        created.messageBuilder(ConfigRequest.class, ID_CONFIG_REQUEST, NetworkDirection.PLAY_TO_SERVER)
            .encoder(ConfigRequest::encode)
            .decoder(ConfigRequest::decode)
            .consumerMainThread(ConfigRequest::handle)
            .add();

        created.messageBuilder(ConfigSnapshot.class, ID_CONFIG_SNAPSHOT, NetworkDirection.PLAY_TO_CLIENT)
            .encoder(ConfigSnapshot::encode)
            .decoder(ConfigSnapshot::decode)
            .consumerMainThread(ConfigSnapshot::handle)
            .add();

        created.messageBuilder(ConfigUpdate.class, ID_CONFIG_UPDATE, NetworkDirection.PLAY_TO_SERVER)
            .encoder(ConfigUpdate::encode)
            .decoder(ConfigUpdate::decode)
            .consumerMainThread(ConfigUpdate::handle)
            .add();

        created.messageBuilder(DataRequest.class, ID_DATA_REQUEST, NetworkDirection.PLAY_TO_SERVER)
            .encoder(DataRequest::encode)
            .decoder(DataRequest::decode)
            .consumerMainThread(DataRequest::handle)
            .add();

        created.messageBuilder(DataReply.class, ID_DATA_REPLY, NetworkDirection.PLAY_TO_CLIENT)
            .encoder(DataReply::encode)
            .decoder(DataReply::decode)
            .consumerMainThread(DataReply::handle)
            .add();

        created.messageBuilder(UploadAbort.class, ID_ABORT, NetworkDirection.PLAY_TO_SERVER)
            .encoder(UploadAbort::encode)
            .decoder(UploadAbort::decode)
            .consumerMainThread(UploadAbort::handle)
            .add();

        created.messageBuilder(UploadResult.class, ID_RESULT, NetworkDirection.PLAY_TO_CLIENT)
            .encoder(UploadResult::encode)
            .decoder(UploadResult::decode)
            .consumerMainThread(UploadResult::handle)
            .add();

        created.messageBuilder(PreviewRequest.class, ID_PREVIEW_REQUEST, NetworkDirection.PLAY_TO_SERVER)
            .encoder(PreviewRequest::encode)
            .decoder(PreviewRequest::decode)
            .consumerMainThread(PreviewRequest::handle)
            .add();
        created.messageBuilder(PreviewReply.class, ID_PREVIEW_REPLY, NetworkDirection.PLAY_TO_CLIENT)
            .encoder(PreviewReply::encode)
            .decoder(PreviewReply::decode)
            .consumerMainThread(PreviewReply::handle)
            .add();

        created.messageBuilder(PreviewAttachment.class, ID_PREVIEW_ATTACHMENT, NetworkDirection.PLAY_TO_SERVER)
            .encoder(PreviewAttachment::encode)
            .decoder(PreviewAttachment::decode)
            .consumerMainThread(PreviewAttachment::handle)
            .add();

        created.messageBuilder(PreviewReceipt.class, ID_PREVIEW_RECEIPT, NetworkDirection.PLAY_TO_CLIENT)
            .encoder(PreviewReceipt::encode)
            .decoder(PreviewReceipt::decode)
            .consumerMainThread(PreviewReceipt::handle)
            .add();
        channel = created;
    }

    private static SimpleChannel channel() {
        var active = channel;
        if (active == null) {
            throw new IllegalStateException("Relay channel is not initialised");
        }
        return active;
    }

    /** 客户端是否和被连的服务器共享本通道（双方都装了 relay 且版本一致）。 */
    public static boolean isAvailable(net.minecraft.network.Connection connection) {
        return connection != null && connection.channel() != null
            && channel().isRemotePresent(connection);
    }

    /** 发到服务端。 */
    public static <MSG> void toServer(net.minecraft.network.Connection connection, MSG message) {
        channel().sendTo(message, connection, NetworkDirection.PLAY_TO_SERVER);
    }

    public static <MSG> void toServer(MSG message) {
        channel().sendToServer(message);
    }

    /** 发给单个玩家。 */
    public static <MSG> void toPlayer(ServerPlayer player, MSG message) {
        channel().send(PacketDistributor.PLAYER.with(() -> player), message);
    }
}
