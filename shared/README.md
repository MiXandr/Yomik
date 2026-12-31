# Yomik 共享契约 v1

这个目录定义 **Android 与 Windows 共同遵守的语义、交换格式和演进规则**。它不是第三套运行时，也不要求两端共享 Kotlin/JNI、Rust 动态库或数据库文件。两端可以各用自己的语言、模型与存储结构；只有经过版本化的数据与传输契约需要一致。

本目录在当前 `0.0.3` 交付中提供规范文档和机器可读的 JSON Schema。Windows 的 `yomik-protocol`、`yomik-upscale`、`yomik-core` 已实现相应类型的可编译 Rust 版本；Android 侧本轮只完成安全的目录迁移与构建回归，**未把新的共享 Schema 接入 Android 代码，也未做跨设备联调**。

## 目录

| 文件 | 用途 |
| --- | --- |
| [book.schema.json](schemas/book.schema.json) | 书架、来源目录、书、章、扫描问题的语义快照。身份、相对路径与指纹不等于数据库外键导出。 |
| [reading.schema.json](schemas/reading.schema.json) | 带类型的位置、按设备保存的阅读进度、已完成会话、物化日统计。 |
| [image-enhancement.schema.json](schemas/image-enhancement.schema.json) | 图像原图/派生描述、模型与配方、稳定缓存键、设备能力和 `Hello`、`RequestPage`、`EnhancementUpdate` 等 v1 控制帧。 |

Schema 方言为 JSON Schema Draft 2020-12。JSON 字段按各 Schema 的定义使用 `snake_case`。时间用 Unix 秒（UTC 瞬时）；日统计的 `day` 是所属设备本地日历日 `YYYY-MM-DD`，不是 UTC 日界的另一种写法。

`examples/` 提供用于验证 Schema 的合成样例。其中模型 ID、摘要、原图摘要与密钥都是固定占位值，并非真实已安装模型或真实书籍的摘要；增强样例的 `cache_key` 是按下方 v1 规范对样例配方实际计算所得。

## 设计边界

### Android 不被破坏，也不被替换

- 原 Android 多模块 Gradle 工程完整迁入 `android/`，保留应用 ID `app.yomik`、版本 `0.0.3`、包与界面实现。迁移后执行过 debug 构建。
- Windows 使用独立的 Tauri 2 + React + Rust 工程。没有把 Windows 的 UUID、SQLite 表或 WebView UI 反向塞进 Android。
- 共享层只承载跨端稳定的语义：稳定 UUID 标识、显式位置类型、原图与派生图关系、能力协商、版本化控制消息。各端可把记录持久化到自己的表结构。

### 超分属于执行设备，不属于文件所在设备

原图来自书本源文件，是用户内容。增强图是从原图计算出的、可丢弃的派生缓存。端能力分开声明：

- `serves_originals`：能向另一端提供本机持有的原图字节。
- `executes_upscaling`：有可运行的推理引擎与合适算力。Windows 是候选执行端；规划中 Android 为 `false`，不要求手机推理。
- `accepts_enhanced_images`：能绘制增强变体并在原图已经可见后接受替换更新。

因此「从 Android 取文件」不意味着「Android 必须超分」；「执行超分」也不意味着「执行设备必须自己显示」。能力值由实现真实报告，不能把低算力设备标成执行端。

### 两种目标场景（规划）

1. **A · 同机本地增强。** Windows 从本机书架读到原图，先显示原图；Windows 的增强执行器按需生成派生图，缓存完成后只替换对应页。这是未来 Windows 阅读器与超分集成最直接的路径。当前版本还没有页面阅读器、提取原图字节的解码管线、推理器接入或模型安装 UI。
2. **B · Android 持有并显示，Windows 执行。** Android 保存原图，Windows 通过未来传输层取得原图字节。原图先回到 Android 屏幕；Windows 对同一稳定页身份执行增强，再把 `EnhancedAvailable` 指向的派生字节送回 Android 渐进替换。反过来 Android 也可只作为原图来源让 Windows 读取并增强显示。这要求以后真正实现发现/配对、认证、授权、可靠字节传输与取消；v1 的帧和类型是起点，不是「已经可用」的声明。

### 0.0.3 的实际实现范围

已实现、可编译并有测试的仅是**契约与纯领域逻辑**：数据类型、模型描述/能力声明、内存模型注册表、缓存键、显示变体选择、优先级排序、过期结果守卫、协议 JSON 序列化/反序列化。没有实现 Vulkan/ONNX/OpenVINO 推理、模型下载、网络 socket、mDNS、配对、加密传输、blob 传输、派生图磁盘缓存或设备间同步。Windows 应用「服务器」页只说明未配置，不发起网络请求，不显示假连接状态或假设备。Waifu2x 的环境调查是独立实验，不是产品推理集成。

## v1 兼容规则

1. 所有持久化交换文档带 `schema_version: 1`；所有控制帧是 `{ "protocol_version": 1, "message": { "type": "…", … } }`。版本是正整数常量，不是显示用字符串。
2. 同一主版本内，只允许增加**可选**字段、带默认值的语义或无破坏的枚举预留。读者必须忽略不认识的额外可选信息；当前 Schema 的样例对象是精确形状，测试向量必须按当前生成器输出校验。若旧实现无法安全忽略某项改动，则不能装作 v1 兼容。
3. 删除/重命名字段、改变单位/含义、把可选改为必需、让同一输入对应不同缓存语义等破坏性变化必须升主版本。不能只改版本不迁移。
4. JSON `null` 表示明确无值（如无作者、无 CFI、无缓存键）；未出现字段与 `null` 在读取时要区分。当前 Rust 类型不跳过 `None`，所以输出包含这些字段并以 `null` 表示，Schema 对应要求它们存在。新增的可选字段才可省略。
5. UUID 按规范字符串表示。ID 一经持久化不得因重命名、排序、重扫或复制派生缓存而重分配。文件指纹用于识别副本，不替代书 ID；内容的原图摘要与原图身份用于阻止过期派生覆盖，不替代页 ID。
6. SHA-256 在线格式及缓存身份中为小写 64 位十六进制；不截断，不用文件大小/修改时间假装内容摘要。扫描缓存允许用大小+mtime 决定跳过解析，但该记录不是共享内容身份。
7. 错误以稳定 `code` 和给人阅读的 `message` 表达；不能只解析本地化文本决定逻辑。时间戳与版本单调性在对应写入事务中维护。

### 身份与位置的约束

- **书/章**：书 ID、章节 ID 是 UUID。Windows 重扫同一书时，按章位置复用已有章的 UUID；阅读位置始终连同书/章 ID 解释。JSON 位置四种互斥形态：`paged { page_index, page_count }`、`text { char_offset }`、`cfi { locator }`、`percent { value }`；不把百分数当成唯一位置。
- **进度**：逻辑唯一键 `(book_id, device_id)`。首次保存分配 ID，后续更新同一条并增加 `version`、更新 `updated_at`。未注册的章节、非本章节或范围外百分数要被拒绝。字段为 `id / book_id / chapter_id / device_id / position / percent / updated_at / version`。
- **会话**：一次已提交完成记录有独立不变量：`id`、开始结束、`active_seconds`、翻页/完章计数、起止位置、`device_id`、`updated_at`、`version`。有效秒数不得超过实际经过秒数。不把空闲挂起时间直接变成阅读时长。当前 Windows 的阅读器 UI 尚未实现，因此正常产品路径还没有自动产生会话；数据库写入与仪表盘聚合已通过真实记录测试验证，默认空书架/零阅读不会伪造成有内容。
- **日统计**：`(device_id, day, library_kind)` 唯一，字段为 `id / duration_seconds / pages_turned / sessions_count / updated_at / version`。Windows 在 `record_reading_session` 的同一 SQLite 事务里写完成会话并对相应日统计累加，不靠 UI 临时累加。迁移到新位置保留数据；设备间合并、跨端同步和冲突解决不属于 v1 已实现范围。
- **书架**：`comic` 与 `novel` 隔离；Windows 默认便携位置是应用根下 `Comic`、`Novel`。便携目录在启动时按当前应用根 rebase；外部目录保留原绝对路径，缺失时显示失效并等待用户重新定位，不猜测新位置。交换快照携带设备路径仅是记录，另一设备不得据此自动访问或假设存在同一源文件。

## 超分与渐进式显示契约

### 记录和描述

- **页面身份 `PageRef`**：`book_id + chapter_id + page_id` 三个 UUID。`page_id` 是持久化的逻辑页 ID，不是临时算出的页号。v0.0.3 的 Rust 已有 `PageRef` 值类型及守卫逻辑；Windows 首页仅将漫画/归档识别到书和章节，尚未生成真实阅读页表或读取每页原图字节。
- **原图描述**：`page`、`variant: original`、`original_digest`、`mime_type`、`width`、`height`、`byte_length`、`content_digest`；原图的 recipe/cache_key 为 null，两个摘要相同。
- **派生图描述**：`variant: enhanced`，`original_digest` 指向来源原图，`content_digest` 是增强后编码字节的摘要，`byte_length`/尺寸描述派生结果，`recipe` 与 `cache_key` 非空。派生图不修改源文件。
- **配方 `EnhancementRecipe`**：`model_id`、`model_version`、`model_digest`（模型产物 SHA-256）、`engine`、`scale`、`params`。`params` 是有序字符串键值映射，同一语义必须规范序列化。`engine`、实际模型版本/摘要、倍率或参数变了，就可能得到不同像素，必须生成不同键。模型注册表只是内存管理边界；标准/增强产品版共享接口，不宣称已捆绑任何推理模型。

### 缓存键 v1（必须按字节一致）

实现先取原图摘要和长度，再用同一规范结构序列化配方。Rust 的 `Identity` 字段顺序是：

```json
{
  "version": "yomik-upscale-cache/v1",
  "original_digest": "<64 位小写 sha256>",
  "original_byte_length": 12345,
  "recipe": {
    "model_id": "<uuid>",
    "model_version": "<string>",
    "model_digest": "<64 位小写 sha256>",
    "engine": "<string>",
    "scale": 2,
    "params": { "denoise": "-1", "tile_size": "128" }
  }
}
```

对这个无额外空白的 UTF-8 JSON 计算 SHA-256，键为小写十六进制字符串。`params` 按其键字典序输出（Rust `BTreeMap` / 自定义实现的等价 canonical 形式）。不要把浮点、未排序对象、绝对模型路径或本机设备名加入配方。缓存只存派生字节，按 `CacheKey` 不可变寻址；驱逐/损坏从不影响原图。0.0.3 的测试验证了键的确定性和配方/原图变化敏感性，但没有落盘缓存。

### 渐进顺序与替换守卫

1. **原图先行。** 页面可显示的原图字节一到就显示，不等待模型加载、推理或增强字节。若原图暂时不可用，可以显示加载状态，但不能用旧页、随机占位图冒充当前页原图。
2. **调度优先级。** `Current`（当前可见页）→ `Upcoming(1), Upcoming(2), …`（紧随其后由近到远，去重）→ `Background`（独立的后台尾巴）。只有需求明确开启时才做后台增强，不以打开一本书为由整本入队。取消后不再交付结果。
3. **状态反馈。** `RequestPage` 带 `request_id/page/want_enhanced/recipe/max_width`；执行端用 `EnhancementUpdate` 报告 `queued/processing/completed/unavailable`，可带 `cache_key/detail`，不携带图像字节。控制帧永远不是二进制像素容器。
4. **增强字节交付。** 只有 `EnhancedAvailable` 的 `ImageDescriptor.variant == enhanced` 才可能替换；`BlobTransfer` 含 `transfer_id/total_bytes/chunk_size/content_digest/binding`。接收方必须核实完整载荷长度与 SHA-256，并核实图像描述对应的页身份、原图摘要、配方与键。失败/取消/不可用继续显示原图。
5. **替换三条件。** `decide_delivery` 在增强完成时检查：`image.page == 当前活动原图页`、`image.original_digest == 当前原图 content_digest`、`image.cache_key == recipe.cache_key(当前原图)`。任一不符返回 `KeepOriginal`（不同页、原图已变、缓存键不符），不得覆盖当前显示；该结果可只留在自己的缓存槽。页切换与同一页源被编辑后重新打开都会推进 `ActivePage.generation`，但同一页/同一原图摘要/同一键的幂等完成仍可替换。
6. **能力与失败降级。** 模型在其声明的输入/输出、倍率、后端、设备和显存约束内运行。设备不足、模型不匹配、解码/推理失败报告不可用，保留原图。v0.0.3 没有真实推理，因此当前 Windows 没有「增强成功」的产品路径。

上述状态和守卫已在 `windows/crates/yomik-upscale`、`windows/crates/yomik-protocol` 的单元测试中验证为领域逻辑；未验证为真实跨设备网络行为。

## 与 Windows 实现及数据库的关系

- 共享 Schema 是领域交换格式；Windows 的 SQLite 表可包含额外本地列（如位置绝对路径、`last_error`、扫描大小/mtime 缓存等），不能把本地物理表直接当作契约。
- `windows/crates/yomik-core` 的模型类型、`windows/crates/yomik-upscale` 的配方/描述、`windows/crates/yomik-protocol` 的控制帧是当前可执行的 Rust 对照。线格式只由协议 crate 定义；Schema 是给其他端/语言实现的对照规范。
- 两端独立实现时必须用同一组向量核对：UUID 与整数不被 JSON 浮点化；缺失/空值形状一致；同一配方键一致；非法位置/损坏格式被拒绝；边界与取消不产生虚假统计/假成功。本轮没有 Android 新协议实现，也没有声称 Schema 已驱动任何 Android 代码生成。
- 兼容是逐版本的。以后若新增字段或变更优先级/缓存算法，必须同步更新本文、Schema、Rust 类型与跨语言向量，再声明新版本。不得用本文件的历史意图覆盖当前代码事实。

## 当前验证口径

- `shared/schemas/*.json` 的 JSON 语法可解析；Rust 协议测试覆盖封装版本、控制帧类型、原图/增强变体区分、JSON 不嵌入二进制像素、`queued` 往返；超分测试覆盖配方键稳定性与变化敏感、策略排序去重、陈旧页/原图/键回退及确证可替换。
- Schema 不是自动生成的 Rust 导出物，也未在本版本完成对所有 Rust 输出与独立 Android 实现的互操作一致性测试。实际可用边界见根目录交付报告与 Windows 工程说明。
