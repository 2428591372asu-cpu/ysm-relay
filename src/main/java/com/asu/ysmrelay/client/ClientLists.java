package com.asu.ysmrelay.client;

import com.asu.ysmrelay.net.RelayNetwork;
import com.asu.ysmrelay.net.msg.DataReply;
import com.asu.ysmrelay.net.msg.DataRequest;
import net.minecraft.client.Minecraft;

/** 页数据只由当前屏幕持有。编号跨连接递增，不复用迟到回包。 */
public final class ClientLists {
    private static long sequence;

    private ClientLists() {}

    static long nextId() {
        return ++sequence;
    }

    static void request(int kind, long id, int page, int rows, String query) {
        RelayNetwork.toServer(new DataRequest(kind, id, page, rows, query));
    }

    public static void accept(DataReply message) {
        if (Minecraft.getInstance().screen instanceof ListsScreen screen && screen.permitted()) {
            screen.received(message);
        }
    }
}
