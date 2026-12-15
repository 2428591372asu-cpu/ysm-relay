package com.asu.ysmrelay.ysm;

import com.elfmcys.ysm.AssetPaths;
import com.elfmcys.ysm.capability.AuthModelsCapabilityProvider;
import com.elfmcys.ysm.capability.ModelInfoCapabilityProvider;
import com.elfmcys.ysm.capability.ModelSelectionService;
import com.elfmcys.ysm.format.parser.ModelParser;
import com.elfmcys.ysm.format.parser.RawCompileResult;
import com.elfmcys.ysm.format.vfs.VirtualFileSystem;
import com.elfmcys.ysm.model.ModelRuntime;
import com.elfmcys.ysm.model.catalog.content.ModelContent;
import com.elfmcys.ysm.model.catalog.snapshot.CatalogRecord;
import com.elfmcys.ysm.model.catalog.source.CatalogLocation;
import com.elfmcys.ysm.model.catalog.source.CatalogRootIdentity;
import com.elfmcys.ysm.model.catalog.source.CatalogRootKind;
import com.elfmcys.ysm.model.catalog.source.ModelCatalogSources;
import com.elfmcys.ysm.model.catalog.source.ModelSourceDiscovery;
import com.elfmcys.ysm.model.catalog.source.ModelSourceKey;
import com.elfmcys.ysm.model.catalog.source.ModelSourceKind;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelPath;
import com.elfmcys.ysm.model.service.ServerModelService;
import com.elfmcys.ysm.model.storage.ContentStorageBinding;
import com.elfmcys.ysm.model.storage.ManagedContainer;
import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerPlayer;

final class LegacyYsmAccess implements YsmAccess {
    @Override
    public Path uploadRoot() {
        return ModelCatalogSources.customPath();
    }

    @Override
    public Path authRoot() {
        var paths = ModelRuntime.paths();
        return paths.global().map(AssetPaths.GlobalDirectories::authRoot).orElseGet(paths::authModelsRoot);
    }

    @Override
    public void checkDestination(Path destination, String identity, boolean restricted) {
        // 此版 YSM 按 custom / auth 两个根目录直接分类。
    }

    @Override
    public ModelContent open(Path file) throws IOException {
        return ManagedContainer.openDirect(file, CatalogLocation.DEFAULT);
    }

    @Override
    public ModelContent bindLocalPreview(ModelContent content) throws IOException {
        var container = (ManagedContainer) content;
        var file = container.file().toAbsolutePath();
        var root = new CatalogRootIdentity(CatalogRootKind.CUSTOM, file.getParent());
        var key = new ModelSourceKey(root, new ModelPath(file.getFileName().toString()),
            ModelSourceKind.DIRECT_CONTAINER);
        var source = ModelSourceDiscovery.observe(key, file);
        return container.withStorageBinding(ContentStorageBinding.local(ModelRuntime.system().storage().local(), source));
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
        var container = (ManagedContainer) record.binding().content();
        if (container.residentOnly() || record.location().rootKind() == CatalogRootKind.BUILTIN) {
            return null;
        }
        var binding = container.storageBinding();
        if (binding != null && binding.localSource().isPresent()) {
            return binding.localSource().get().logicalPath();
        }
        return container.file();
    }

    @Override
    public CompletableFuture<Reload> reload() {
        return ServerModelService.instance().reload()
            .thenApply(result -> new Reload(result.success(), result.modelCount(), result.errorCount()));
    }

    @Override
    public boolean grant(ServerPlayer player, String identity) {
        var id = Hash256.parse(identity);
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
        var id = Hash256.parse(identity);
        var removed = player.getCapability(AuthModelsCapabilityProvider.AUTH_MODELS_CAP).map(capability -> {
            if (!capability.containModel(id)) {
                return false;
            }
            capability.removeModel(id);
            return true;
        }).orElse(false);
        if (removed) {
            YsmBridge.serverCatalog().ifPresent(catalog ->
                player.getCapability(ModelInfoCapabilityProvider.MODEL_INFO_CAP).ifPresent(selection -> {
                    if (id.equals(selection.getModelId()) && !selection.ignoresGrantsFor(id)
                        && catalog.find(id).filter(model -> model.location().rootKind() == CatalogRootKind.AUTH)
                            .isPresent() && ModelSelectionService.selectDefault(selection, catalog)) {
                        selection.markDirty();
                    }
                }));
        }
        return removed;
    }
}
