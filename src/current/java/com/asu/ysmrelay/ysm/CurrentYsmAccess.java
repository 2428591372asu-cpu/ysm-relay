package com.asu.ysmrelay.ysm;

import com.elfmcys.ysm.capability.AuthModelsCapabilityProvider;
import com.elfmcys.ysm.capability.ModelInfoCapabilityProvider;
import com.elfmcys.ysm.config.ServerConfig;
import com.elfmcys.ysm.format.parser.ModelParser;
import com.elfmcys.ysm.format.parser.RawCompileResult;
import com.elfmcys.ysm.format.vfs.VirtualFileSystem;
import com.elfmcys.ysm.model.ModelRuntime;
import com.elfmcys.ysm.model.catalog.ReloadStatus;
import com.elfmcys.ysm.model.catalog.content.ManagedContainer;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogAccess;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogRecord;
import com.elfmcys.ysm.model.catalog.source.ModelCatalogSources;
import com.elfmcys.ysm.model.domain.CatalogLocation;
import com.elfmcys.ysm.model.domain.CatalogRootKind;
import com.elfmcys.ysm.model.domain.ModelId;
import com.elfmcys.ysm.model.domain.PublishedModelId;
import com.elfmcys.ysm.model.service.ServerModelService;
import com.elfmcys.ysm.model.storage.ContentStorageBinding;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerPlayer;

/** 使用单 model 根及 RestrictedModelList 的 YSM 快照。 */
public final class CurrentYsmAccess implements YsmAccess {
    @Override
    public Path uploadRoot() {
        return ModelCatalogSources.modelsPath();
    }

    @Override
    public Path authRoot() {
        return uploadRoot().resolve("relay-auth");
    }

    @Override
    public void checkDestination(Path destination, String identity, boolean restricted) throws IOException {
        var root = uploadRoot().toAbsolutePath().normalize();
        var relative = root.relativize(destination.toAbsolutePath().normalize()).toString().replace('\\', '/');
        var prefix = ModelRuntime.paths().globalEnabled() ? "global:" : "local:";
        var policy = ServerConfig.modelPolicy();
        if (policy == null || policy.restricted(prefix + relative, ModelId.parse(identity)) != restricted) {
            throw new IOException("YSM RestrictedModelList 与目标权限不一致，请检查 path:" + prefix + "relay-auth/*");
        }
    }

    @Override
    public ModelContent open(Path file) throws IOException {
        return ManagedContainer.openDirect(file, CatalogLocation.BUILTIN_DEFAULT);
    }

    @Override
    public ModelContent bindLocalPreview(ModelContent content) {
        return ((ManagedContainer) content).withStorageBinding(
            ContentStorageBinding.local(ModelRuntime.system().storage().local()));
    }

    @Override
    public String identity(ModelContent content) {
        return content.modelId().toString();
    }

    @Override
    public String identity(RawCompileResult compiled) {
        return compiled.modelHash().toString();
    }

    @Override
    public String scan(VirtualFileSystem source) throws IOException {
        return ModelParser.scanModelHash(source).toString();
    }

    @Override
    public Path sourceFile(CatalogRecord record) {
        if (record.location().rootKind() == CatalogRootKind.BUILTIN || record.source() == null) {
            return null;
        }
        return record.source().logicalPath();
    }

    @Override
    public CompletableFuture<Reload> reload() {
        return ServerModelService.instance().reload().thenApply(result ->
            new Reload(result.status() == ReloadStatus.COMMITTED, result.modelCount(), result.errorCount()));
    }

    @Override
    public boolean grant(ServerPlayer player, String identity) {
        var id = ModelId.parse(identity);
        return player.getCapability(AuthModelsCapabilityProvider.AUTH_MODELS_CAP).map(capability -> {
            if (capability.containModel(id)) {
                return false;
            }
            capability.addModel(id);
            return true;
        }).orElse(false);
    }

    @Override
    public boolean revoke(ServerPlayer player, String identity) {
        var id = ModelId.parse(identity);
        var removed = player.getCapability(AuthModelsCapabilityProvider.AUTH_MODELS_CAP)
            .map(capability -> capability.removeModel(id)).orElse(false);
        if (removed) {
            player.getCapability(ModelInfoCapabilityProvider.MODEL_INFO_CAP).ifPresent(selection -> {
                if (selection.getModelId() instanceof PublishedModelId.Model selected && selected.hash().equals(id)) {
                    var record = YsmBridge.serverCatalog().map(c -> c.catalog().byModelId().get(id)).orElse(null);
                    if (record != null && record.entry().access() == CatalogAccess.AUTHORIZED) {
                        selection.forceIntrinsicDefault();
                        ServerModelService.instance().publishPlayerSelection(player, selection,
                            ServerModelService.SelectionNotice.ASSIGNMENT);
                    }
                }
            });
        }
        return removed;
    }
}
