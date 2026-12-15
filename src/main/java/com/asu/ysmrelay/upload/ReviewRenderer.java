package com.asu.ysmrelay.upload;

import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.proto.mixel.asset.model.data.BoneProto;
import com.elfmcys.ysm.proto.mixel.asset.model.data.CubeLegacyProto;
import com.elfmcys.ysm.proto.mixel.asset.model.data.CubesProto;
import com.elfmcys.ysm.proto.mixel.asset.model.data.GeoModelProto;
import it.unimi.dsi.fastutil.floats.FloatList;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** 从待审原件的主几何与首张基础贴图渲染静态审核图。无需 OpenGL，不执行动画、脚本或表达式。 */
final class ReviewRenderer {
    private static final int MAX_GEOMETRY = 8 * 1024 * 1024;
    private static final int MAX_BONES = 4096;
    private static final int MAX_CUBES = 16384;
    private final Map<String, BoneProto> bones = new HashMap<>();
    private final Map<String, Matrix4f> poses = new HashMap<>();
    private final Set<String> visiting = new HashSet<>();
    private final Matrix4f camera;
    private final Vector3f point = new Vector3f();

    private ReviewRenderer(int view) {
        // YSM 模型的正面朝 -Z。略偏转一点，以便在正面也能分辨薄片和侧面。
        camera = new Matrix4f().rotateX(-.055f).rotateY((float) ((view - 1) * Math.PI / 2 + .12));
    }

    static PreviewImage render(ModelContent content, int view) throws IOException {
        if (view < 1 || view > 4) throw new IOException("Invalid review view");
        var player = content.modelFile().getPlayer();
        var chunks = content.chunks();
        var definition = player.readDefinition(() -> false, chunks);
        var geometry = GeoModelProto.parseFrom(bytes(definition.geoModels().get("main")));
        if (geometry.bones().size() > MAX_BONES) throw new IOException("Too many review bones");
        var cubes = CubesProto.parseFrom(bytes(geometry.cubes())).cubesLegacy();
        if (cubes.size() > MAX_CUBES) throw new IOException("Too many review cubes");
        var raster = new ReviewRenderer(view).project(geometry, cubes);
        String name = player.getTextureNames().stream().findFirst().orElseThrow(() -> new IOException("No texture"));
        try (var image = player.textureSources(chunks, name).uv().open()) {
            if (image.width() < 1 || image.height() < 1 || (long) image.width() * image.height() > 4096L * 4096) {
                throw new IOException("Unsupported review texture size");
            }
            try (var rgba = image.decodeToBuffer()) {
                return raster.render(rgba.nio(), image.width(), image.height());
            }
        }
    }

    private static byte[] bytes(ByteBuffer source) throws IOException {
        if (source == null || source.remaining() == 0 || source.remaining() > MAX_GEOMETRY) {
            throw new IOException("Unsupported review geometry length");
        }
        byte[] bytes = new byte[source.remaining()];
        source.duplicate().get(bytes);
        return bytes;
    }

    private ReviewRaster project(GeoModelProto model, java.util.List<CubeLegacyProto> cubes) throws IOException {
        int faces = 0;
        for (var cube : cubes) {
            if (cube.faceCount() < 0 || cube.faceCount() > 64
                || cube.faceCount() * 4 != cube.posIndices().size()
                || cube.posIndices().size() != cube.uvIndices().size()) {
                throw new IOException("Invalid review face count");
            }
            faces += cube.faceCount();
        }
        for (var bone : model.bones()) {
            if (bones.put(bone.name(), bone) != null) throw new IOException("Duplicate bone name");
        }
        var result = new ReviewRaster(faces);
        int cursor = 0;
        for (var bone : model.bones()) {
            int count = bone.cubeCount().orElse(0);
            if (count < 0 || count > cubes.size() - cursor) throw new IOException("Invalid bone range");
            if (count == 0) continue;
            var matrix = pose(bone);
            for (int i = 0; i < count; i++) {
                var cube = cubes.get(cursor++);
                for (int j = 0; j < cube.posIndices().size(); j++) {
                    int p = cube.posIndices().getInt(j);
                    int t = cube.uvIndices().getInt(j);
                    if (p < 0 || p >= cube.pos().size() / 3 || t < 0 || t >= cube.uv().size() / 2) {
                        throw new IOException("Invalid vertex index");
                    }
                    matrix.transformPosition(cube.pos().getFloat(3 * p), cube.pos().getFloat(3 * p + 1),
                        cube.pos().getFloat(3 * p + 2), point);
                    result.vertex(point.x, point.y, point.z, cube.uv().getFloat(2 * t), cube.uv().getFloat(2 * t + 1));
                }
            }
        }
        if (cursor != cubes.size()) throw new IOException("Unassigned review geometry");
        return result;
    }

    private Matrix4f pose(BoneProto bone) throws IOException {
        var cached = poses.get(bone.name());
        if (cached != null) return cached;
        if (!visiting.add(bone.name()) || visiting.size() > 128) throw new IOException("Invalid bone hierarchy");
        var parent = bone.parent().map(bones::get).orElse(null);
        var result = new Matrix4f(parent == null ? camera : pose(parent));
        var pivot = bone.pivot();
        float x = component(pivot, 0) / 16, y = component(pivot, 1) / 16, z = component(pivot, 2) / 16;
        var rotation = bone.rotate();
        result.translate(x, y, z)
            .rotateZYX(component(rotation, 2), component(rotation, 1), component(rotation, 0))
            .translate(-x, -y, -z);
        visiting.remove(bone.name());
        poses.put(bone.name(), result);
        return result;
    }

    private static float component(FloatList values, int i) {
        return values.size() > i ? values.getFloat(i) : 0;
    }
}
