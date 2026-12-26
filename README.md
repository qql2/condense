# 凝结 · Condense

**你投入的东西，变成你记住的东西。**

AI 把原材料编译成一张能学、能查、能改的知识图谱。你浏览它——看不懂就跟它聊，
用**自己的话**讲一遍。讲出来的就是你自己的了：它替换掉 AI 那段，AI 原来写的进构建历史。

> 现状：**维护模式**——不再新增功能，仅修复问题。

---

## 和你现有的笔记工具有什么不同

| | Obsidian 双链 | 凝结 |
|---|---|---|
| 连接 | 「这两块文字有关」，无类型无方向 | 封闭枚举的类型 + 人说得出的人话说明 |
| 谁写的 | 你自己 | AI 起草，你认可或改写 |
| 能不能核对 | 不涉及 | **每句话都能点开看：谁说的、依据哪份材料哪一行** |

**核心的一条**：AI 可以有自己的推断和补充，但每一句都标出来源。
**说错可以，但不能说得像真的。**

---

## 仓库结构

| 目录 | 是什么 |
|---|---|
| `core/` | 平台无关的 Rust 内核：md 节点格式、写回、提取、合并、调度。不读环境变量、不起 HTTP、不认识 Kotlin |
| `desktop/` | CLI + HTTP 服务（`extract` / `export` / `approve` / `speak` / `serve` / `merge`） |
| `platform/android/` | 内核的 JNI 封装（`libcondense_android.so`） |
| `android/` | 安卓原生客户端（Kotlin + Jetpack Compose） |
| `web-ui/` | Web 前端（React + Vite） |
| `prototype/` | 可点击的交互原型 |
| `docs/` | 设计文档 |
| `scripts/` | 模型探针、mock LLM 等实验脚本 |

依赖方向是单向的：`desktop` / `platform/android` → `core`。

---

## 文档

| 文件 | 内容 |
|---|---|
| [`docs/core-design.md`](docs/core-design.md) | **核心设计**：核心价值与核心设计 |
| [`docs/data-architecture.md`](docs/data-architecture.md) | 数据组成结构：真相源、派生数据 |
| [`docs/agent-design.md`](docs/agent-design.md) | Agent 设计（工具、提案、对话链路） |
| [`docs/android-plan.md`](docs/android-plan.md) | 安卓原生客户端技术方案 |
| [`docs/kernel-architecture.md`](docs/kernel-architecture.md) | 跨平台内核：架构与迁移 |
| [`docs/model-config.md`](docs/model-config.md) | 模型接入配置 |
| [`docs/context-panel-design.md`](docs/context-panel-design.md) | 上下文面板设计 |
| [`docs/granularity-trial.md`](docs/granularity-trial.md) | 知识点粒度的试错记录 |
| [`docs/sync-setup.md`](docs/sync-setup.md) | 多端同步（微力同步 / Syncthing）配置 |

---

## 快速开始

### Rust 内核与桌面端

```bash
cargo test --workspace
cargo run --release -- serve --port 8080
```

### Web 前端

```bash
cd web-ui && npm install && npm run build
```

### 安卓客户端

```bash
source android/env.sh          # 本机 JDK / SDK 路径，按需修改
cd android && ./gradlew :app:assembleDebug
```

内核 `.so` 由 `android/scripts/build-core-so.sh` 生成（产物不入库）。

---

## 原型

| 文件 | 看什么 |
|---|---|
| `prototype/workflow.html` | 可点击的完整工作流——浏览图谱 → 对话修订 → 认可 → 复习 |
| `prototype/why.html` | 为什么需要「我的理解」这一层 |

打开 `prototype/workflow.html`，点节点「响应式对象」→ 试试点「我没想明白」→ 走完对话 → 存下来 → 然后去「复习」tab。
