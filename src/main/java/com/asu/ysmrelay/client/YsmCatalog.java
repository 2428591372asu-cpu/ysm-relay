package com.asu.ysmrelay.client;

import com.asu.ysmrelay.ysm.YsmAccess;
import com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity;
import com.elfmcys.ysm.model.catalog.client.entry.CatalogModelMetadata;
import com.elfmcys.ysm.model.catalog.client.entry.ClientCatalogEntry;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;

/** 仅消费当前客户端目录。权限和模型请求都交由 YSM 会话裁定。 */
public interface YsmCatalog {
    YsmCatalog INSTANCE = YsmAccess.load("com.asu.ysmrelay.client.CurrentCatalog", LegacyCatalog::new);

    record Model(ClientCatalogEntry entry) {
        public List<String> textures() {
            var metadata = CatalogModelMetadata.from(entry);
            var textures = new ArrayList<String>();
            var first = metadata.defaultTexture();
            textures.add(first);
            entry.displayRepresentation().view().getPlayer().getTextureNames().stream()
                .filter(name -> !name.equals(first)).sorted().forEach(textures::add);
            return textures;
        }

        public String textureLabel(String texture) {
            var locale = Minecraft.getInstance().getLanguageManager().getSelected();
            return CatalogModelMetadata.from(entry).localized(locale, "files.player.texture." + texture, texture);
        }
    }

    Object snapshot();
    Map<String, Model> allowed(Object snapshot);
    void select(CustomGuiPlayerEntity entity, Model model, String texture);
    Set<String> animations(ModelRenderTarget target);
}
