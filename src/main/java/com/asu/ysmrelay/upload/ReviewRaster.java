package com.asu.ysmrelay.upload;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;

/** 专用服可用的正交投影。只在内存中保留这一帧的坐标、深度和像素。 */
final class ReviewRaster {
    private static final int SIDE = PreviewImage.MAX_SIDE;
    private static final int STEP = 5; // xyz uv
    private static final int MAX_FACES = 65_536;
    private final float[] points;
    private int cursor;
    private float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
    private float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
    private final byte[] pixels = new byte[SIDE * SIDE * 4];
    private final float[] depth = new float[SIDE * SIDE];
    private long budget = 24_000_000;
    private boolean visible;

    ReviewRaster(int faces) throws IOException {
        if (faces < 1 || faces > MAX_FACES) {
            throw new IOException("Unsupported review face count");
        }
        points = new float[faces * 4 * STEP];
        Arrays.fill(depth, Float.POSITIVE_INFINITY);
    }

    void vertex(float x, float y, float z, float u, float v) throws IOException {
        if (cursor >= points.length || !Float.isFinite(x + y + z + u + v)
            || Math.max(Math.max(Math.abs(x), Math.abs(y)), Math.abs(z)) > 10000) {
            throw new IOException("Invalid review vertex");
        }
        points[cursor++] = x;
        points[cursor++] = y;
        points[cursor++] = z;
        points[cursor++] = u;
        points[cursor++] = v;
        minX = Math.min(minX, x);
        maxX = Math.max(maxX, x);
        minY = Math.min(minY, y);
        maxY = Math.max(maxY, y);
    }

    PreviewImage render(ByteBuffer source, int width, int height) throws IOException {
        float extent = Math.max(maxX - minX, maxY - minY);
        if (cursor != points.length || extent < 1e-6f || width < 1 || height < 1
            || (long) width * height > source.remaining() / 4) {
            throw new IOException("Incomplete review mesh or texture");
        }
        ByteBuffer texture = source.slice();
        float scale = (SIDE - 16f) / extent;
        for (int i = 0; i < cursor; i += STEP) {
            points[i] = SIDE * .5f + (points[i] - (minX + maxX) * .5f) * scale;
            points[i + 1] = SIDE * .5f - (points[i + 1] - (minY + maxY) * .5f) * scale;
        }
        for (int i = 0; i < cursor; i += 4 * STEP) {
            triangle(i, i + STEP, i + 2 * STEP, texture, width, height);
            triangle(i, i + 2 * STEP, i + 3 * STEP, texture, width, height);
        }
        if (!visible) throw new IOException("Empty review rendering");
        return new PreviewImage(SIDE, SIDE, pixels, false);
    }

    private void triangle(int a, int b, int c, ByteBuffer texture, int width, int height) throws IOException {
        float ax = points[a], ay = points[a + 1], bx = points[b], by = points[b + 1];
        float cx = points[c], cy = points[c + 1];
        float area = (bx - ax) * (cy - ay) - (by - ay) * (cx - ax);
        if (Math.abs(area) < .0001f) return;
        float inv = 1f / area;
        int x0 = Math.max(0, (int) Math.min(ax, Math.min(bx, cx)));
        int x1 = Math.min(SIDE - 1, (int) Math.max(ax, Math.max(bx, cx)));
        int y0 = Math.max(0, (int) Math.min(ay, Math.min(by, cy)));
        int y1 = Math.min(SIDE - 1, (int) Math.max(ay, Math.max(by, cy)));
        budget -= (long) (x1 - x0 + 1) * (y1 - y0 + 1);
        if (budget < 0) throw new IOException("Review raster budget exceeded");
        for (int y = y0; y <= y1; y++) {
            float dy = y + .5f - ay;
            for (int x = x0; x <= x1; x++) {
                float dx = x + .5f - ax;
                float wb = (dx * (cy - ay) - dy * (cx - ax)) * inv;
                float wc = ((bx - ax) * dy - (by - ay) * dx) * inv;
                float wa = 1f - wb - wc;
                if (wa < -.00001f || wb < -.00001f || wc < -.00001f) continue;
                int pixel = y * SIDE + x;
                float z = wa * points[a + 2] + wb * points[b + 2] + wc * points[c + 2];
                if (z >= depth[pixel]) continue;
                float u = wa * points[a + 3] + wb * points[b + 3] + wc * points[c + 3];
                float v = wa * points[a + 4] + wb * points[b + 4] + wc * points[c + 4];
                int tx = Math.max(0, Math.min(width - 1, (int) (u * width)));
                int ty = Math.max(0, Math.min(height - 1, (int) (v * height)));
                int offset = (ty * width + tx) * 4;
                if ((texture.get(offset + 3) & 255) < 16) continue;
                depth[pixel] = z;
                texture.get(offset, pixels, pixel * 4, 4);
                visible = true;
            }
        }
    }
}
