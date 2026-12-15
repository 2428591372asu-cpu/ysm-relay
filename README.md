# ysm-relay

YSM（Yes Steve Model）3.x 的附属模组。玩家可以在上传列表里预览并提交本机模型，服主可以在待审队列里看图并直接批准或拒绝。模型同步、按需下载和缓存仍由 YSM 负责。

**1.6.3** 在待审列表增加「核验原件」。审批人可以对照上传者的图片，检查服务端从待审文件生成的四个角度。搜索覆盖所有有权查看的记录，支持跨页查找和连续审批。

**升级请注意**　relay 协议为 `13`。服务端和装有 relay 的客户端需要一起更换，每端只保留一份 `ysm_relay-*.jar`。无需修改 YSM 本体。请保留原有配置和台账。旧版入库记录缺少源文件凭据，需要管理员核对后删除，详见[服主手册](docs/ADMIN.md)。

## 环境要求

| 项 | 要求 |
| --- | --- |
| Minecraft | 1.20.1 |
| Forge | 47 以上 |
| YSM | 3.x，客户端和服务端都要装 |
| Java | 17 |
| 本模组 | 两端版本必须一致 |

## 安装

1. 使用本地构建的 `build/libs/ysm_relay-*.jar`，或从 [Releases](https://github.com/2428591372asu-cpu/ysm-relay/releases) 下载对应版本。
2. 放进**客户端**与**服务端**的 `mods/` 目录。
3. 启动一次服务器，生成 `<存档>/serverconfig/ysm-relay-server.toml`，按需修改后重启。

## 快速上手

**服主**

1. 选上传模式：`uploadMode` 默认 `review`（全部待审）；想省事改成 `auto`。
2. 需要逐玩家授权时，先按 [服主手册](docs/ADMIN.md) 确认 YSM 的权限配置，再把 `targetRoot` 改成 `auth`。
3. 需要帮手时用 `/ysmrelay level grant <玩家> 2` 授予模型管理员。

**玩家**

1. 打开 YSM 玩家模型界面，点「模型分发设置」进入上传面板，也可按 `U`。
2. 点击文件行右侧的「预览」检查外观。点击文件名勾选模型，再点「上传」。
3. 在「我的待审」里选择申请，查看图片、核验原件或撤回。在「我的上传」里查看已入库的模型。

## 功能

### 列表预览

打开「模型分发设置」里的「待审队列」，选中一条申请，即可查看上传者、文件名、大小、审核编号和图片。右下方的「批准」与「拒绝」作用于当前申请。处理完成后列表会保留筛选条件，并选中相邻记录。

点击「核验原件」查看主模型的静态外观。「换角度」按正面、右侧、背面、左侧循环，按住 Shift 可反向切换。「返回图片」可与投稿图对照。

![待审队列中核验原件的正面视图](docs/images/pending-verified.png)

| 列表 | 选中记录后可做的事 |
| --- | --- |
| 待审队列 | 核验原件、对照投稿图、批准或拒绝 |
| 我的待审 | 查看待审图片、核验原件、撤回自己的申请 |
| 我的上传、模型管理 | 在 YSM 允许展示时实时查看模型，切换贴图和动作，按权限管理 |
| 上传面板 | 点击「预览」在本机查看文件，不改变勾选状态。点击「收起」关闭右栏 |

内嵌图和补图由模型作者或上传者提供，可能与实际模型不同。核验图使用主模型和首张基础贴图，不运行脚本和动画，也无法覆盖其他皮肤、特效或动态部件。未批准的模型不会加入公共目录，审核者只收到限尺寸图片。查看已发布模型时可拖动旋转、右键平移和滚轮缩放，预览不会更换玩家穿戴的模型。普通选模继续使用 YSM 原有界面。详见[玩家手册](docs/USER-GUIDE.md)。

### 上传

- 手动上传：多选、逐个进度、失败原因单独显示
- 自动上传：在设置页指定本地目录。收到服务端允许后才会扫描，入库、进入待审或确认重复后才记为已处理
- 支持 `.mxc`、旧版 `.ysm`（V1/V2/V3）、`.zip`、`.7z`
- 预检只做提示，最终以服务端判定为准

### 审批

| 模式 | 行为 |
| --- | --- |
| `review` | 所有上传进待审队列，批准后入库 |
| `auto` | 不超过 `autoApproveMaxBytes` 直接入库，超过转待审 |
| `full` | 不超过上限直接入库，超过直接拒绝 |

- 待审列表显示「上传者 · 模型名」，可以按上传者、文件名或审核编号搜索
- 切换模式时，队列里已有条目按新规则处理。单条和批量批准都会重新计算个人及全服配额，超额记录保留待审
- 玩家可以撤回自己未被审批的上传

### 管理

- 我的上传：查看自己的上传，删除已核实归属的源文件
- 模型管理：独立目录页，按上传者分组，支持搜索、翻页
- 删除：只删内容和记录，允许再传
- 拉黑：删除并禁止这个模型再次上传；拉黑名单可查看与解除
- 授权支持 `public`、`listed` 和 `except`。受限上传者离线时，首次授权可在登录后补发
- 名单：禁止上传玩家、上传白名单、审批组、管理组

### 界面

- 入口按钮挂在 YSM 模型界面上，另有热键 `U` 打开上传面板
- 服务器未装 relay 或单人存档未开放 LAN 时，分发功能不可用。YSM 自带的模型选择界面保持原样
- 被服主设为 0 级的玩家仍可进入功能页，但只能使用「我的上传」

## 权限等级

| 等级 | 谁能拿到 | 能做什么 |
| --- | --- | --- |
| 0 | 被服主授予 0 级 | 禁止上传/审批/管理他人模型；仍可进入功能页，只能管理自己的上传 |
| 1 | 所有玩家 | 上传；管理自己的上传 |
| 2 | op、审批组/管理组、被授予 | 审批、模型管理、名单管理 |
| 3 | 服主授予 | 与服主同权：2 级全部 + 分发等级 + 改配置 |

授予与撤销：

```
/ysmrelay level grant <玩家> <0-3>
/ysmrelay level revoke <uuid>
/ysmrelay level list
```

3 级只能授予不高于自己的等级；0 级只能由有分发权的人授予。

0 级玩家仍能打开功能页：顶部有一行红色提示，除「我的上传」外所有按钮置灰；`/relayme list|delete|cancel` 仍可用，只能操作自己的模型。上传、审批、管理他人模型和改配置都会被服务端拒绝。例外：LAN 房主的 `/ysmrelay` 命令面不受 0 级影响。

## 常用命令

### 玩家

```
/relayme list                    我上传过哪些模型
/relayme delete <模型> confirm   删除自己的模型
/relayme cancel <编号>           撤回还没被审批的上传
```

### 管理与审批

```
/ysmrelay pending                待审队列
/ysmrelay approve <编号>         批准
/ysmrelay reject <编号>          拒绝
/ysmrelay delete <模型> confirm  删除（不禁止再次上传）
/ysmrelay deleteblock <模型> confirm  删除并禁止再次上传
/ysmrelay block <模型>           只禁止再次上传
/ysmrelay unblock <名字或哈希>   解除禁止
/ysmrelay blocked [页码]         拉黑名单
```

### 授权与诊断

```
/ysmrelay status                 总览
/ysmrelay paths                  目录与实际文件数
/ysmrelay list [页码]            授权策略
/ysmrelay policy <模型> public|listed|except|clear
/ysmrelay grant <玩家> <模型>    允许使用（listed 加入，except 移出）
/ysmrelay revoke <玩家> <模型>   收回权限（listed 移出，except 加入）
/ysmrelay move <模型> auth|custom
/ysmrelay blockuploader add|remove|list
/ysmrelay whitelist add|remove|list
/ysmrelay refresh [玩家]
```

命令完整说明与权限要求见 [ADMIN.md](docs/ADMIN.md)。

## 配置

服务端配置在 `<存档>/serverconfig/ysm-relay-server.toml`，首次启动生成，改完重启生效。

### `[upload]`

| 键 | 默认值 | 说明 |
| --- | --- | --- |
| `allowPlayerUpload` | `true` | 允许普通玩家上传 |
| `maxModelBytes` | 64 MB | 单个模型上限，0 = 不限 |
| `maxBytesPerPlayer` | 1 GB | 单玩家累计配额，0 = 不限 |
| `maxTotalBytes` | 4 GB | 全服累计上限，0 = 不限 |
| `uploadPermissionLevel` | 0 | 上传所需等级（0 所有人 / 2 管理员 / 3 服主级） |
| `targetRoot` | `custom` | 上传落点：custom 公开，auth 需授权 |
| `chunkBytes` | 16384 | 分片大小（已接近协议上限） |
| `maxStagingBytes` | 768 MB | 暂存与待审总量上限 |
| `minFreeDiskBytes` | 2 GB | 磁盘剩余低于此值拒收 |
| `stagingTtlSeconds` | 600 | 未完成上传保留时长 |
| `maxUploadBytesPerSecond` | 2 MB/s | 上传限速，0 = 不限 |
| `maxConcurrentConversions` | 1 | 同时导入任务数，最大 2 |
| `rejectAllUploads` | `false` | 一键拒绝所有上传 |
| `allowAutoUpload` | `true` | 允许客户端自动上传 |

### `[review]`

| 键 | 默认值 | 说明 |
| --- | --- | --- |
| `uploadMode` | `review` | review / auto / full |
| `autoApproveMaxBytes` | 16 MB | auto / full 直接放行的阈值，0 = 不限 |
| `maxPendingCount` | 8 | 待审队列总容量 |
| `maxPendingPerPlayer` | 8 | 每人待审上限，0 = 不限 |
| `pendingTtlHours` | 72 | 待审保留小时数 |
| `autoSync` | `true` | 落盘后自动触发 YSM 重扫 |
| `autoSyncMinIntervalSeconds` | 15 | 重扫去抖间隔 |
| `autoUploadScanSeconds` | 0 | 客户端扫描：0 监听，>0 轮询秒数 |
| `listMaxEntries` | 200 | 单页上限。旧配置兼容，实际每页按窗口高度最多 15 条，搜索覆盖全部可见记录 |
| `uploadWhitelist` | 空 | 白名单 UUID：免审、免个人配额和上传等级门槛。全服总量、禁用及封禁仍生效 |
| `blockedUploaders` | 空 | 禁止上传的玩家 UUID |
| `approveGroup` | 空 | 审批组 UUID（2 级） |
| `manageGroup` | 空 | 管理组 UUID（2 级） |

### `[permissions]`

每一项配置「至少需要几级才能改」，默认全部为 3；键名与原配置项相同，值是 1–3。

### 客户端

`config/ysm-relay/client.properties`：

| 键 | 默认值 | 说明 |
| --- | --- | --- |
| `autoUploadFolder` | 空 | 自动上传监听的目录 |
| `manualUploadFolder` | 空 | 手动上传面板默认目录 |
| `skipDeleteConfirm` | `false` | 删除时跳过确认框 |

## 常见问题

- **点入口提示「功能不可用」**：服务端没装 relay。
- **上传成功但列表没有**：先在「我的待审」里找，再运行 `/ysmrelay paths` 确认上传根。
- **删除报文件被占用**：Windows 上 YSM 可能还握着句柄，重启服务端后再删。
- **删除后模型又回来了**。检查目录中是否有相同模型的其他源文件。拉黑只限制再次上传。
- **模型名是一串十六进制**：旧版本的行为，1.2.7 起已保留原始文件名。

## 文档

- [服主管理手册](docs/ADMIN.md)
- [玩家使用说明](docs/USER-GUIDE.md)
- [开发与构建](docs/DEVELOP.md)
- [YSM 3.0 接入点调研](docs/YSM-INTEGRATION.md)
