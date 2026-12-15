package com.asu.ysmrelay.client;

import com.asu.ysmrelay.net.msg.DataReply;
import com.asu.ysmrelay.net.msg.DataReply.Entry;
import com.asu.ysmrelay.net.msg.DataRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/** 一份列表、一条当前记录。右栏的预览和所有操作始终绑定同一条记录。 */
public class ListsScreen extends PreviewListScreen {
    private static final int ROW = 28;
    private static final int TOP = 58;
    private final Screen parent;
    private final RecordSelection list = new RecordSelection();
    private final List<Button> actions = new ArrayList<>();
    private EditBox search;
    private Button previous;
    private Button next;
    private Button refresh;
    private int refreshIn;
    private int cooldown;
    private int left;
    private int split;
    private int actionLeft;
    private int actionCount;
    private boolean loaded;
    private boolean refreshing;
    private boolean timedOut;
    private Object managedSnapshot;
    protected int kind;
    protected int right;

    public ListsScreen(@Nullable Screen parent, int kind) {
        super(text(switch (kind) {
            case DataRequest.KIND_MINE -> "list.mine_title";
            case DataRequest.KIND_MY_PENDING -> "list.my_pending_title";
            case DataRequest.KIND_PENDING -> "list.pending_title";
            case DataRequest.KIND_MANAGED, DataRequest.KIND_BLOCKED -> "manage.title";
            default -> throw new IllegalArgumentException("Unknown list " + kind);
        }));
        this.parent = parent;
        this.kind = kind;
    }

    private long requestId;
    private int page;
    private int pages = 1;
    private int total;
    private int rows;
    private int debounce;
    private boolean selectLast;
    private boolean refreshAgain;

    private void adjustRows() {
        int cap = ClientSettings.current().map(snapshot -> snapshot.listMaxEntries).orElse(DataReply.PAGE_LIMIT);
        int nextRows = Math.max(1, Math.min(Math.min(cap, DataReply.PAGE_LIMIT), (height - TOP - 32) / ROW));
        if (loaded && rows > 0 && nextRows != rows && list.current() != null) {
            page = list.resizedPage(page, rows, nextRows);
        }
        rows = nextRows;
        list.rows(rows);
    }

    void received(DataReply message) {
        if (kind != message.kind) return;
        if (message.id == 0) {
            if (debounce == 0) {
                // 翻页或搜索已发出时，先接收该页，随后合并刷新，避免被通知拉回旧页。
                if (refreshing) refreshAgain = true;
                else if (refreshIn == 0 || refreshIn > 3) refreshIn = 3;
                cooldown = 20;
                sync();
            }
            return;
        }
        if (message.id != requestId || !refreshing || debounce > 0) return;
        requestId = 0;
        var old = list.current();
        boolean moved = page != message.page;
        page = message.page;
        pages = message.pages();
        rows = message.rows;
        list.rows(rows);
        total = message.total;
        list.replace(message.entries);
        if (moved && (old == null || !old.equals(list.current()))) list.select(selectLast ? list.size() - 1 : 0);
        selectLast = false;
        loaded = true;
        timedOut = false;
        if (old != null && old.equals(list.current()) && needsPreviewRefresh()) {
            refreshPreview();
        }
        refreshing = false;
        refresh.active = true;
        refreshIn = refreshAgain ? 3 : 0;
        refreshAgain = false;
        if (cooldown > 0) {
            cooldown = 6;
        }
        sync();
    }

    @Override
    protected void init() {
        String query = search == null ? "" : search.getValue();
        left = Math.max(8, (width - 680) / 2);
        right = width - left;
        split = blocked() ? right : left + (right - left) * 46 / 100;
        adjustRows();
        actions.clear();
        managedSnapshot = kind == DataRequest.KIND_MANAGED ? catalogSnapshot() : null;
        addHeader();
        button("upload.back", right - 50, 6, 50, this::onClose);
        refresh = button("settings.refresh", right - 106, 6, 52, this::request);
        var hint = text("list.search");
        search = addRenderableWidget(new EditBox(font, left + 2, 33, split - left - 4, 18, hint));
        search.setMaxLength(DataRequest.MAX_QUERY);
        search.setHint(hint);
        search.setValue(query);
        search.setResponder(value -> {
            page = total = 0;
            pages = 1;
            list.search(value);
            requestId = 0;
            refreshIn = 0;
            loaded = timedOut = false;
            refreshing = true;
            refresh.active = false;
            debounce = 4;
            sync();
        });

        previous = button("<", left, height - 26, 22, () -> turn(-1));
        next = button(">", split - 22, height - 26, 22, () -> turn(1));
        if (!blocked()) {
            previewArea(split + 5, 29, right - split - 5, height - 32, null);
        }
        actionLeft = blocked() ? right - 106 : split + 5;
        actionCount = kind == DataRequest.KIND_MANAGED || kind == DataRequest.KIND_PENDING ? 2 : 1;
        if (blocked()) {
            next.setX(actionLeft - 26);
        }
        addActions();
        sync();
        request();
    }

    private void request() {
        request(page, false);
    }

    private void request(int target, boolean last) {
        if (permitted()) {
            debounce = 0;
            selectLast = last;
            refreshAgain = false;
            refreshing = true;
            timedOut = false;
            refresh.active = false;
            refreshIn = 100;
            requestId = ClientLists.nextId();
            sync();
            ClientLists.request(kind, requestId, target, rows, search.getValue());
        }
    }

    protected void addHeader() {}

    protected final void switchTo(int target) {
        preview(null);
        list.replace(List.of());
        list.search("");
        page = total = debounce = 0;
        pages = 1;
        requestId = 0;
        loaded = false;
        cooldown = 0;
        search = null;
        kind = target;
        rebuildWidgets();
    }

    private boolean blocked() {
        return kind == DataRequest.KIND_BLOCKED;
    }

    private static Object catalogSnapshot() {
        try {
            return YsmCatalog.INSTANCE.snapshot();
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    private boolean review() {
        return kind == DataRequest.KIND_PENDING || kind == DataRequest.KIND_MY_PENDING;
    }

    @Override
    protected boolean permitted() {
        return ClientSettings.canViewList(kind);
    }

    private void sync() {
        previous.active = !refreshing && page > 0;
        next.active = !refreshing && page + 1 < pages;
        var entry = list.current();
        if (entry == null || blocked()) {
            preview(null);
        } else {
            String details = review() ? "#" + entry.extra() + "  ·  " + RelayUi.size(entry.size()) : detail(entry);
            preview(new Target(entry.modelId(), entry.fileName(), details, review() ? entry.extra() : "", null));
        }
        for (var action : actions) {
            action.visible = entry != null;
            action.active = entry != null && cooldown == 0 && !refreshing && !timedOut;
        }
    }

    protected final void action(String key, Consumer<Entry> callback) {
        int w = (right - actionLeft - 4 * (actionCount - 1)) / actionCount;
        int x = actionLeft + actions.size() * (w + 4);
        actions.add(button(key, x, height - 26, actions.size() == actionCount - 1 ? right - x : w, () -> {
            var entry = list.current();
            if (entry != null && permitted() && cooldown == 0 && !refreshing && !timedOut) {
                callback.accept(entry);
            }
        }));
    }

    protected void addActions() {
        switch (kind) {
            case DataRequest.KIND_MINE -> action("list.delete", entry -> minecraft.setScreen(
                new ConfirmScreen(confirmed -> {
                    if (confirmed && permitted()) {
                        command("relayme delete " + entry.modelId() + " confirm");
                    }
                    minecraft.setScreen(this);
                }, text("manage.confirm_title"), text("manage.confirm_body", entry.fileName()))));
            case DataRequest.KIND_MY_PENDING -> action("list.cancel", entry -> command("relayme cancel " + entry.extra()));
            case DataRequest.KIND_PENDING -> {
                action("list.approve", entry -> command("ysmrelay approve " + entry.extra()));
                action("list.reject", entry -> command("ysmrelay reject " + entry.extra()));
            }
            default -> throw new IllegalStateException("Unsupported list " + kind);
        }
    }

    protected final void command(String message) {
        if (minecraft.getConnection() != null && permitted()) {
            minecraft.getConnection().sendCommand(message);
            setFocused(null);
            cooldown = 100;
            refreshIn = 8;
            sync();
        }
    }

    @Override
    public void tick() {
        super.tick();
        if (minecraft.screen != this) {
            return;
        }
        search.tick();
        if (debounce > 0 && --debounce == 0) request();
        // 首次进管理页时服务端可能还在重扫上一条批准的模型，等 YSM 发布新目录后再取一次。
        if (kind == DataRequest.KIND_MANAGED && !refreshing && refreshIn == 0 && cooldown == 0) {
            var snapshot = catalogSnapshot();
            if (snapshot != managedSnapshot) {
                managedSnapshot = snapshot;
                refreshIn = 8;
            }
        }
        if (refreshIn > 0 && --refreshIn == 0) {
            if (refreshing && !refreshAgain) {
                refreshing = false;
                requestId = 0;
                timedOut = true;
                refresh.active = true;
                sync();
            } else {
                request();
            }
        }
        if (cooldown > 0 && --cooldown == 0) {
            sync();
        }
    }

    private void turn(int step) {
        if (!refreshing && page + step >= 0 && page + step < pages) {
            request(page + step, false);
        }
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (button == 0 && x >= left && x < split && y >= TOP && y < TOP + list.visible().size() * ROW) {
            setFocused(null);
            if (list.select(list.start() + (int) (y - TOP) / ROW)) {
                sync();
            }
            return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (delta != 0 && x >= left && x < split && y >= TOP && y < height - 30) {
            turn(delta > 0 ? -1 : 1);
            return true;
        }
        return super.mouseScrolled(x, y, delta);
    }

    @Override
    public boolean keyPressed(int key, int code, int modifiers) {
        if (search.isFocused()) {
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                setFocused(null);
                return true;
            }
        } else if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
            setFocused(null);
            int step = key == GLFW.GLFW_KEY_UP ? -1 : 1;
            if (list.move(step)) {
                sync();
            } else if (!refreshing && page + step >= 0 && page + step < pages) {
                request(page + step, step < 0);
            }
            return true;
        } else if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) {
            setFocused(null);
            turn(key == GLFW.GLFW_KEY_LEFT ? -1 : 1);
            return true;
        }
        return super.keyPressed(key, code, modifiers);
    }

    private String detail(Entry entry) {
        if (review()) {
            return RelayUi.size(entry.size()) + "  ·  #" + entry.extra();
        }
        String by = "";
        if (kind == DataRequest.KIND_MANAGED || blocked()) {
            if (!entry.extra().isBlank()) {
                by = entry.extra() + "  ·  ";
            } else if (kind == DataRequest.KIND_MANAGED) {
                by = text("manage.local").getString() + "  ·  ";
            }
        }
        return by + (blocked() ? "" : RelayUi.size(entry.size()) + "  ·  ") + RelayUi.shortKey(entry.modelId());
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        renderBackground(g);
        g.fill(left, 3, right, 27, 0xEE121A20);
        int headerRoom = right - left - (this instanceof ModelManagerScreen ? 239 : 116);
        var label = RelayUi.trim(font, title.getString(), headerRoom);
        g.drawString(font, label, left + 4, 11, TEXT);
        int countX = left + 12 + font.width(label);
        var count = "·  " + total;
        if (countX + font.width(count) < left + headerRoom) {
            g.drawString(font, count, countX, 11, ACCENT);
        }
        g.fill(left, 29, split, height - 32, 0xEE18232B);
        int footerEnd = blocked() ? actionLeft - 4 : split;
        g.drawCenteredString(font, (page + 1) + " / " + pages, (left + footerEnd) / 2, height - 21, TEXT);
        Entry hovered = null;
        int y = TOP;
        for (var entry : list.visible()) {
            boolean current = entry == list.current();
            boolean hover = mx >= left && mx < split && my >= y && my < y + ROW;
            if (hover) {
                hovered = entry;
            }
            if (current || hover) {
                g.fill(left + 1, y, split - 1, y + ROW - 1, current ? 0xFF24473F : 0xFF313F48);
            }
            if (current) {
                g.fill(left + 1, y, left + 3, y + ROW - 1, ACCENT);
            }
            int room = split - left - 21;
            g.drawString(font, RelayUi.trim(font, entry.fileName(), room), left + 7, y + 4, current ? ACCENT : TEXT);
            g.drawString(font, RelayUi.trim(font, detail(entry), room), left + 7, y + 16, MUTED, false);
            if (!blocked()) {
                g.drawString(font, ">", split - 11, y + 9, current ? ACCENT : MUTED, false);
            }
            y += ROW;
        }
        if (list.size() == 0) {
            var message = timedOut ? "list.timeout" : !loaded && refreshing ? "list.loading" : !search.getValue().isBlank()
                ? "preview.empty" : blocked() ? "manage.blocked_empty" : "list.empty";
            g.drawCenteredString(font, text(message), (left + split) / 2, (height + TOP - 42) / 2, MUTED);
            if (!blocked()) {
                g.fill(split + 5, 29, right, height - 32, 0xDE121A20);
                g.drawCenteredString(font, text("preview.none"), (split + 5 + right) / 2, (height - 12) / 2, MUTED);
            }
        }
        super.render(g, mx, my, partialTick);
        if (hovered != null && font.width(hovered.fileName()) > split - left - 21) {
            var info = Component.literal(hovered.fileName() + "\n" + detail(hovered) + "\n" + hovered.modelId());
            g.renderTooltip(font, font.split(info, Math.min(260, width - 42)), mx, my);
        }
    }

    @Override
    public void removed() {
        managedSnapshot = null;
        super.removed();
    }

    @Override
    public void onClose() {
        ScreenNavigator.backTo(parent);
    }
}
