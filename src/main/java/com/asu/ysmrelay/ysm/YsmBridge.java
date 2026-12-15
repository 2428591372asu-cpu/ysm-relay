package com.asu.ysmrelay.ysm;

import com.elfmcys.ysm.capability.AuthModelsCapabilityProvider;
import com.elfmcys.ysm.model.catalog.snapshot.ServerCatalog;
import com.elfmcys.ysm.model.domain.Hash256;
import com.elfmcys.ysm.model.domain.ModelPackDescriptor;
import com.elfmcys.ysm.model.service.ServerModelService;
import com.elfmcys.ysm.network.forge.SessionProtocolHandler;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.ModList;

/** YSM 目录与授权的服务端入口。索引只保留展示字段和来源路径，不持有容器、原生缓冲或世界。 */
public final class YsmBridge {
    /** YSM 玩家模型主界面。用字符串而不是 import，理由见 {@link #isYsmPlayerModelScreen}。 */
    private static final String PLAYER_MODEL_SCREEN = "com.elfmcys.ysm.client.gui.PlayerModelScreen";

    private YsmBridge() {}

    /** 已安装的 YSM 版本字符串（形如 {@code 3.0-dev-forge+mc1.20.1}）；未安装返回空。 */
    public static Optional<String> ysmVersion() {
        return ModList.get().getModContainerById("ysm")
            .map(container -> container.getModInfo().getVersion().toString());
    }

    /**
     * YSM 版本是否在受支持范围内（3.x）。
     *
     * <p>不用 Forge 的 {@code versionRange} 做这件事：{@code 3.0-dev-forge} 按 Maven 版本序
     * 排在 {@code 3.0} 之前，写 {@code [3.0,4.0)} 会把当前开发版判成不满足依赖，直接导致 mod 不加载。
     */
    public static boolean versionOk() {
        var version = ysmVersion().orElse(null);
        return version != null && majorOf(version) == 3;
    }

    private static int majorOf(String version) {
        var end = 0;
        while (end < version.length() && Character.isDigit(version.charAt(end))) {
            end++;
        }
        if (end == 0) {
            return -1;
        }
        try {
            return Integer.parseInt(version.substring(0, end));
        } catch (NumberFormatException overflow) {
            return -1;
        }
    }

    /** 服务端模型服务是否已经建立（集成服务器与专用服务器都算）。 */
    public static boolean serverReady() {
        return ServerModelService.current().isPresent();
    }

    /** 服务端当前目录快照；服务未建立或目录尚未就绪时返回空。 */
    public static Optional<ServerCatalog> serverCatalog() {
        return ServerModelService.current().flatMap(ServerModelService::catalog);
    }

    private record Model(String identity, String name, String address, Path file, boolean restricted) {}

    private static WeakReference<Object> snapshot = new WeakReference<>(null);
    private static Map<Hash256, Model> index = Map.of();

    private static synchronized Map<Hash256, Model> models() {
        var current = serverCatalog().map(ServerCatalog::catalog).orElse(null);
        if (current == null) {
            return Map.of();
        }
        if (snapshot.get() != current) {
            var result = new LinkedHashMap<Hash256, Model>();
            for (var record : current.byModelId().values()) {
                var identity = YsmAccess.INSTANCE.identity(record.binding().content());
                var entry = record.entry();
                result.put(YsmAccess.key(identity), new Model(identity, entry.presentation().displayName(),
                    entry.path().value(), YsmAccess.INSTANCE.sourceFile(record),
                    entry.access() == com.elfmcys.ysm.model.catalog.snapshot.CatalogAccess.AUTHORIZED));
            }
            index = Map.copyOf(result);
            snapshot = new WeakReference<>(current);
        }
        return index;
    }

    public static Set<Hash256> serverModelIds() {
        return models().keySet();
    }

    /** 单根 YSM 的访问权由 RestrictedModelList 决定，不能仅按目录名推断。 */
    public static boolean restricted(Hash256 modelId) {
        var model = models().get(modelId);
        return model != null && model.restricted();
    }

    public static Optional<Path> modelFile(Hash256 modelId) {
        return Optional.ofNullable(models().get(modelId)).map(Model::file);
    }

    public static Optional<String> identity(Hash256 modelId) {
        return Optional.ofNullable(models().get(modelId)).map(Model::identity);
    }

    public static Optional<String> displayName(Hash256 modelId) {
        return Optional.ofNullable(models().get(modelId)).map(Model::name).filter(name -> !name.isBlank());
    }

    public static Optional<String> displayPath(Hash256 modelId) {
        return Optional.ofNullable(models().get(modelId)).map(Model::address);
    }

    public static List<ModelPackDescriptor> serverPacks() {
        return serverCatalog().map(ServerCatalog::packs).orElseGet(List::of);
    }

    public static CompletableFuture<YsmAccess.Reload> reloadServerCatalog() {
        return YsmAccess.INSTANCE.reload();
    }

    public static Map<Hash256, Path> serverFiles() {
        var result = new LinkedHashMap<Hash256, Path>();
        models().forEach((key, model) -> {
            if (model.file() != null) {
                result.put(key, model.file());
            }
        });
        return result;
    }

    /** 两代授权集合的元素类型不同，均按原生模型 ID 转为 relay 索引。 */
    private static Map<Hash256, String> grantIdentities(ServerPlayer player) {
        var result = new LinkedHashMap<Hash256, String>();
        player.getCapability(AuthModelsCapabilityProvider.AUTH_MODELS_CAP).ifPresent(capability -> {
            Set<?> granted = capability.getAuthModels();
            for (var id : granted) {
                result.put(YsmAccess.key(id.toString()), id.toString());
            }
        });
        return result;
    }

    public static Set<Hash256> grantsOf(ServerPlayer player) {
        return Set.copyOf(grantIdentities(player).keySet());
    }

    public static List<Hash256> grant(ServerPlayer player, Collection<Hash256> modelIds) {
        var applied = new ArrayList<Hash256>();
        for (var key : modelIds) {
            var id = identity(key).orElse(null);
            if (id != null && YsmAccess.INSTANCE.grant(player, id)) {
                applied.add(key);
            }
        }
        if (!applied.isEmpty()) {
            refreshGrants(player);
        }
        return applied;
    }

    public static List<Hash256> revoke(ServerPlayer player, Collection<Hash256> modelIds) {
        var applied = new ArrayList<Hash256>();
        var granted = grantIdentities(player);
        for (var key : modelIds) {
            var id = granted.get(key);
            if (id != null && YsmAccess.INSTANCE.revoke(player, id)) {
                applied.add(key);
            }
        }
        if (!applied.isEmpty()) {
            refreshGrants(player);
        }
        return applied;
    }

    /** 把授权变化同步到客户端；YSM 内部会重发该玩家的目录可见性。 */
    public static void refreshGrants(ServerPlayer player) {
        SessionProtocolHandler.refreshGrants(player);
    }

    // ---------------------------------------------------------------------
    // 客户端界面判定
    // ---------------------------------------------------------------------

    /**
     * 这个 {@code Screen} 是不是 YSM 的玩家模型主界面（{@code PlayerModelScreen}）。
     *
     * <p>**用类名逐级上溯，不写 {@code instanceof}，也不 import**。两个理由：
     * <ul>
     *   <li>本类同时被专用服务端加载（{@code YsmRelay.commonSetup} 直接调本类）。
     *       {@code PlayerModelScreen} 继承自 {@code net.minecraft.client.gui.screens.Screen}，
     *       而 client 包在专用服务端根本不存在。为一个 UI 判定把这个类拽进服务端的类加载路径，
     *       换来的只会是 {@code NoClassDefFoundError}。</li>
     *   <li>上溯而不是全等：YSM 的模型界面子页都继承同一个基类，按名字上溯才能一处覆盖。</li>
     * </ul>
     *
     * <p>判定失败（类名变了、YSM 结构变了）一律返回 {@code false}：界面注入是锦上添花，
     * 少了按钮玩家还能用快捷键，不值得为此抛异常。
     */
    public static boolean isYsmPlayerModelScreen(Object screen) {
        if (screen == null) {
            return false;
        }
        for (var type = screen.getClass(); type != null; type = type.getSuperclass()) {
            if (PLAYER_MODEL_SCREEN.equals(type.getName())) {
                return true;
            }
        }
        return false;
    }
}
