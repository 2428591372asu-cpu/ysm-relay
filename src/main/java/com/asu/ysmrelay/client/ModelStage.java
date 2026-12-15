package com.asu.ysmrelay.client;

import com.asu.ysmrelay.upload.PreviewImage;
import com.elfmcys.ysm.client.animation.AnimationRegister;
import com.elfmcys.ysm.client.event.RegisterEntityRenderersEvent;
import com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.model.resource.client.ModelResourcePurpose;
import com.elfmcys.ysm.util.RenderUtil;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/** 画面只拥有一个私有预览实体或一张动态纹理，从不操作玩家的选模状态。 */
final class ModelStage implements AutoCloseable {
    private CustomGuiPlayerEntity entity;
    private YsmCatalog.Model model;
    private ModelRenderTarget installed;
    private List<String> textures = List.of();
    private List<String> animations = List.of();
    private int texture;
    private int animation;
    private ResourceLocation image;
    private int imageWidth;
    private int imageHeight;
    private float yaw;
    private float pitch;
    private float zoom;
    private float panX;
    private float panY;
    boolean rotating;

    ModelStage() {
        reset();
    }

    void reset() {
        yaw = 165;
        pitch = -5;
        zoom = 1;
        panX = 0;
        panY = 0;
        rotating = false;
    }

    void show(YsmCatalog.Model model) {
        this.model = model;
        textures = model.textures();
        entity = new CustomGuiPlayerEntity(ModelResourcePurpose.FULL);
        YsmCatalog.INSTANCE.select(entity, model, textures.get(texture));
        entity.checkModelUpdate();
    }

    void show(PreviewImage preview) {
        imageWidth = preview.width();
        imageHeight = preview.height();
        var texture = new DynamicTexture(imageWidth, imageHeight, false);
        try {
            var pixels = texture.getPixels();
            var bytes = ByteBuffer.wrap(preview.rgba()).order(ByteOrder.LITTLE_ENDIAN);
            for (int y = 0; y < imageHeight; y++) {
                for (int x = 0; x < imageWidth; x++) {
                    pixels.setPixelRGBA(x, y, bytes.getInt());
                }
            }
            texture.upload();
            image = Minecraft.getInstance().getTextureManager().register("ysm_relay_preview", texture);
        } catch (RuntimeException | Error failure) {
            texture.close();
            throw failure;
        }
    }

    boolean live() {
        return installed != null;
    }

    boolean ready() {
        return live() || image != null;
    }

    void tick() {
        if (entity == null) {
            return;
        }
        entity.checkModelUpdate();
        if (entity.modelLoadFailure() != null) {
            throw new IllegalStateException("YSM preview could not be loaded", entity.modelLoadFailure());
        }
        var target = entity.displayedModel();
        if (target != installed) {
            installed = target;
            if (target != null) {
                var names = YsmCatalog.INSTANCE.animations(target);
                animations = names.stream().filter(name -> !name.isBlank() && !name.startsWith("——"))
                    .sorted().toList();
                animation = Math.max(0, animations.indexOf(AnimationRegister.IDLE));
            }
        }
        if (rotating && live()) {
            yaw = Mth.wrapDegrees(yaw + 1.5F);
        }
    }

    boolean hasTextures() {
        return live() && textures.size() > 1;
    }

    boolean hasAnimations() {
        return live() && animations.size() > 1;
    }

    String textureName() {
        return textures.isEmpty() ? "" : model.textureLabel(textures.get(texture));
    }

    String animationName() {
        return animations.isEmpty() ? "" : animations.get(animation);
    }

    void changeTexture(int step) {
        if (hasTextures()) {
            texture = Math.floorMod(texture + step, textures.size());
            YsmCatalog.INSTANCE.select(entity, model, textures.get(texture));
            installed = null;
            animations = List.of();
        }
    }

    void changeAnimation(int step) {
        if (hasAnimations()) {
            animation = Math.floorMod(animation + step, animations.size());
        }
    }

    void drag(boolean pan, double dx, double dy, int width, int height) {
        if (pan || !live()) {
            panX = Mth.clamp(panX + (float) dx, -width, width);
            panY = Mth.clamp(panY + (float) dy, -height, height);
        } else {
            rotating = false;
            yaw = Mth.wrapDegrees(yaw + (float) dx * 1.5F);
            pitch = Mth.clamp(pitch - (float) dy, -75, 85);
        }
    }

    void zoom(double steps) {
        zoom = Mth.clamp(zoom * (float) Math.pow(1.12, steps), 0.25F, 4.0F);
    }

    void draw(GuiGraphics graphics, int x, int y, int width, int height, float partialTick) {
        graphics.enableScissor(x, y, x + width, y + height);
        try {
            int centerX = x + width / 2 + Math.round(panX);
            int centerY = y + height / 2 + Math.round(panY);
            if (image != null) {
                float scale = zoom * Math.min((width - 8F) / imageWidth, (height - 8F) / imageHeight);
                int w = Math.max(1, Math.round(imageWidth * scale));
                int h = Math.max(1, Math.round(imageHeight * scale));
                RenderSystem.enableBlend();
                RenderSystem.defaultBlendFunc();
                try {
                    graphics.blit(image, centerX - w / 2, centerY - h / 2, w, h, 0, 0, imageWidth, imageHeight,
                        imageWidth, imageHeight);
                } finally {
                    RenderSystem.disableBlend();
                }
            } else if (live() && entity.displayedModel() == installed) {
                var preview = entity.getPreviewInfo();
                var pose = animations.isEmpty() ? AnimationRegister.IDLE : animationName();
                if (!preview.hasPreview(pose)) {
                    preview.setPreview(pose);
                }
                float scale = Math.min(height * 0.405F, width * 0.43F) * zoom;
                graphics.flush();
                // YSM 的渲染器已沿模型轴平移 0.8，补足到约 0.94 即可让双脚和头顶同时入画。
                drawEntity(centerX, centerY + scale * 0.14F, scale, partialTick);
            }
        } finally {
            graphics.disableScissor();
        }
    }

    private void drawEntity(float x, float y, float scale, float partialTick) {
        var stack = RenderSystem.getModelViewStack();
        var original = stack.last();
        try {
            RenderUtil.renderTextureScreenEntity(x, y, scale, pitch, yaw, partialTick, entity,
                RegisterEntityRenderersEvent.getPlayerRenderer(), false);
        } finally {
            // 两版 YSM 的预览方法在正常返回时自行恢复状态。渲染抛错时也要恢复宿主 GUI。
            if (stack.last() != original) {
                stack.popPose();
                RenderSystem.applyModelViewMatrix();
                Minecraft.getInstance().getEntityRenderDispatcher().setRenderShadow(true);
                Lighting.setupFor3DItems();
                RenderUtil.setRenderingInInventory(false);
            }
        }
    }

    @Override
    public void close() {
        if (image != null) {
            Minecraft.getInstance().getTextureManager().release(image);
            image = null;
        }
        if (entity != null) {
            var old = entity;
            entity = null;
            installed = null;
            old.retire();
        }
    }
}
