# 跨平台内核：架构与迁移

> 2026-10-31 立项（S12）。分支 `kernel-unify`，工作目录 `~/code/condense-kernel`。
>
> 一句话：**内核只有一份（Rust），平台只写封装，前端各写各的。**
> 现在的手机端有一份 5761 行的 Kotlin 内核，与 Rust 的 12565 行一一对应地重复，
> 这是本轮要消掉的东西。

---

## 一、为什么要拆

| 逻辑 | Rust（PC） | Kotlin（手机） | 结果 |
|---|---|---|---|
| md 解析 | `node_file.rs` 1306 | `NodeFile.kt` 743 | 两套解析器 |
| 写回 | `writeback.rs` 1668 | `NodeWrite.kt` 780 | 两套写盘规则 |
| 提取 | `extract.rs` 1077 | `Extractor.kt` 348 | 两套提示词与判据 |
| 三方合并 | `sync_merge.rs` 256 | `ThreeWayMerge.kt` 317 | 两套合并算法 |
| 复习调度 | `writeback` 内 | `SrsSchedule.kt` | 两套间隔重复 |

不是「多一点重复」，是**同一件事有两个事实源**：每改一处都要记得改两遍，忘一次就分叉，
而分叉的表现是「同一批材料，电脑切出来的图和手机切出来的不一样」——最难查的那种 bug。

已经在付的账：
- 提取提示词写了两份，注释只能写「改动要两边一起改」；
- 三方合并两份实现，S7-E 专门立了「一份算法，两份实现，第一优先是口径一致」；
- 真机 mtime 契约那次，两边各修一遍。

---

## 二、分层与依赖方向（唯一硬约束）

```
       前端（各自独立）                平台封装                  内核（唯一）
┌──────────────────────┐      ┌────────────────────┐      ┌────────────────────┐
│ web-ui   (React)     │─────▶│ desktop/  CLI+HTTP │─────▶│                    │
├──────────────────────┤      ├────────────────────┤      │      core/         │
│ android  (Compose)   │─────▶│ android/  JNI .so  │─────▶│  平台无关，零前端概念 │
└──────────────────────┘      └────────────────────┘      └────────────────────┘
```

**依赖单向：前端 → 封装 → 内核。** 反向依赖一次都不许有。

内核的自我约束（可直接用 grep 检查，进 CI）：

| 规则 | 检查 |
|---|---|
| 不读环境变量 | `core/src` 里不许出现 `std::env::var` |
| 不碰网络监听 | 不许出现 `TcpListener` / `std::net` |
| 不认识前端 | 不许出现 `jni`、`axum`、`kotlin`、`html` |
| 不写死路径 | 所有目录都是参数传进来，不许 `data/` 字面量 |

封装的自我约束：

| 规则 | 检查 |
|---|---|
| 只调内核公开 API | `desktop/` 不许 `include!` 或复制内核实现 |
| 平台概念只到这里为止 | 环境变量、端口、Android Context 全部停在封装层 |

---

## 三、模块归属

| 模块 | 归属 | 理由 |
|---|---|---|
| `node_file` `yaml_mini` `json_mini` `fsutil` | **core** | md 格式与原子写是事实源，两端必须逐字节一致 |
| `writeback` `merge` `sync_merge` `edge_types` | **core** | 写盘与合并规则，两端必须同口径 |
| `extract` `dialogue` `compare` `goals` | **core** | 提示词与判据；模型调用参数（endpoint/key/model）改为**注入** |
| `repos` `data_mgmt` `obslog` | **core** | 仓库约定与日志落盘，平台无关 |
| `server` | **desktop** | HTTP 是桌面端的一种前端形态 |
| `main` | **desktop** | CLI |
| — | **android** | JNI 桥 + 少量平台封装（路径、Context） |
| `NodeFile.kt` `NodeWrite.kt` `Extractor.kt` `ThreeWayMerge.kt` `SrsSchedule.kt` | **删除**（S15 之后） | 被 core 取代 |

`core` 现在不再包含 `server`（本轮已迁出）。桌面端仍是一个可执行文件，命令与参数一个不变。

---

## 四、FFI 边界（android 封装的设计）

### 形状：JNI + JSON 字符串，不用 UniFFI

| 方案 | 优点 | 代价 |
|---|---|---|
| **UniFFI** | 类型安全、自动生成 Kotlin、天然支持 callback/async | 多一层构建依赖与生成代码；升级要跟着改；调试时栈里多一层看不懂的东西 |
| **手写 JNI + JSON**（选它） | 零额外依赖；边界上只有可打印的字符串，出问题能直接 `adb logcat` 看到内容 | Kotlin 侧要自己解析（项目已有 `kotlinx.serialization`） |

选后者的理由与项目一贯路线一致（MiniMd、YamlMini、json_mini 都是手写的）：
**边界上的东西必须可读**。跨语言只有字符串，就没有「结构体布局/ABI 版本」这类隐形契约。

### 接口清单（第一版只做这些）

```text
coreSnapshot(nodesDir)            -> JSON   {nodes:[...], errors:[...], ms:{scan,parse}}
coreApprove(nodesDir, title)      -> JSON   {ok, message}
coreReplace(nodesDir, title, fid, text) -> JSON
coreRename(nodesDir, old, new)    -> JSON
coreEdge(nodesDir, title, op, argJson)  -> JSON
coreReview(nodesDir, title, fid, rating) -> JSON
coreMergeConflicts(nodesDir, planJson)   -> JSON
coreGoals(path)                   -> JSON
coreExtractStart(rawDir, nodesDir, cfgJson, onlyFile?) -> JSON {jobId}
coreExtractPoll(jobId)            -> JSON {running, done, total, failed:[...]}
coreVersion()                     -> String
```

### 三条边界纪律

1. **进度用拉模式，不用回调**。JNI 从 Rust 线程回调 Kotlin 要 `AttachCurrentThread`，
   出错极难查。改成 `start` 拿 jobId、`poll` 查状态——和现有桌面端
   `POST /api/extract/run` + `GET /api/extract/status` 完全同构，一套心智模型两种前端。
2. **错误是结构化的**：`{ok:false, kind:"io|citation|parse|model", message:"人话"}`。
   内核不决定「显示成红色还是弹窗」，只决定「这是哪一类错」。
3. **线程**：所有 JNI 调用都从 Kotlin 的后台协程进（`Dispatchers.IO`），
   内核不假设调用线程，也不自己起 UI 线程概念。

---

## 五、迁移顺序（每步可独立回滚）

| 步 | 做什么 | 判据 | 回滚 |
|---|---|---|---|
| **S12-0** | 建分支 + worktree + 本文档 | 文档过一遍，方向认可 | 删分支 |
| **S12-1** ✅ | 拆 Cargo workspace：`core/` + `desktop/`，行为零变化 | `cargo test --workspace` 全绿（172 条） | 一个 commit `git revert` |
| **S12-2** ✅ | 内核去环境依赖：端点改封装层注入、去掉 `std::env::var`；规则变成 5 条会红的测试（`core/tests/architecture.rs`） | `cargo test --workspace` 177 passed | 同上 |
| **S12-3a** ✅ | **边界**：宿主 `.dylib` + 真 JVM 加载（不需要 NDK）。`platform/android/probe/run.sh` | 5 fixture 逐字节一致；非法输入返回 `ERR:`；崩溃被拦 | 删 `platform/android/` |
| **S12-3b** ✅ | **装机**：NDK 30.0.16248370 + `cargo-ndk` 产 `arm64-v8a`(957K)/`x86_64`(902K)，App 里 `System.loadLibrary` 调通 | 手感页显示「内核：condense-core 0.1.0（Rust）」；APK 12.7→14MB（+1.3MB） | 丢弃产物（`.so` 不入库） |
| **S12-3c** ✅ | **对账**：真实 537 节点 `read → write` 逐字节 | 536/537 一致 + 1 处已知行尾空白（见 §八） | 同上 |
| **S12-4a** ✅ | 整库快照 `coreSnapshot` + Kotlin `CoreSnapshot` + 手感页「内核对账」 | 同设备对比：内核 1383ms / 现有 1602ms，**545 节点 / 1556 陈述 / 649 边三项一致** | 删卡片即可 |
| **S12-4b** ✅ | 补齐冲突副本 / 重复 title / 元数据计数 / 文件列表；同步基线改为读盘；**默认引擎切到 rust** | 545/1556/649 与 Kotlin 完全一致；冲突卡、目标、复习、基线均正常 | 手感页一键切回 kotlin |
| **S12-5** ✅ | 写路径：认可 / 替换 / 评分 / 埋卡 / 改名 / 增删改边，全部经 `op()` 走内核 | 宿主探针 OPS PASS 5/5 + 真机写盘验证（评分、认可） | 同上开关回退 |
| **S12-5** | 逐模块切换：`node_file` → `writeback` → `merge` → `srs` → `extract`；每切一个就删掉对应 Kotlin 实现 | 每切一个，单测 + 真机全过 | 每个模块一个 commit |
| **S12-6** | 收尾：删净 Kotlin 内核；CI 加 grep 守卫；文档改成「一份内核」 | 手机端非 UI 代码 < 1000 行 | 依 S12-5 各 commit |

**S12-3 是门槛**：探针不过（编不出 `.so`、体积或启动开销不可接受），就停在 S12-2，
退回到「双份 + 对账」，不要硬上。

---

## 六、探针判据（S12-3 具体怎么算过）

1. `cargo ndk -t arm64-v8a -t x86_64 -o android/app/src/main/jniLibs build --release -p condense-android`
   产出两个 `.so`；
2. Kotlin 侧 `System.loadLibrary("condense")` 后，调用 `coreNodeFileRoundtrip(md)` 返回同样的 md；
3. 用 `tests/fixtures/*.md` 5 个文件跑：Rust 侧 `read → write` 与 Kotlin 现有实现**逐字节**相同；
4. 冷启：`coreSnapshot` 537 节点 ≤ 400ms（Kotlin 现在 217ms 解析 + 49ms 扫描，留一倍余量）；
5. APK 体积增量 < 4MB。

任何一条不过，记下数字再决定。

> **测试纪律（2026-10-31 用户明确要求）**：安卓侧验证一律**先用模拟器**（`emulator-5554`，
> AVD `condense36`），真机不一定时刻在。探针因此也分两段：先验「边界通不通」（宿主 cdylib +
> JVM 直接加载 `.dylib`，不需要 NDK），再验「交叉编译与装机」（模拟器）。

---

## 七、风险与不做什么

| 风险 | 应对 |
|---|---|
| 交叉编译链在 AGP 里不好接 | 先出 `.so` 再谈 Gradle 集成；用 `jniLibs` 目录 + 手动 `build.rs` 兜底 |
| Rust panic 跨 JNI = 进程直接死 | 所有对外函数包 `catch_unwind`，panic 转成 `{ok:false,kind:"panic"}` |
| 手机端调试变难（断点进不到 Rust） | 日志与错误都从 JSON 边界出；关键路径保留 Kotlin 侧「同一操作的期望值」对账 |
| 一次切太多，出问题定位不清 | S12-5 一个模块一个 commit，出问题只回滚那一个 |

**明确不做**：
- 不把 Compose UI 迁成 KMP（UI 就是平台专用的，这是本架构的前提）；
- 不做 iOS（没有需求；但 core 天然可用，真要时只需再写一个封装）；
- 不在这一轮动 `desktop/` 的行为（命令、接口、端口全不变）。


---

## 八、已发现的分歧（对账的产出）

| 分歧 | 表现 | 处理 |
|---|---|---|
| 脚注行尾空白 | `XREAL NRSDK 的 Access RGB Camera 示例场景组.md` 的 `[^e-1]` 行末尾有一个空格；Rust 解析时 trim 掉，Kotlin 保留 → 写回差 1 字节 | 未裁决。选项：(a) 内核改成保留（字节诚实，但动解析规则）；(b) 接受规范化并在写回时留痕。测试把上限卡在 1，变多即报 |

这一类分歧是**迁移的收益本身**：不拆内核，它永远不会被发现，只会在某次「手机写完电脑读」时
表现为一个看不懂的 diff。

---

## 九、性能预算（实测，不是估计）

测量环境：Mac（x86_64 JVM + `libcondense_android.dylib` release 构建），
`platform/android/probe/Bench.java` 可重跑。**手机上的绝对值会有差异（大概 2~3 倍），
结论看相对关系**。

| 项 | 实测 | 说明 |
|---|---|---|
| 空 JNI 调用 | **0.47 µs/次** | 边界本身的固定开销，可以忽略 |
| 字符串往返（1KB，纯拷贝 echo） | **8.8 µs/次**（8.8 µs/KB） | UTF-16 ↔ UTF-8 转换 + 拷贝 |
| 读 + 写（1KB md，含解析） | 63.8 µs/次 | 其中 86% 是解析与序列化，**只有 14% 是边界** |
| 537 节点全量 read + parse + write | 250 ms | 含 537 次文件读；host |
| 等效边界成本（537 × 2KB） | **9~10 ms** | 占全量的 4% 左右 |

### 结论

1. **边界不是瓶颈**。一次整库快照的跨语言成本在 10ms 量级，而现状 Kotlin 端解析 537 节点
   在真机上是 217ms、模拟器 1.9s。换个语言跑同一件事，瓶颈仍在「解析 + IO」。
2. **迁移的收益是一份实现，不是性能**。别用它当性能借口；也别指望它提速。
3. 真正要防的是**设计错误**，三种都会把 10ms 变成 100ms：
   - 把「按节点调用」当接口（537 次 JNI 调用 + 537 次 JSON 编解码）；
   - 在边界上来回传 md 文本（Rust 解析 → 文本 → Kotlin 再解析），等于解析两遍；
   - 大对象整份复制多次（快照 → JSON → 再转 Map → 再分组）。
4. 因此接口按「一次整库」设计：`coreSnapshot(nodesDir) -> 一份 JSON`，
   Kotlin 拿到后**只做一次** `kotlinx.serialization` 解析，之后不再碰 md。

### 内存与体积

| 项 | 增量 | 备注 |
|---|---|---|
| APK | +1.3 MB（两个 ABI 共 1.86MB，压缩后 1.3MB） | 可按 ABI 分包降到 +0.95MB |
| 峰值内存 | 快照 JSON 约 1.5~2 MB + Kotlin 解析出的对象 | 与现在 Kotlin 直接扫 md 得到的对象量级相同，多的是一份字符串 |
| 冷启 | `.so` 加载一次性，毫秒级 | 不计入首屏 |


### S12-4 的实测（同一台模拟器，同一批 545 个节点）

| 路径 | 节点 | 陈述 | 边 | 耗时 |
|---|---|---|---|---|
| Rust 内核（一次整库 JSON） | 545 | 1556 | 649 | **1383 ms** |
| 现有 Kotlin（scan + parse） | 545 | 1556 | 649 | 1602 ms |

三项计数完全一致——这是「两个实现等价」的第一个硬证据。
耗时差 14%，与「换语言」关系不大，与「一次整库 vs 两次遍历」关系更大：
Kotlin 路径先 scan 再 parse（两趟），内核一趟读完顺手序列化。

**为什么不直接切**：`KnowledgeSnapshot` 还要冲突副本、重复 title、原文缓存（同步基线用），
内核快照暂时不产。切过去等于把「冲突卡不显示」「同步基线失效」悄悄埋起来。
顺序是：先补字段 → 再开关切换（S12-4b）。

### S12-6 复测：对账工具会骗人（2026-10-31，560 节点）

S12-4 那个「快 14%」要打折看。复测时用同一台模拟器、同一批 560 个节点，
先跑对账卡片，再跑**真实路径**（冷启动 → 读库 → 看数据页底部那一行），两者差了一个数量级：

| 测法 | 内核 | Kotlin | 差值 |
|---|---|---|---|
| 对账卡片（S12-4 的方式） | 1109 ms | 1976 ms | 内核「快 43%」 |
| 对账卡片（交换线程后） | 1950 ms | 1140 ms | 内核「慢 71%」 |
| **真实路径（冷启动，n=3）** | **2899 / 2968 ms** | **3085 / 2919 ms** | **持平（<5%）** |

同样的代码，换个测法能得出「快 43%」和「慢 71%」两个相反结论。两次都是错的，
原因有两个，**都不在被测对象身上**：

1. **线程优先级**。对账卡片里第一次调用写在 `scope.launch` 里，跑在 Main 上；
   而用户真实读库在 `Dispatchers.Default` 上。安卓 UI 线程是
   `THREAD_PRIORITY_DISPLAY`（-4），模拟器上被抬快 40%~60%。
   把 Main 的数字跟 Default 的数字并排，等于两个赛道各测各的。
2. **缓存状态**。先跑的那一次把 560 个文件读进 OS 缓存，后跑的天然更快——
   但后跑的那次又会撞上先跑留下的堆占用（560 个节点对象 + 一份 2MB JSON）触发 GC，
   凭空多出几百毫秒。两个效应方向相反，谁盖过谁取决于当时的内存状况。

**现在的做法**：对账卡片改成两条路径都在 `Dispatchers.Default` 上测、各自 `System.gc()`
之后开跑，并且把「走的是内核还是 Kotlin」直接印在结果里（`scanMs == 0` 即内核）——
否则两条路都走内核也会显示一组好看的对比数字，什么都证明不了。

**结论（要改口径）**：

- 读整库**持平**，不要拿内核当性能卖点。S12-4 说的「快 14%」和复测里的「快 43%」
  都是测量假象，只有「三项计数完全一致」这个结论仍然成立且重要。
- 迁移的收益始终是**一份实现**，不是速度。
- 客户端唯一可感知的代价是 APK +1.3MB（两个 ABI 共 1.86MB）；写操作按边界开销推算
  可忽略（单次 64µs，相对文件 IO 是零头），但这条**没有实测**，只做过宿主探针。


---

## 十、S12-5 的落地形状

### 一个入口，多个 op

```text
coreOp(dir, "approve",  {title})
coreOp(dir, "replace",  {title, noteId, text})
coreOp(dir, "review",   {title, itemId, itemKind, rating})
coreOp(dir, "snooze",   {title})
coreOp(dir, "rename",   {title, newTitle})
coreOp(dir, "edge_add"|"edge_edit"|"edge_remove", {…})
```

不是「每个 op 一个 JNI 方法」：加操作只改一个 match 分支，Kotlin 侧一个 `runCatching` 就够，
符号表不会越堆越长。参数走 JSON——参数本来就是数据，不是签名。

### 回落规则（写路径的安全边界）

**内核没回 `ok` 就当它没写过。** `writeback` 是「读-改-写」，出错发生在写之前，
所以回落 Kotlin 重做一次是安全的，不会写两遍。这条规则让「迁移期两条路径并存」不至于
变成「一次操作写两次」。

### 现状（用户能触发的操作，S12-6 之后）

| 操作 | 走哪 | Kotlin 还有实现吗 |
|---|---|---|
| 读整库 | 内核 `coreSnapshot` | **没有** |
| 认可 / 替换陈述 / 评分 / 埋卡 / 改名 / 增删改边 | 内核 `op()` | **没有** |
| 导入节点文件 | 内核 `import_node` | **没有** |
| 导入材料 / 列材料 / 归档材料 | 内核 `material_*` | **没有** |
| 提取（提示词与落盘） | 内核 `extract_*` | **没有** |
| 冲突合并（逐份处理） | 内核 `conflict_*` | **没有** |
| 原子写 / 备份 / 恢复备份 | Kotlin `FsUtil` | 是，但**这不是内核对等物**：内核不做 fsync 与备份策略 |

**零回落是刻意的（用户 2026-10-31 明确要求）**：宁可功能不可用，也要让「同一件事两份实现」
从仓库里消失。理由不是代码行数，是**两份就会分叉**——分叉之后没人说得清哪份算对，
而排错时你会同时怀疑两个地方。

代价与配套：
- 内核加载失败 = 功能直接不可用。所以界面上必须显示原因
  （`Materials.unavailableReason`、数据页的 `LoadError`），不能静默返回空列表——
  白屏和「库里真没有节点」长得一模一样，处置完全不同。
- 删掉的 Kotlin：`NodeFile`（md 解析 743 行）、`YamlMini`（301）、`NodeImport`（79）、
  `NodeWrite`（780，只留纯文件系统能力改名 `FsUtil`）。
- 手机端非 UI 代码 5951 → **4282 行**。

### 验证

- 宿主探针：`OpsProbe` OPS PASS 5/5、`ReplaceProbe` REPLACE PASS、`WriteProbe` WRITE PASS；
- 模拟器：认可（候选→正式）、评分（写入 `srs_stmt` 且只动一条）、冷启动 545 节点；
- 两侧测试：Rust 14 个套件全绿（**186 条**），Android 167 条全绿 / 2 skipped。

---

## 十一、S12-6 的落地形状（把最后三块搬进内核）

S12-6 原本一行话：「删净 Kotlin 内核」。实际动手时发现还剩三块在 Kotlin 手里，
每一块都有各自的坑，所以拆成三笔，每笔单独可回滚。

### 三块与它们的判据

| 块 | 为什么不能只搬算法 | 落地 |
|---|---|---|
| **提取** | 提示词与解析是一对判据：分两处拼就会出现「手机拼一半、内核拼一半」，粒度标准立刻分叉 | `extract_prompt`（拼提示词）+ `extract_apply`（解析落盘），HTTP 留在手机（代理/证书/自填端点只有 App 知道）。Kotlin 的 `Extractor` 整个删掉 |
| **冲突合并** | 算法能搬，但**类型搬不走**——界面要按 `MergeConflict.id()` 记住「这一处选对方」 | 算法在 `core/src/merge.rs` / `sync_merge.rs`，Kotlin 只剩 `MergeTypes.kt` 三个类型。`ThreeWayMerge.kt` 与它的两份测试一起删 |
| **材料** | 麻烦不在读写，在**「提取过没有」的判据有两套** | 三口进内核，`extracted` 只由提取缓存判定。标记文件 `raw/.extracted/` 直接删，不做迁移 |

### 判据单点化：为什么拒绝写兼容层

改之前的状态是：

```text
手机：raw/.extracted/<名> 存在  → 已提取
电脑：out/<名>.json 有 content  → 已提取
```

后果不是「显示不一致」这么轻：手机说提过、电脑又提一遍，而 `apply_extraction` 是
**材料级幂等**的——第二次写不进去任何节点，只白花一次模型调用。用户看到的是
「提取了但没反应」，查不出来。

最省事的做法是写个兼容层（缓存没有就看标记文件）。**没做**，理由：

- 两套判据合起来仍然是「两套」。今天为了省一次重提取写进去，半年后没人记得哪套优先。
- 代价是可算的：手机端此前**从未写过提取缓存**，所以升级后所有材料显示「未提取」一次。
  重提取不产生重复节点（幂等），代价只是一次模型调用。
- 缓存放在 `<库根>/out` 而不是 App 私有目录：它要跟着库被同步走，换设备才不用重花钱。

### 冲突合并：先写成功，再动副本

`conflict_apply` 内部的顺序是刻意的：

1. 写回主文件（原子写 + 写前备份）；
2. 成功之后才把副本移进 `backup/`。

反过来（先移副本再写）会出现：写主文件失败，副本已经被藏起来，用户连手工合的机会都没有。

`conflict_apply` 还会把写下去的节点**一并回传**（`written` 字段）。界面不能自己再读一遍文件
去渲染结果——那是第二套读法，读到的可能已经是下一次同步写过的内容。

### 零回落之后 Kotlin 还剩什么（2026-10-31）

`NodeFile` / `NodeWrite` / `NodeImport` / `YamlMini` 已经**删掉**，不是留着当保险丝。
现在 `data/` 下剩下的（4282 行非 UI，含 MainActivity）里**没有一份是内核的对等实现**：

| 文件 | 行 | 它是什么 |
|---|---|---|
| `CoreOps` | 432 | 门面：把一次操作翻译成 `op(dir, name, argsJson)`。没有业务规则 |
| `FsUtil` | 242 | 原子写（临时文件 + fsync + rename）、备份、恢复。内核**不做**这些 |
| `Model` | 230 | 类型定义，`@Serializable`，与内核 JSON 逐字对应 |
| `LibraryRoot` | 214 | 目录策略：公共目录 / 私有目录 / 多库切换 |
| `Sync` + `SyncBaseline` | 365 | 同步基线与指纹，手机端特有 |
| `KnowledgeStore` | 225 | 读库入口 + goals.json |
| `BrainLayout` | 474 | 脑图布局计算（纯 UI 几何） |

判据改成两条，都不是行数：
1. **一件事只有一份实现**——`guardKernelOnly` 守着，搬走的东西不许在 Kotlin 里长回来；
2. **删完之后功能不可用时，界面必须说清原因**——不能静默返回空列表。

---

## 十二、会话存档也进了内核（S13，2026-10-31）

### 起因：手机端的对话重启即丢

Web 端 2026-10 就做了 `sessions/<id>.json`（D27e），手机端 `ChatStore` 一直是内存
`HashMap`。费曼教练的价值在「昨天我讲到哪、他追问了什么」，丢了等于每次重新开始。

### 为什么放 core，而不是手机端自己写一份

三条，第三条最关键：

1. 格式已经在 Web 端定死（`{"id","node","created","updated","msgs":[…]}`），
   手机另写一份 = 又出现「同一件事两份实现」——S12-6 刚清掉的那种。
2. 纯文件读写，天然属于 core（与 `node_file` / `writeback` / `merge` 同类），
   不违反「core 不认识平台」。
3. **会话目录跟着知识库走**（`repos/<name>/sessions/`）。手机聊的电脑上能看见，
   反之亦然——这是「双端共用一个内核」的实际收益，两份实现做不到。

### 接口与三道闸

```rust
pub fn dir(root: &Path) -> PathBuf            // <库根>/sessions（nodes/ 的同级）
pub fn save(root, id, node, msgs_json: &str)  // 全量覆盖写；msgs 由前端序列化好送来
pub fn load(root, id) -> Result<String, String>  // 返回原文，core 不认识 msgs 的形状
pub fn list(root, node: Option<&str>) -> Vec<SessionMeta>
```

- **id 白名单**（只字母数字、≤32）：id 会拼进文件名，允许 `.` 或 `/` 就能路径穿越。
- **落盘前 parse 自校验**：手拼 JSON 写坏了丢的不是一条记录，是整段对话。
  Web 端在 `goals.json` 上栽过一次。
- **`created` 覆盖写时保留**：否则「这个会话从哪天开始」会一直往后漂。

### 手机端的会话 id 由 title 稳定派生

`"n" + title.hashCode().toUInt().toString(16)`。同一个节点永远同一个会话——
手机要的是「接着上次聊」，不是「管理很多会话」（那是 Web 端的管理场景，手机不做）。
`String.hashCode()` 由 Java 规范固定，跨进程跨版本稳定；hex 只产出 `0-9a-f`，
天然符合 id 白名单。

### 踩到的三个坑（都表现为「看起来没生效」）

1. **会话目录算错一级**：op 收到的是 `nodesDir`，会话目录是它的**兄弟**。第一次直接
   传给 core，于是永远去 `nodes/sessions` 找——文件一直都在，只是读不到。
2. **普通 `ArrayList` 改了不会让 Compose 重组**：`session_load` 成功、数据也填进列表，
   界面还是空状态。日志全对、界面不动，这类最难查。加一个自增 `tick` 触发重组。
3. **读失败不能标记成「已加载」**：第一次读失败（内核还没就绪）之后 `loaded` 集合
   一直记着，后面再也读不到。失败时把标记去掉。
