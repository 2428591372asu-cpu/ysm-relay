package com.asu.ysmrelay.client;

import com.asu.ysmrelay.YsmRelay;
import com.asu.ysmrelay.net.RelayNetwork;
import com.asu.ysmrelay.net.msg.PreviewReply;
import com.asu.ysmrelay.net.msg.PreviewRequest;
import com.asu.ysmrelay.upload.PreviewImage;
import com.asu.ysmrelay.ysm.YsmAccess;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/** 由业务列表提供当前行。右栏没有独立目录、搜索或导航，只保留该行的预览资源。 */
public abstract class PreviewListScreen extends Screen {
    protected record Target(String key, String title, String detail, String review, @Nullable Path file) {}
    protected static final int TEXT = 0xFFF3EFE0;
    protected static final int MUTED = 0xFFABC0C3;
    protected static final int ACCENT = 0xFF77E1C6;
    private static long sequence;

    private final WeakReference<ClientLevel> world = new WeakReference<>(Minecraft.getInstance().level);
    private Target target;
    private ModelStage stage = new ModelStage();
    private Object snapshot;
    private Map<String, YsmCatalog.Model> available = Map.of();
    private long request;
    private int delay;
    private int waiting;
    private int retries;
    private int checkSupplement;
    private int drag = -1;
    private boolean matched;
    private String status = "loading";
    private String imageLabel;
    private int left;
    private int top;
    private int right;
    private int bottom;
    private Button copy;
    private Button rotate;
    private Button reset;
    private Button texture;
    private Button animation;
    private Button retry;
    private Button verify;
    private Button angle;
    private int view;

    protected PreviewListScreen(Component title) {
        super(title);
    }

    protected abstract boolean permitted();

    protected static Component text(String key, Object... args) {
        return Component.translatable("screen.ysm_relay." + key, args);
    }

    protected Button button(String key, int x, int y, int w, Runnable action) {
        var label = key.length() == 1 ? Component.literal(key) : text(key);
        return addRenderableWidget(Button.builder(label, b -> action.run()).bounds(x, y, w, 18).build());
    }

    protected void previewArea(int x, int y, int width, int endY, @Nullable Runnable close) {
        left = x + 4;
        right = x + width - 4;
        top = y + 28;
        bottom = endY;
        int half = (right - left - 4) / 2;
        copy = close == null
            ? button("preview.copy", right - 50, y + 3, 50, this::copyIdentity)
            : button("×", right - 18, y + 3, 18, close);
        texture = button("preview.texture", left, bottom - 42, half, this::changeTexture);
        animation = button("preview.motion", left + half + 4, bottom - 42, right - left - 4 - half,
            () -> stage.changeAnimation(hasShiftDown() ? -1 : 1));
        rotate = button("preview.rotate", left, bottom - 20, half, () -> stage.rotating = !stage.rotating);
        reset = button("preview.reset", left + half + 4, bottom - 20, right - left - half - 4, () -> stage.reset());
        rotate.setTooltip(Tooltip.create(text("preview.controls")));
        retry = button("preview.retry", (left + right - 80) / 2, (top + bottom) / 2 + 9, 80,
            () -> reload(target));
        verify = button("preview.verify", left, bottom - 42, half, () -> {
            view = view == 0 ? 1 : 0;
            refreshPreview();
        });
        angle = button("preview.next_angle", left + half + 4, bottom - 42, right - left - half - 4, () -> {
            view = 1 + Math.floorMod(view - 1 + (hasShiftDown() ? -1 : 1), 4);
            refreshPreview();
        });
        angle.setTooltip(Tooltip.create(text("preview.angle_hint")));
        updateCopy();
        updateButtons();
    }

    protected void preview(@Nullable Target next) {
        if (!Objects.equals(target, next)) {
            view = 0;
            reload(next);
        }
    }

    /** 列表变化只需要补齐缺图或图标。已经打开的原件和完整图片保留缩放与视角。 */
    protected boolean needsPreviewRefresh() {
        return target != null && (target.review().isEmpty() || (view == 0
            && delay == 0 && waiting == 0 && (!stage.ready() || "icon".equals(imageLabel))));
    }

    protected void refreshPreview() {
        reload(target);
    }

    private void reload(@Nullable Target next) {
        release();
        target = next;
        if (target == null || !target.review().isEmpty()) {
            snapshot = null;
            available = Map.of();
        }
        delay = target == null ? 0 : 4;
        retries = 0;
        status = "loading";
        updateCopy();
        updateButtons();
    }

    private void release() {
        LocalPreviews.cancel(request);
        request = ++sequence;
        drag = -1;
        delay = waiting = checkSupplement = 0;
        matched = false;
        imageLabel = null;
        stage.close();
        stage = new ModelStage();
    }

    private void updateCopy() {
        if (copy == null || target == null) {
            return;
        }
        if (target.file() == null) {
            boolean review = !target.review().isEmpty();
            copy.setMessage(text(review ? "preview.copy_review" : "preview.copy"));
            copy.setTooltip(Tooltip.create(Component.literal(review ? "#" + target.review() : target.key())));
        } else {
            copy.setTooltip(Tooltip.create(text("preview.close")));
        }
    }

    private void copyIdentity() {
        if (target != null) {
            minecraft.keyboardHandler.setClipboard(target.review().isEmpty() ? target.key() : target.review());
            copy.setMessage(text("preview.copied"));
        }
    }

    private void start() {
        waiting = 20 * 45;
        if (target.file() != null) {
            LocalPreviews.load(request, target.file());
        } else if (!target.review().isEmpty()) {
            RelayNetwork.toServer(new PreviewRequest(request, target.review(), target.key(), view));
        } else {
            var model = available.get(target.key());
            if (model == null) {
                fail("unavailable", null);
            } else {
                stage.show(model);
            }
        }
    }

    boolean showMatchingModel(ModelContent content) {
        var key = YsmAccess.key(YsmAccess.INSTANCE.identity(content)).toString();
        var model = available.get(key);
        if (model == null || !content.representation().containerId()
            .equals(model.entry().displayRepresentation().containerId())) {
            return false;
        }
        stage.show(model);
        matched = true;
        return true;
    }

    private boolean current() {
        return minecraft.level != null && world.get() == minecraft.level && permitted();
    }

    static PreviewListScreen active(long id) {
        return Minecraft.getInstance().screen instanceof PreviewListScreen screen && screen.current()
            && screen.target != null && screen.request == id && screen.waiting > 0 ? screen : null;
    }

    static void localResult(long id, PreviewImage image, Throwable error) {
        var screen = active(id);
        if (screen == null || screen.target.file() == null || screen.matched) {
            return;
        }
        if (image == null) {
            screen.fail(error == null ? "missing" : "failed", error);
        } else {
            screen.show(image, image.icon() ? "icon" : "local");
        }
    }

    public static void accept(PreviewReply reply) {
        var screen = active(reply.requestId());
        if (screen == null || screen.target.review().isEmpty()) {
            return;
        }
        if (screen.stage.ready() && reply.status() != PreviewReply.Status.UNAVAILABLE) {
            // 申请刚入队时可能先拿到图标。补图未到时保留原图和玩家已调整的视角。
            screen.waiting = 0;
            if (reply.status() == PreviewReply.Status.SUPPLIED) {
                screen.stage.close();
                screen.stage = new ModelStage();
                screen.show(reply.image(), "supplied");
            }
            screen.updateButtons();
            return;
        }
        switch (reply.status()) {
            case READY -> {
                screen.show(reply.image(), reply.image().icon() ? "icon" : "image");
                if (reply.image().icon() && screen.stage.ready()) {
                    screen.checkSupplement = 45;
                }
            }
            case SUPPLIED -> screen.show(reply.image(), "supplied");
            case RENDERED -> screen.show(reply.image(), "view" + screen.view);
            case BUSY -> screen.retry("busy", 3, 6);
            case MISSING -> screen.retry("missing", 1, 35);
            case UNAVAILABLE -> screen.fail("unavailable", null);
            case FAILED -> screen.fail(screen.view == 0 ? "failed" : "unrenderable", null);
        }
        screen.updateButtons();
    }

    private void retry(String reason, int attempts, int ticks) {
        // 进入待审后的补图有可能比列表稍晚到达，最多为缺图重试一次。
        if (++retries <= attempts) {
            waiting = 0;
            request = ++sequence;
            delay = retries * ticks;
            status = "loading";
        } else {
            fail(reason, null);
        }
    }

    private void show(PreviewImage image, String label) {
        try {
            stage.show(image);
            imageLabel = label;
            waiting = 0;
        } catch (RuntimeException | LinkageError failure) {
            fail("failed", failure);
        }
    }

    private void fail(String key, Throwable error) {
        if (error != null) {
            YsmRelay.LOGGER.warn("[ysm-relay] 记录预览失败", error);
        }
        release();
        status = key;
    }

    @Override
    public void tick() {
        if (!current()) {
            minecraft.setScreen(null);
            return;
        }
        if (target == null) {
            return;
        }
        try {
            if (target.review().isEmpty()) {
                var latest = YsmCatalog.INSTANCE.snapshot();
                if (snapshot != latest) {
                    snapshot = latest;
                    available = Map.of();
                    if (latest != null) {
                        available = YsmCatalog.INSTANCE.allowed(latest);
                    }
                    reload(target);
                }
            }
            if (delay > 0 && --delay == 0) {
                start();
            }
            if (checkSupplement > 0 && --checkSupplement == 0) {
                request = ++sequence;
                start();
            }
            stage.tick();
            if (stage.live()) {
                waiting = 0;
            } else if (waiting > 0 && --waiting == 0 && !stage.ready()) {
                fail("timeout", null);
            }
        } catch (RuntimeException | LinkageError failure) {
            fail("failed", failure);
        }
        updateButtons();
    }

    private void changeTexture() {
        try {
            stage.changeTexture(hasShiftDown() ? -1 : 1);
            waiting = 20 * 45;
        } catch (RuntimeException | LinkageError failure) {
            fail("failed", failure);
        }
        updateButtons();
    }

    private void updateButtons() {
        if (copy == null) {
            return;
        }
        copy.visible = target != null;
        boolean review = target != null && !target.review().isEmpty();
        verify.visible = review;
        angle.visible = review && view != 0 && stage.ready();
        verify.setY(stage.ready() ? bottom - 42 : bottom - 20);
        verify.setWidth(angle.visible ? (right - left - 4) / 2 : right - left);
        if (review) {
            verify.setMessage(text(view == 0 ? "preview.verify" : "preview.poster"));
            verify.setTooltip(Tooltip.create(text(view == 0 ? "preview.render_hint" : "preview.review_hint")));
        }
        retry.visible = target != null && delay == 0 && waiting == 0 && !stage.ready();
        rotate.visible = texture.visible = animation.visible = stage.live();
        reset.visible = stage.ready();
        texture.active = stage.hasTextures();
        animation.active = stage.hasAnimations();
        if (stage.live()) {
            rotate.setMessage(text(stage.rotating ? "preview.pause" : "preview.rotate"));
            controlLabel(texture, "texture", stage.textureName());
            controlLabel(animation, "motion", stage.animationName());
        }
    }

    private void controlLabel(Button button, String key, String value) {
        var label = text("preview." + key, value);
        var clipped = RelayUi.trim(font, label.getString(), button.getWidth() - 8);
        if (!button.getMessage().getString().equals(clipped)) {
            button.setMessage(Component.literal(clipped));
            button.setTooltip(Tooltip.create(label));
        }
    }

    private int stageBottom() {
        boolean review = target != null && !target.review().isEmpty();
        return bottom - (stage.live() || review && stage.ready() ? 46 : review || stage.ready() ? 24 : 2);
    }

    private boolean inside(double x, double y) {
        return target != null && x >= left && x < right && y >= top && y < stageBottom();
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        if (target != null && current()) {
            int w = right - left;
            int h = stageBottom() - top;
            int labelWidth = copy.getX() - left - 5;
            g.fill(left - 4, top - 28, right + 4, bottom, 0xF0121A20);
            g.drawString(font, RelayUi.trim(font, target.title(), labelWidth), left, top - 25, TEXT);
            g.drawString(font, RelayUi.trim(font, target.detail(), labelWidth), left, top - 13, MUTED, false);
            g.fillGradient(left, top, right, top + h, 0xFF31424C, 0xFF1B252E);
            if (stage.ready()) {
                try {
                    stage.draw(g, left, top, w, h, partialTick);
                } catch (RuntimeException | LinkageError failure) {
                    fail("failed", failure);
                }
                if (imageLabel != null) {
                    var label = text("preview." + imageLabel).getString();
                    g.drawString(font, RelayUi.trim(font, label, reset.getX() - left - 4), left + 2,
                        bottom - 15, "supplied".equals(imageLabel) ? 0xFFFFD27F : ACCENT);
                }
            } else {
                var lines = font.split(text("preview." + status), Math.max(1, w - 12));
                int y = top + (h - lines.size() * 11 - (retry.visible ? 22 : 0)) / 2;
                for (var line : lines) {
                    g.drawString(font, line, left + (w - font.width(line)) / 2, y, MUTED);
                    y += 11;
                }
            }
        }
        super.render(g, mx, my, partialTick);
        if (target != null && mx >= left && mx < copy.getX() && my >= top - 28 && my < top) {
            var label = Component.literal(target.title() + "\n" + target.detail() + "\n" + target.key());
            g.renderTooltip(font, font.split(label, Math.min(290, width - 30)), mx, my);
        } else if (imageLabel != null && mx >= left && mx < reset.getX() && my >= bottom - 22 && my < bottom) {
            var hint = text(target.review().isEmpty() ? "preview.pan" : view == 0 ? "preview.review_hint" : "preview.render_hint");
            g.renderTooltip(font, font.split(hint, Math.min(250, width - 32)), mx, my);
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if ((button == 0 || button == 1) && inside(x, y) && stage.ready()) {
            setFocused(null);
            drag = button;
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (button == drag && stage.ready()) {
            stage.drag(button == 1, dx, dy, right - left, stageBottom() - top);
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        drag = -1;
        return super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (inside(x, y) && stage.ready()) {
            stage.zoom(delta);
            return true;
        }
        return super.mouseScrolled(x, y, delta);
    }

    @Override
    public void removed() {
        try {
            release();
        } finally {
            target = null;
            snapshot = null;
            available = Map.of();
            super.removed();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
