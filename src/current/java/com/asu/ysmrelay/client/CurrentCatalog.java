package com.asu.ysmrelay.client;

import com.elfmcys.ysm.client.gui.CustomGuiPlayerEntity;
import com.elfmcys.ysm.model.session.client.ClientCatalogSnapshot;
import com.elfmcys.ysm.model.resource.client.ModelRenderTarget;
import com.elfmcys.ysm.model.service.ClientModelService;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public final class CurrentCatalog implements YsmCatalog {
    @Override
    public Object snapshot() {
        return ClientModelService.current().map(ClientModelService::catalog).orElse(null);
    }

    @Override
    public Map<String, Model> allowed(Object snapshot) {
        var catalog = (ClientCatalogSnapshot) snapshot;
        var permitted = new HashMap<String, Model>();
        catalog.models().forEach((id, entry) -> {
            if (catalog.permitsRuntimeContent(id)) {
                permitted.put(com.asu.ysmrelay.ysm.YsmAccess.key(id.toString()).toString(), new Model(entry));
            }
        });
        return permitted;
    }

    @Override
    public void select(CustomGuiPlayerEntity entity, Model model, String texture) {
        entity.updateModelAndTexture(model.entry().modelHash(), texture);
    }

    @Override
    public Set<String> animations(ModelRenderTarget target) {
        return target.playerResources().animations().keySet();
    }
}
