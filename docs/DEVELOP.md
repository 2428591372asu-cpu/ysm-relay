# 开发与构建

## 环境

- JDK 17
- 仓库自带的 Gradle wrapper（`./gradlew` / `gradlew.bat`）
- 首次构建需要联网拉 Forge / NeoGradle 依赖；之后可加 `--offline`

## 克隆即构建

仓库提供两份 YSM 编译依赖和 YSM 使用的 QuickBuffers 编译依赖，来源与重建方式见 [libs/README.md](../libs/README.md)。运行时使用玩家安装的 YSM。

```bash
git clone https://github.com/2428591372asu-cpu/ysm-relay.git
cd ysm-relay
./gradlew build          # Windows: .\gradlew.bat build
```

产物：`build/libs/ysm_relay-<version>.jar`。

## 自检

```bash
./gradlew verification
```

自检不会启动 Minecraft 或加载 YSM 原生库。`build` 的 `check` 也会执行以下三组测试。

- `PieceStateMachineCheck` 检查分片顺序、超量拒收、封口、清理、损坏台账备份和待审补图文件。
- `ListPreviewCheck` 检查按审核号保持选择、处理后的相邻记录、自动上传开关和权限、搜索与分页、跨页缩放、RGBA 尺寸上限和 UTF-8 列表预算。
- `StabilityCheck` 检查个人及全服配额、授权名单语义、文件快照和路径绑定、台账写失败、静态几何的深度与透明像素、无效几何和渲染上限。

## 两套 3.0-dev 接口

主源集使用哈希版 YSM。Gradle 单独编译 `src/current/java`，从该源集移除旧版 YSM，并加入 `ysm-3.0-modelid-compileonly.jar`。运行时通过 `ModelId` 是否存在选择服务端和客户端适配器。构建出的单个模组包含两个适配器，不打包 YSM 类。

原有 64 位十六进制 ID 和 `hash:` ID 复用同一 32 字节键。具名模型对 `ysm-relay:model-id:` 加完整规范 ID 做 SHA-256，生成台账和上传协议使用的键。涉及 YSM 授权时保留原始 ID。用同一具名 ID 发布不同内容会触发重复检查，建议新版本使用新 ID。

## relay 协议 13

- 消息 0 至 5 处理上传。探测、回应和取消使用同一请求号，获准后同时绑定传输编号。客户端按连接和任务丢弃迟到响应。探测等待 45 秒，其他阶段连续 180 秒无进展就取消。
- 消息 6 至 8 处理配置。快照区分全服自动上传开关和当前玩家的上传资格。收到有效快照后才允许扫描，服务端会在探测和入库时复查。
- 消息 9 和 10 处理五种列表。服务端按权限取数并按关键词分页，单页最多 15 条、24 KiB。请求号 0 表示通知当前列表刷新，普通查询使用递增的正数。图片和列表有独立的请求号。
- 消息 11 和 12 查询待审预览。视图 0 是作者或上传者提供的图片，视图 1 至 4 是服务端生成的原件核验图。服务端在请求到达和回包前分别检查记录和权限。客户端仅显示对应连接、世界、列表和请求的结果。图片最长边为 320 像素，切换记录时释放上一张纹理。

消息 13 仅供上传者在收到待审回执后为缺图的原始归档或旧包补图。补图任务复用 YSM 的 `managementPreview`，在原连接有效时发送。优先无损压缩像素，超过 28 KiB 再缩小。解码时限制输出尺寸并校验帧长度。审核号、模型键及上传者必须匹配，服务端只允许在已存在的待审目录内新建一次补图。优先使用内嵌预览图，补图回包标记为 `SUPPLIED`，不能覆盖模型或替换内嵌预览。消息 14 返回写入结果。补图和预览读取使用独立的有界队列。队列忙或回执超时时，客户端会退避重试，每份补图最多发送 5 次。

## 原件核验和入库

`ReviewSnapshot` 在工作线程中复制待审文件并计算 SHA-256。身份、大小或已记录的摘要不符时中止。旧版条目首次核验通过后写入摘要。预览和批准均使用已验证的快照，结束后清理临时文件。

`ReviewRenderer` 从 YSM 的主模型定义读取骨骼、立方体和基础贴图。`ReviewRaster` 在 CPU 上进行正交投影、深度测试及贴图采样。上限为 8 MiB 几何数据、4096 根骨骼、16384 个立方体和 65536 个面，单帧最多检查 2400 万个候选像素。它不依赖 Minecraft 客户端或图形上下文。超出支持范围时返回失败状态，界面保留回到作者图片的入口。

`ReviewApprovals` 将批准前的文件读取放到后台。单条审批和模式切换的批处理都在服务端线程重新校验权限或模式、模型标识与配额，再提交入库。台账成功写盘后才更新内存，提交失败时尝试还原记录和文件。`SourceStamp` 绑定已发布文件的规范路径和 SHA-256，供本人删除与受限模型首次授权核对。没有绑定信息的旧版入库记录由管理员处理。

## 使用自己改过的 YSM

以下是旧版哈希 API 的重建方式。新版 ModelId API 见 [依赖说明](../libs/README.md)。

```bash
# 1. 先在 YSM 主仓编译出 class
cd ../ysm && ./gradlew compileJava

# 2. 回到 relay，删掉仓库自带的那份，再重新生成
cd ../relay
rm libs/ysm-3.0-dev-compileonly.jar        # Windows: Remove-Item libs\ysm-3.0-dev-compileonly.jar
./gradlew ysmDevJar
./gradlew build
```

`YSM_PROJECT_DIR` 可指向任意已编译的 YSM 目录；不设时默认 `../ysm`。

## 开发运行

```bash
./gradlew runClient
./gradlew runServer
```

运行目录在 `run/client`、`run/server`。YSM 本体需要自己放进对应的 `mods/`。

## 项目结构

```
build.gradle            构建、YSM compileOnly、自检任务
gradle.properties       版本号与 mod 元数据
libs/                   仓库自带的 YSM dev jar（只用于编译）
artifacts/legacy/       0.2.0 的历史产物，仅存档
docs/
  ADMIN.md              服主手册（命令、权限、删除行为）
  USER-GUIDE.md         玩家使用说明
  DEVELOP.md            本文件
  YSM-INTEGRATION.md    YSM 3.0 接入点调研
  archive/              早期计划文档
src/main/java/com/asu/ysmrelay/
  client/               列表右栏预览、上传面板、设置页、管理页与自动上传
  command/              /ysmrelay 与 /relayme
  config/               配置定义、同步、权限、服务端列表
  net/                  通道 ysm_relay:upload 与消息体
  upload/               探测、接收、落盘、待审队列、台账、路径
  admin/                授权矩阵、模型搬迁与删除
  ysm/                  服务端目录、模型标识与授权兼容层
src/current/java/       单模型根与 ModelId 版 YSM 适配器
src/main/resources/     mods.toml、语言文件、pack.mcmeta
src/verification/java/  零依赖自检
```

## 发版

1. 改 `gradle.properties` 里的 `mod_version`
2. `./gradlew build verification`
3. 提交并推送，打 tag `v<version>`
4. 把 `build/libs/ysm_relay-<version>.jar` 传到对应的 GitHub Release

## 许可证

YSM（Yes Steve Model）以 Apache License 2.0 发布。`libs/` 中两份 `*-compileonly.jar` 仅用于编译期类型检查。运行时由实际安装的 YSM 提供这些类。
