# 真机 QA 工具（S152 沉淀）

这些脚本来自 S140–S151 的真机压测，沉淀下来供后续回归复用。
**只操作测试机 RMX3357**：`driver.py` 的 `check_device()` 先核对型号，不符直接退出。
所有 adb 命令带 `-s`，不改任何系统设置。

## 前置

```bash
source android/env.sh          # 让 adb 进 PATH
python3 android/scripts/qa/mock_gateway.py      # 可控假网关 8767（另一个终端）
```

## 组件

| 文件 | 作用 | 可控参数 |
|---|---|---|
| `driver.py` | adb 封装、UI dump/点击、通知抓取、截图、材料准备 | `QA_SERIAL`（测试机 serial）、`QA_LIB`（测试库路径） |
| `mock_gateway.py` | SSE 假网关：ok / empty / slow / plain / truncated / drop_mid / thinking_only / fail502 | 端口 8767；模式文件 `/tmp/s140_qa_mode.txt` |
| `hold_gateway.py` | 保持连接 90s 的网关，给「提取中切库/停止」留出操作窗口 | 端口 8768 |
| `malformed_gateway.py` | 异常模型输出：半截 JSON / 外壳包裹 / 类型错 / 超长 title 等 | 端口 8771；模式文件 `/tmp/s148_mode.txt` |

## 用法

在脚本里：

```python
import importlib.util
spec = importlib.util.spec_from_file_location("qa", "android/scripts/qa/driver.py")
qa = importlib.util.module_from_spec(spec); spec.loader.exec_module(qa)
qa.check_device()          # 必须：核对 RMX3357
qa.set_plan([], "slow")    # 设网关模式
qa.restart()               # 切到测试库并重启 App
qa.start_extract()         # 点「提取未提取的」
qa.notif()                 # (titles, texts)
```

## 驱动陷阱（踩过的坑）

- 含空格/emoji 的目标路径：`adb shell tee "<path>"` 会拆词。用
  `tee /sdcard/tmp` + `cp /sdcard/tmp '<path>'`。
- 网关换端口/换模式前先停旧进程，否则 `Address already in use` 静默失败，
  模式控制写进新进程、实际生效的还是旧进程。
- 测试库必须建全 `raw/ out/ nodes/`；缺 `nodes/` 会让 `LibraryRoot.root()`
  静默回落到默认库，会话/结果写进用户原库。
- `ModalBottomSheet` 用返回键收起；点文本「收起」常命中面板内的折叠按钮。
- 通知栏卡片按当次 dump 的目标文本中心 tap；固定 y 会漂移误触快捷开关。
