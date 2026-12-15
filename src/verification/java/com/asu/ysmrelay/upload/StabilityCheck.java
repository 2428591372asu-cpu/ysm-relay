package com.asu.ysmrelay.upload;

import com.asu.ysmrelay.admin.AuthAdmin.Mode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;

/** 直接运行生产代码，不依赖游戏资源、图形上下文或网络。 */
public final class StabilityCheck {
    private static int cases;
    private StabilityCheck() {}

    public static void main(String[] args) throws Exception {
        var directory = Files.createTempDirectory("ysm-relay-stability");
        try {
            quota();
            authorization();
            storage(directory);
            raster();
        } finally {
            try (var files = Files.walk(directory)) {
                for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
        System.out.println("StabilityCheck: PASS cases=" + cases);
    }

    private static void quota() {
        var cap = new UploadQuota(100, 120);
        check(cap.check(60, 0, 0, false) == UploadQuota.Limit.NONE, "first approval");
        check(cap.check(60, 60, 60, false) == UploadQuota.Limit.PERSONAL, "second approval");
        check(cap.check(60, 60, 60, true) == UploadQuota.Limit.NONE, "whitelist skips personal quota");
        check(cap.check(60, 60, 61, true) == UploadQuota.Limit.TOTAL, "total applies to whitelist");
        check(cap.check(40, 60, 80, false) == UploadQuota.Limit.NONE, "exactly full");
        check(new UploadQuota(0, 0).check(20, 300, 300, false) == UploadQuota.Limit.NONE, "unlimited");
        check(UploadQuota.add(Long.MAX_VALUE - 2, 5) == Long.MAX_VALUE, "saturating total");
    }

    private static void authorization() {
        check(Mode.PUBLIC.shouldGrant(false, true), "public rule on private storage grants");
        check(!Mode.PUBLIC.shouldGrant(false, false), "public storage requires no grant");
        for (var mode : new Mode[] { Mode.LISTED, Mode.EXCEPT }) {
            check(mode.shouldGrant(mode.includeFor(true), true), mode + " grant adds effective permission");
            check(!mode.shouldGrant(mode.includeFor(false), true), mode + " revoke removes effective permission");
        }
    }

    private static void storage(Path base) throws Exception {
        var source = Files.writeString(base.resolve("model.zip"), "original");
        var copy = Files.createTempFile(base, "checked", ".zip");
        var digest = SourceStamp.digest(source);
        var stamp = SourceStamp.bind(source, digest);
        var time = Files.getLastModifiedTime(source);
        Files.writeString(copy, "earlier snapshot held more bytes");
        check(stamp.matches(source), "original owner");
        check(SourceStamp.snapshot(source, copy, 8, digest).equals(digest), "verified snapshot");
        check(Files.mismatch(source, copy) == -1, "snapshot has no stale trailing bytes");
        check(!stamp.matches(copy), "same bytes at another path");
        Files.writeString(source, "modified");
        Files.setLastModifiedTime(source, time);
        check(!stamp.matches(source), "same ID, size and timestamp replacement");
        check(Files.readString(copy).equals("original"), "snapshot isolated from replacement");
        rejects(() -> SourceStamp.snapshot(source, copy, 8, digest), "reject altered bytes");
        rejects(() -> SourceStamp.snapshot(source, copy, 4, digest), "reject wrong size");
        rejects(() -> SourceStamp.bind(source, "broken"), "invalid digest");
        var ledger = new LedgerFile();
        var unavailable = Files.writeString(base.resolve("blocked-directory"), "keep");
        rejects(() -> ledger.write(unavailable.resolve("pending.json"), "[]"), "unwritable ledger propagates");
        check(Files.readString(unavailable).equals("keep"), "unrelated data preserved");
    }

    private static void raster() throws Exception {
        byte[] pixels = { (byte) 210, 42, 0, (byte) 255, 18, 58, (byte) 220, (byte) 255, 5, 6, 7, 0 };
        var mesh = new ReviewRaster(3);
        quad(mesh, 0, .1f);
        quad(mesh, -.5f, .85f);
        quad(mesh, 1, .5f);
        var image = mesh.render(ByteBuffer.wrap(pixels), 3, 1);
        int center = 4 * (image.width() * (image.height() / 2) + image.width() / 2);
        check(Arrays.equals(Arrays.copyOfRange(image.rgba(), center, center + 4), Arrays.copyOf(pixels, 4)),
            "transparent front and obscured rear do not cover opaque face");
        check(image.rgba()[3] == 0, "transparent border");
        rejects(() -> new ReviewRaster(65_537), "face cap");
        rejects(() -> new ReviewRaster(1).vertex(Float.NaN, 0, 0, 1, 0), "nonfinite vertex");
        rejects(() -> new ReviewRaster(1).render(ByteBuffer.wrap(pixels), 3, 1), "incomplete mesh");
        var blank = new ReviewRaster(1);
        quad(blank, 0, .9f);
        rejects(() -> blank.render(ByteBuffer.wrap(pixels), 3, 1), "empty rendering never marked verified");
    }

    private static void quad(ReviewRaster mesh, float z, float u) throws IOException {
        mesh.vertex(0, 0, z, u, .5f);
        mesh.vertex(0, 1, z, u, .5f);
        mesh.vertex(1, 1, z, u, .5f);
        mesh.vertex(1, 0, z, u, .5f);
    }

    private static void check(boolean value, String description) {
        if (!value) throw new AssertionError(description);
        cases++;
    }

    private interface Action { void run() throws IOException; }

    private static void rejects(Action action, String description) throws IOException {
        try {
            action.run();
        } catch (IOException expected) {
            cases++;
            return;
        }
        throw new AssertionError(description);
    }
}
