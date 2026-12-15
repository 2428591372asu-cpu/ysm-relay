package com.asu.ysmrelay.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import net.minecraft.ChatFormatting;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * 客户端上传面板：把「去文件夹里找模型，再敲一条命令」换成「点一下」。
 *
 * <p>列表只做一件事——把本机模型根下面的候选文件列出来。点一行切换选中，点「上传」把
 * **所有选中项**交给 {@link ClientUploads} 排队，进度直接读它暴露的 volatile 字段 +
 * {@link ClientUploads#outcomeOf} 的逐文件结局，不额外维护第二套状态。
 *
 * <p>选中用 {@link Path} 而不是行号：重扫会重排列表，行号会漂，路径不会。
 *
 * <p>刻意不用 {@code ObjectSelectionList}：它在这一版里要额外处理 hover、旁白与滚动继承，
 * 而这里只需要「一行一个文件、能多选、能滚」。手写滚动比继承一整棵控件树更小、更可控。
 */
public final class UploadPanelScreen extends PreviewListScreen {
    private static final int ROW_HEIGHT = 22;
    private static final int PREVIEW_WIDTH = 54;
    private static final ExecutorService VALIDATOR = Executors.newSingleThreadExecutor(runnable -> {
        var thread = new Thread(runnable, "ysm-relay-validate");
        thread.setDaemon(true);
        return thread;
    });
    private static final int MAX_ROWS = 500;
    private static final int SCAN_DEPTH = 6;
    private static final List<String> EXTENSIONS = List.of(".mxc", ".ysm", ".zip", ".7z");

    private final List<LocalModel> models = new ArrayList<>();
    /** 跨搜索和翻页保留选择，提交顺序由完整列表决定。 */
    private final Set<Path> selected = new LinkedHashSet<>();
    /** 搜索过滤后的可见列表。 */
    private final List<LocalModel> view = new ArrayList<>();
    private int page;
    @Nullable
    private EditBox searchBox;

    /** 已经通过 YSM 解析器验证的文件。 */
    private final Set<LocalModel> verified = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** 预检没通过的文件 → 原因。只作为提示，不再禁止上传（最终由服务端判定）。 */
    private final java.util.Map<LocalModel, String> rejected =
        new java.util.concurrent.ConcurrentHashMap<>();
    private volatile long validation;
    private Path lastFolder;
    private Button previous;
    private Button next;

    private int listLeft;
    private int listRight;
    private int rowsRight;
    private LocalModel inspected;
    private int listTop;
    private int listBottom;
    private int scroll;

    /** 上一级界面；从 YSM 模型界面进来时是一个真实屏幕，从快捷键进来时为 null。 */
    @Nullable
    private final Screen parent;

    @Nullable
    private Button uploadButton;

    @Nullable
    private Button cancelButton;
    @Nullable
    private Button selectAllButton;

    public UploadPanelScreen() {
        this(null);
    }

    public UploadPanelScreen(@Nullable Screen parent) {
        super(Component.translatable("screen.ysm_relay.upload.title"));
        this.parent = parent;
    }

    @Override
    public void onClose() {
        // 「取消」和 ESC 都按返回上一级处理，而不是直接回到游戏。
        ScreenNavigator.backTo(parent);
    }

    @Override
    protected void init() {
        String query = searchBox == null ? "" : searchBox.getValue();
        var folder = ClientPaths.manualFolder();
        if (!folder.equals(lastFolder)) {
            page = 0;
            query = "";
            lastFolder = folder;
        }
        listLeft = Math.max(9, (width - 680) / 2);
        listRight = width - listLeft;
        listTop = 76;
        listBottom = height - 63;
        int area = listRight - listLeft;
        models.clear();
        models.addAll(scan(folder));
        selected.removeIf(path -> models.stream().noneMatch(model -> model.path().equals(path)));

        fileButton("back", listRight - 56, 6, 56, this::onClose);
        fileButton("choose_folder", listRight - 66, 29, 66, () -> minecraft.setScreen(new UploadFolderScreen(this)));
        fileButton("folder", listRight - 141, 29, 71, () -> ClientFiles.openFolder(ClientPaths.manualFolder()));
        var prompt = Component.translatable("screen.ysm_relay.upload.search");
        searchBox = addRenderableWidget(new EditBox(font, listLeft, 52, area - 112, 18, prompt));
        searchBox.setMaxLength(194);
        searchBox.setHint(prompt);
        searchBox.setValue(query);
        searchBox.setResponder(text -> {
            page = 0;
            applyFilter();
        });
        previous = addRenderableWidget(Button.builder(Component.literal("<"), button -> turnPage(-1))
            .bounds(listRight - 106, 52, 22, 18).build());
        next = addRenderableWidget(Button.builder(Component.literal(">"), button -> turnPage(1))
            .bounds(listRight - 22, 52, 22, 18).build());
        int y = height - 58;
        int w = (area - 12) / 4;
        selectAllButton = fileButton("all", listLeft, y, w, this::toggleSelectAll);
        uploadButton = fileButton("upload", listLeft + w + 4, y, w, this::uploadSelected);
        cancelButton = fileButton("stop", listLeft + 2 * (w + 4), y, w, ClientUploads::cancel);
        fileButton("rescan", listLeft + 3 * (w + 4), y, w, this::rescan);
        int split = listLeft + area / 2;
        previewArea(split + 5, 51, listRight - split - 5, listBottom + 2, () -> inspect(null));
        applyFilter();
    }

    private Button fileButton(String label, int x, int y, int w, Runnable action) {
        return addRenderableWidget(Button.builder(Component.translatable("screen.ysm_relay.upload." + label),
            button -> action.run()).bounds(x, y, w, 18).build());
    }

    private int visibleRows() {
        return Math.max(1, (listBottom - listTop) / ROW_HEIGHT);
    }

    private int pages() {
        return Math.max(1, (view.size() + visibleRows() - 1) / visibleRows());
    }

    /** 只预检这一页。离开页面或快速翻页时，跳过已经过期的后台任务。 */
    private void validatePage() {
        long generation = ++validation;
        var candidates = view.subList(scroll, Math.min(view.size(), scroll + visibleRows())).stream()
            .filter(model -> !verified.contains(model) && !rejected.containsKey(model)).toList();
        if (candidates.isEmpty()) {
            return;
        }
        VALIDATOR.execute(() -> {
            for (var model : candidates) {
                if (generation != validation) {
                    return;
                }
                try {
                    com.asu.ysmrelay.upload.ModelIdentity.of(model.path());
                    if (generation == validation) {
                        verified.add(model);
                    }
                } catch (IOException | RuntimeException | LinkageError invalid) {
                    if (generation == validation) {
                        rejected.put(model, invalid.getMessage() == null
                            ? invalid.getClass().getSimpleName() : invalid.getMessage());
                    }
                }
            }
        });
    }

    @Override
    public void removed() {
        validation++;
        inspected = null;
        super.removed();
    }

    private void applyFilter() {
        var query = searchBox.getValue().strip().toLowerCase(Locale.ROOT);
        view.clear();
        for (var model : models) {
            if (query.isEmpty() || model.relative().toLowerCase(Locale.ROOT).contains(query)) {
                view.add(model);
            }
        }
        turnPage(0);
    }

    private void turnPage(int delta) {
        page = Math.max(0, Math.min(pages() - 1, page + delta));
        scroll = page * visibleRows();
        previous.active = page > 0;
        next.active = page + 1 < pages();
        var shown = view.subList(scroll, Math.min(view.size(), scroll + visibleRows()));
        inspect(inspected != null && shown.contains(inspected) ? inspected : null);
        refreshButtons();
        validatePage();
    }

    private void rescan() {
        inspect(null);
        validation++;
        verified.clear();
        rejected.clear();
        models.clear();
        models.addAll(scan(ClientPaths.manualFolder()));
        selected.removeIf(path -> models.stream().noneMatch(model -> model.path().equals(path)));
        applyFilter();
    }

    private boolean allSelected() {
        return !view.isEmpty() && view.stream().allMatch(model -> selected.contains(model.path()));
    }

    private void refreshButtons() {
        uploadButton.active = !ClientUploads.busy() && !selected.isEmpty();
        cancelButton.active = ClientUploads.busy();
        selectAllButton.setMessage(Component.translatable(allSelected()
            ? "screen.ysm_relay.upload.none" : "screen.ysm_relay.upload.all"));
        selectAllButton.active = !view.isEmpty();
    }

    /** 全选和取消全选只作用于过滤后的集合，保留其他查询下的勾选。 */
    private void toggleSelectAll() {
        boolean remove = allSelected();
        for (var model : view) {
            if (remove) {
                selected.remove(model.path());
            } else {
                selected.add(model.path());
            }
        }
        refreshButtons();
    }

    private void inspect(@Nullable LocalModel current) {
        inspected = current;
        rowsRight = current == null ? listRight : listLeft + (listRight - listLeft) / 2;
        searchBox.setWidth(rowsRight - listLeft - 98);
        previous.setX(rowsRight - 94);
        next.setX(rowsRight - 22);
        preview(current == null ? null : new Target(current.relative(), current.path().getFileName().toString(),
            RelayUi.size(current.size()) + "  ·  " + current.relative(), "", current.path()));
    }

    @Override
    protected boolean permitted() {
        return !ClientSettings.disabledByServer();
    }

    private void uploadSelected() {
        if (selected.isEmpty()) {
            return;
        }
        // 按列表顺序取，不用 selected 的插入顺序 —— 玩家看到的是列表，上传顺序应当跟列表一致
        var files = new ArrayList<Path>();
        for (var model : models) {
            if (selected.contains(model.path())) {
                files.add(model.path());
            }
        }
        if (files.isEmpty()) {
            return;
        }
        var problem = ClientUploads.enqueue(files);
        if (problem != null && Minecraft.getInstance().player != null) {
            Minecraft.getInstance().player.displayClientMessage(
                Component.literal("[ysm-relay] " + problem).withStyle(ChatFormatting.RED), false);
        }
        refreshButtons();
    }

    @Override
    public void tick() {
        super.tick();
        searchBox.tick();
        if (cancelButton.active != ClientUploads.busy()) {
            refreshButtons();
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        graphics.drawString(font, title, listLeft, 11, 0xFFF3EFE0);
        var picked = Component.translatable("screen.ysm_relay.upload.selected", selected.size());
        graphics.drawString(font, picked, listRight - 66 - font.width(picked), 11, 0xFF77E1C6);
        String root = ClientPaths.manualFolder().toString();
        int room = listRight - listLeft - 150;
        String shown = font.width(root) <= room ? root : "…" + font.plainSubstrByWidth(root, room - 8, true);
        graphics.drawString(font, shown, listLeft, 34, 0xFFABC0C3);
        graphics.drawCenteredString(font, (page + 1) + "/" + pages(), rowsRight - 47, 57, 0xFFF3EFE0);
        graphics.fill(listLeft - 2, listTop - 2, rowsRight + 2, listBottom + 2, 0xC0182229);
        LocalModel hovered = null;
        if (view.isEmpty()) {
            var key = models.isEmpty() ? "screen.ysm_relay.upload.empty" : "screen.ysm_relay.preview.empty";
            var lines = font.split(Component.translatable(key), listRight - listLeft - 10);
            int y = (listTop + listBottom) / 2 - lines.size() * 6;
            for (var line : lines) {
                graphics.drawString(font, line, width / 2 - font.width(line) / 2, y, 0xFFABC0C3);
                y += 12;
            }
        } else {
            hovered = renderRows(graphics, mouseX, mouseY);
        }
        renderProgress(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        if (hovered != null && mouseX < rowsRight - PREVIEW_WIDTH) {
            var detail = Component.literal(hovered.relative());
            var reason = rejected.get(hovered);
            if (reason != null) {
                detail.append("\n").append(Component.translatable("screen.ysm_relay.upload.warning", reason)
                    .withStyle(ChatFormatting.YELLOW));
            }
            graphics.renderTooltip(font, font.split(detail, Math.min(280, width - 40)), mouseX, mouseY);
        } else if (mouseY >= 29 && mouseY < 47 && mouseX >= listLeft && mouseX < listLeft + room) {
            graphics.renderTooltip(font, font.split(Component.literal(root), width - 40), mouseX, mouseY);
        }
    }

    @Nullable
    private LocalModel renderRows(GuiGraphics graphics, int mouseX, int mouseY) {
        LocalModel hovered = null;
        int last = Math.min(view.size(), scroll + visibleRows());
        int previewX = rowsRight - PREVIEW_WIDTH;
        for (int index = scroll; index < last; index++) {
            int y = listTop + (index - scroll) * ROW_HEIGHT;
            var model = view.get(index);
            boolean hover = mouseX >= listLeft && mouseX < rowsRight && mouseY >= y && mouseY < y + ROW_HEIGHT;
            if (hover) {
                hovered = model;
            }
            boolean checked = selected.contains(model.path());
            if (checked || hover) {
                graphics.fill(listLeft, y, rowsRight, y + ROW_HEIGHT - 1, checked ? 0xFF24473F : 0xFF2A353C);
            }
            graphics.drawString(font, checked ? "[x]" : "[ ]", listLeft + 4, y + 6, checked ? 0xFF77E1C6 : 0xFFFFFFFF);
            var size = RelayUi.size(model.size());
            if (rowsRight - listLeft < 224) {
                size = "";
            }
            int sizeX = previewX - font.width(size) - 6;
            graphics.drawString(font, size, sizeX, y + 6, 0xFFABC0C3, false);
            var state = statusMark(model.path());
            if (state != null) {
                graphics.drawString(font, state, sizeX - 14, y + 6, 0xFFFFFFFF);
            }
            boolean bad = rejected.containsKey(model);
            String label = (bad ? "⚠ " : "") + model.relative();
            graphics.drawString(font, RelayUi.trim(font, label, sizeX - listLeft - 42),
                listLeft + 22, y + 6, bad ? 0xFFFFD27F : 0xFFFFFFFF, false);
            graphics.fill(previewX, y + 1, rowsRight, y + ROW_HEIGHT - 2,
                model.equals(inspected) || hover && mouseX >= previewX ? 0xFF346555 : 0xFF263F3E);
            graphics.drawCenteredString(font, text(model.equals(inspected) ? "preview.close" : "preview.open"),
                previewX + PREVIEW_WIDTH / 2, y + 6, 0xFF9FEBD5);
        }
        return hovered;
    }

    /** 每行的状态位：这一批里这个文件的结局。没参与本批返回 null，不画。 */
    @Nullable
    private static Component statusMark(Path path) {
        var outcome = ClientUploads.outcomeOf(path);
        if (outcome == null) {
            return null;
        }
        return switch (outcome) {
            case QUEUED -> Component.literal("·").withStyle(ChatFormatting.GRAY);
            case RUNNING -> Component.literal("↑").withStyle(ChatFormatting.AQUA);
            case COMMITTED -> Component.literal("✓").withStyle(ChatFormatting.GREEN);
            case ALREADY -> Component.literal("=").withStyle(ChatFormatting.DARK_AQUA);
            case AWAITING -> Component.literal("?").withStyle(ChatFormatting.YELLOW);
            case REJECTED -> Component.literal("✗").withStyle(ChatFormatting.RED);
            case FAILED -> Component.literal("!").withStyle(ChatFormatting.DARK_RED);
            case CANCELLED -> Component.literal("-").withStyle(ChatFormatting.DARK_GRAY);
        };
    }

    private void renderProgress(GuiGraphics graphics) {
        var line = ClientUploads.statusLine();
        var phase = ClientUploads.phase();
        if (phase == ClientUploads.Phase.IDLE && line.isEmpty()) {
            graphics.drawString(font, Component.translatable("screen.ysm_relay.upload.count", view.size()),
                listLeft, height - 25, 0xFFABC0C3);
            return;
        }
        var barLeft = listLeft;
        var barRight = listRight;
        var barTop = height - 14;
        graphics.fill(barLeft, barTop, barRight, barTop + 6, 0x60000000);
        var fraction = Math.max(0.0F, Math.min(1.0F, ClientUploads.progress()));
        graphics.fill(barLeft, barTop, barLeft + (int)((barRight - barLeft) * fraction), barTop + 6, 0xFF40A0FF);

        var queued = ClientUploads.queuedCount();
        var tail = queued > 0 && ClientUploads.busy()
            ? Component.translatable("screen.ysm_relay.upload.queued", queued).getString() : "";
        var progress = RelayUi.trim(font, line, barRight - barLeft - font.width(tail));
        graphics.drawString(font, progress + tail, barLeft, barTop - 14, 0xFFABC0C3);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && mouseX >= listLeft && mouseX < rowsRight && mouseY >= listTop
            && mouseY < listTop + visibleRows() * ROW_HEIGHT) {
            var index = scroll + (int)((mouseY - listTop) / ROW_HEIGHT);
            if (index >= 0 && index < view.size()) {
                setFocused(null);
                if (mouseX >= rowsRight - PREVIEW_WIDTH) {
                    var item = view.get(index);
                    inspect(item.equals(inspected) ? null : item);
                    return true;
                }
                var path = view.get(index).path();

                if (!selected.remove(path)) {
                    selected.add(path);
                }
                refreshButtons();
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (delta != 0 && mouseX >= listLeft && mouseX < rowsRight && mouseY >= 50 && mouseY < listBottom) {
            turnPage(delta > 0 ? -1 : 1);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }

    /** 客户端自己的模型根下的候选文件。读目录失败按空列表处理，不打断界面。 */
    private static List<LocalModel> scan(Path root) {
        if (root == null || !Files.isDirectory(root)) {
            return List.of();
        }
        var found = new ArrayList<LocalModel>();
        try (Stream<Path> stream = Files.walk(root, SCAN_DEPTH)) {
            stream.filter(Files::isRegularFile).filter(UploadPanelScreen::looksLikeModel).limit(MAX_ROWS).forEach(path -> {
                try {
                    found.add(new LocalModel(path, root.relativize(path).toString(), Files.size(path),
                        Files.getLastModifiedTime(path).toMillis()));
                } catch (IOException ignored) {
                    // 单个文件读不到大小就跳过，不影响整份列表。
                }
            });
        } catch (IOException | RuntimeException failure) {
            return List.of();
        }
        found.sort(Comparator.comparing(LocalModel::relative));
        return found;
    }

    private static boolean looksLikeModel(Path path) {
        var name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        for (var extension : EXTENSIONS) {
            if (name.endsWith(extension)) {
                return true;
            }
        }
        return false;
    }

    private record LocalModel(Path path, String relative, long size, long modified) {}
}
