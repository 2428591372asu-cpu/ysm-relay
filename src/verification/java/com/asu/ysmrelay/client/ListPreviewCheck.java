package com.asu.ysmrelay.client;

import com.asu.ysmrelay.net.msg.ConfigSnapshot;
import com.asu.ysmrelay.net.msg.DataReply;
import com.asu.ysmrelay.net.msg.DataRequest;
import com.asu.ysmrelay.upload.PreviewImage;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;

/** 审核列表、预览图和列表预算的离线回归，不加载游戏或原生库。 */
public final class ListPreviewCheck {
    private static int count;

    private ListPreviewCheck() {}

    public static void main(String[] args) {
        selection();
        automaticUpload();
        pixels();
        listBudget();
        System.out.println("ListPreviewCheck: PASS cases=" + count);
    }

    private static ConfigSnapshot config(boolean allowed, boolean player, int mode, int level, boolean host, boolean reject) {
        return new ConfigSnapshot(reject, allowed, false, true, 15, 16384, 0, 0, false, false, false,
            0, level, host, java.util.Map.of(), 200, 8, mode, player);
    }

    private static void automaticUpload() {
        check(config(true, true, 1, 1, false, false).canAutoUpload(), "auto mode");
        check(config(true, true, 2, 1, false, false).canAutoUpload(), "full mode");
        check(!config(true, true, 0, 1, false, false).canAutoUpload(), "manual review mode");
        check(!config(true, false, 1, 1, false, false).canAutoUpload(), "player upload denied");
        check(!config(false, true, 1, 1, false, false).canAutoUpload(), "auto switch off");
        check(!config(true, true, 1, 1, false, true).canAutoUpload(), "reject all");
        check(!config(true, true, 1, 0, false, false).canAutoUpload(), "level zero");
        check(!config(true, true, 1, 3, true, false).canAutoUpload(), "LAN host has no automatic directory");
    }

    private static void selection() {
        var first = new DataReply.Entry("abc", "Asu · Arctic", 1024, "11111111");
        var second = new DataReply.Entry("def", "冬日", 2048, "22eeee22");
        var third = new DataReply.Entry("ghi", "Asu · Arctic", 4096, "33333333");
        var data = List.of(first, second, third);
        var list = new RecordSelection();
        list.rows(2);
        check(list.current() == null && list.visible().isEmpty() && !list.move(1), "empty");
        list.replace(data);
        check(list.current() == first && list.visible().equals(List.of(first, second)), "initial preview");
        check(list.turn(1) && list.current() == third && list.pages() == 2, "next page");
        check(!list.turn(1) && list.current() == third, "last page boundary");
        list.search(" ARCTIC ");
        check(list.size() == 2 && list.current() == third && list.page() == 0, "same title stable selection");
        list.search("ASU");
        check(list.size() == 2 && list.current() == third, "uploader");
        list.search("冬");
        check(list.current() == second, "unicode name");
        list.search("2EEEE");
        check(list.size() == 1 && list.current() == second, "review id");
        list.search("Def");
        check(list.current() == second, "model key");
        list.search("absent");
        check(list.current() == null && list.pages() == 1 && list.visible().isEmpty(), "empty filter");
        list.search("");
        check(list.current() == first && !list.turn(-1), "restore first");
        check(list.move(1) && list.current() == second, "next row");
        check(list.resizedPage(1, 9, 5) == 2, "smaller window keeps global row");
        check(list.resizedPage(3, 5, 11) == 1, "larger window keeps global row");
        list.rows(0);
        check(list.visible().equals(List.of(second)) && list.page() == 1, "resize keeps item");
        list.replace(List.of(first, third));
        check(list.current() == third && list.page() == 1, "after approval keep position");
        list.replace(List.of(third, first));
        check(list.current() == third && list.page() == 0, "changed order");
        list.select(1);
        list.replace(List.of(third));
        check(list.current() == third, "after last item use previous");
        list.replace(List.of(first, third));
        list.replace(List.of(new DataReply.Entry("ghi", "same model resubmitted", 4096, "44444444"), first));
        check(list.current() == first, "resubmission is not the previously selected review");
        list.replace(List.of());
        check(list.start() == 0 && !list.select(-1) && !list.select(0), "empty after reload");
    }

    private static void pixels() {
        byte[] pixel = {7, 33, (byte) 200, (byte) 254};
        var buffer = ByteBuffer.allocateDirect(24);
        buffer.position(6);
        buffer.put(pixel).flip().position(6);
        var actual = PreviewImage.copy(buffer, 1, 1, true);
        check(Arrays.equals(actual.rgba(), pixel) && actual.icon(), "unchanged RGBA channels");
        check(buffer.position() == 6, "source position");
        buffer.put(6, (byte) 0);
        check(actual.rgba()[0] == 7, "pixels owned after source close");
        var large = ByteBuffer.allocate(640 * 320 * 4);
        large.putInt((640 + 1) * 4, 0x80AA77FE);
        large.putInt(large.capacity() - 4, 0x119988FF);
        var down = PreviewImage.copy(large, 640, 320, false);
        check(down.width() == 320 && down.height() == 160 && !down.icon(), "aspect ratio");
        var attachment = down.attachment();
        check(attachment.rgba().length <= PreviewImage.ATTACHMENT_BYTES && attachment.width() <= 128,
            "attachment fits upload");
        var square = PreviewImage.copy(ByteBuffer.allocate(320 * 320 * 4), 320, 320, false).attachment();
        check(square.width() == square.height() && square.rgba().length <= 28 * 1024, "square attachment");
        check(Arrays.equals(actual.attachment().rgba(), pixel), "attachment channels");
        var sample = ByteBuffer.wrap(down.rgba());
        check(sample.getInt(0) == 0x80AA77FE && sample.getInt(sample.limit() - 4) == 0x119988FF, "sample centers");
        var tall = PreviewImage.copy(ByteBuffer.allocate(8192 * 4), 1, 8192, true);
        check(tall.width() == 1 && tall.height() == 320, "narrow image");
        reject(() -> PreviewImage.copy(ByteBuffer.allocate(3), 1, 1, false), "truncated read");
        reject(() -> PreviewImage.copy(buffer, Integer.MAX_VALUE, Integer.MAX_VALUE, false), "overflow");
        reject(() -> new PreviewImage(0, 2, new byte[0], false), "empty dimension");
        reject(() -> new PreviewImage(321, 1, new byte[321 * 4], false), "width cap");
        reject(() -> new PreviewImage(1, 321, new byte[321 * 4], false), "height cap");
        reject(() -> new PreviewImage(2, 2, new byte[15], true), "bad payload size");
        var maximum = new PreviewImage(320, 320, new byte[PreviewImage.MAX_BYTES], false);
        check(maximum.rgba().length == 409600, "max frame");
    }

    private static void listBudget() {
        var id = "a".repeat(64);
        var row = new DataReply.Entry(id, "雪".repeat(254) + "🦊abc", 128L, "deadbeef");
        check(row.fileName().equals("雪".repeat(254) + "…"), "name avoids split surrogate");
        check(row.modelId().equals(id) && row.extra().equals("deadbeef"), "keys never clipped");
        var many = new java.util.ArrayList<DataReply.Entry>();
        for (int i = 0; i < 256; i++) {
            many.add(new DataReply.Entry(id, "雪".repeat(100) + " Model-" + i, i, Integer.toHexString(i)));
        }
        var capped = DataReply.page(new DataRequest(1, 42, 0, 15, ""), many, 8);
        check(capped.entries.size() == 8 && capped.pages() == 32 && capped.id == 42, "server page cap");
        var last = DataReply.page(new DataRequest(1, 43, Integer.MAX_VALUE, 15, ""), many, 32767);
        check(last.page == 17 && last.entries.size() == 1 && last.entries.get(0).size() == 255, "clamp last page");
        var found = DataReply.page(new DataRequest(1, 44, 0, 8, " mODel-255 "), many, 32767);
        check(found.total == 1 && found.entries.get(0).size() == 255, "filter before paging");
        var empty = DataReply.page(new DataRequest(1, 45, 6, 8, "no matches"), many, 8);
        check(empty.total == 0 && empty.pages() == 1 && empty.page == 0, "last page removed");
        check(64 + DataReply.PAGE_LIMIT * (16 + (128 + 256 + 128) * 3) < DataReply.MAX_BYTES, "UTF-8 page bound");
    }

    private static void check(boolean ok, String label) {
        if (!ok) {
            throw new AssertionError(label);
        }
        count++;
    }

    private static void reject(Runnable operation, String label) {
        try {
            operation.run();
        } catch (IllegalArgumentException expected) {
            count++;
            return;
        }
        throw new AssertionError("Unexpected acceptance: " + label);
    }
}
