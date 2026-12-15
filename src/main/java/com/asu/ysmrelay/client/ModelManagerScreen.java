package com.asu.ysmrelay.client;

import com.asu.ysmrelay.net.msg.DataReply;
import com.asu.ysmrelay.net.msg.DataRequest;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.Nullable;

/** 只在模型页渲染可用资源。切换到拉黑名单时立即释放右栏。 */
public final class ModelManagerScreen extends ListsScreen {
    private Button models;
    private Button blocked;

    public ModelManagerScreen(@Nullable Screen parent) {
        super(parent, DataRequest.KIND_MANAGED);
    }

    @Override
    protected void addHeader() {
        models = button("manage.tab_models", right - 229, 6, 58, () -> switchTo(DataRequest.KIND_MANAGED));
        blocked = button("manage.tab_blocked", right - 167, 6, 57, () -> switchTo(DataRequest.KIND_BLOCKED));
        models.active = kind != DataRequest.KIND_MANAGED;
        blocked.active = kind != DataRequest.KIND_BLOCKED;
    }

    @Override
    protected void addActions() {
        if (kind == DataRequest.KIND_BLOCKED) {
            action("manage.unblock", entry -> command("ysmrelay unblock " + entry.modelId()));
        } else {
            action("manage.delete", entry -> confirm(entry, DeleteConfirmScreen.Mode.DELETE));
            action("manage.block", entry -> confirm(entry, DeleteConfirmScreen.Mode.DELETE_BLOCK));
        }
    }

    private void confirm(DataReply.Entry entry, DeleteConfirmScreen.Mode mode) {
        if (ClientPaths.skipDeleteConfirm()) {
            String commandName = mode == DeleteConfirmScreen.Mode.DELETE ? "delete" : "deleteblock";
            command("ysmrelay " + commandName + " " + entry.modelId() + " confirm");
        } else {
            minecraft.setScreen(new DeleteConfirmScreen(this, entry.modelId(), entry.fileName(), mode));
        }
    }
}
