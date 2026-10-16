# 颗粒度试跑对比 · 2026-10-16

> 背景：qql2 真用反馈「颗粒度太粗」——一个节点陈述过多、不够具体，且很多陈述在讲
> 「本概念 与 X」的关系，但 X 没建成节点，全堆在本节点里。
> 试跑材料：`官方-组件 v-model.md`（旧图谱里 `defineModel() 宏` 11 条陈述就出自它）。
> 真 key · deepseek-flash · 临时目录隔离，未改动现有图谱。

## 三轮数据

| 轮次 | 节点 | 陈述 | 每节点最多 | 判定 |
|---|---|---|---|---|
| 旧（现图谱） | 9 | 48 | 11（`defineModel() 宏`） | 关系全堆在节点里 |
| 试跑 1（只加粒度纪律） | 7 | 26 | 5 | ❌ 粒度细了但**漏提**：`原生元素上的 v-model` 整块消失 |
| 试跑 2（补「覆盖率优先·拆不是删」） | 18 | 56 | 5 | ✅ 节点翻倍、陈述反超 8 条 |
| **试跑 3（补「孤立可读·标题自带语境」）** | **21** | **53** | **4** | ✅ 细节点不再突兀，节点名自带所属概念 |

陈述分布（试跑 2）：`[5,4,4,4,4,3,3,3,3,3,3,3,3,3,2,2,2,2]` —— 全部落在 1-5 条内。

## 关键变化：`defineModel() 宏` 11 条 → 5 条

**旧**（11 条，什么都往里塞）：
- 返回值是 ref / .value 同步 / 触发父组件更新
- 编译器展开为 modelValue prop 和 update:modelValue 事件
- 因为声明了 prop，可传 `{required:true}` `{default:0}`
- 支持带参数 v-model
- 参数后传 prop 选项
- 解构得到 model 和 modifiers
- 可接收 get/set 选项
- default 导致父子不同步
- withDefaults 可变引用类型要函数包装
- 只能在 `<script setup>` 用

**新**（5 条，只讲它自己）：
- 从 Vue 3.4 起是推荐的组件 v-model 实现方式
- 返回的值是一个 ref，可像其他 ref 一样访问和修改
- 返回的 ref 的 `.value` 与父组件 v-model 的值同步
- 返回的 ref 被子组件变更时，触发父组件绑定的值一起更新
- 返回的 ref 可绑定到原生 input 元素上

**拆出去的节点**（关系对象终于各自成节点）：

| 新节点 | 条数 | 内容 |
|---|---|---|
| `defineModel 的底层机制` | 3 | modelValue prop / update:modelValue 事件 |
| `defineModel 的 prop 选项` | 3 | `{required:true}` / `{default:0}` |
| `defineModel 的 get/set 选项` | 4 | 基于修饰符调节读写 |
| `通过 defineModel 访问修饰符` | 2 | 解构拿 modifiers |
| `default 值导致的父子不同步` | 2 | 父 undefined / 子 1 |
| `可变引用类型默认值的函数包装` | 2 | withDefaults 搭配 |

## 试跑 2 完整结果（18 节点）

| 节点 | 条数 |
|---|---|
| `defineModel() 宏` | 5 |
| `v-model 修饰符` | 4 |
| `Options API 下的 modelModifiers prop` | 4 |
| `v-model 的参数` | 4 |
| `defineModel 的 get/set 选项` | 4 |
| `defineModel 的底层机制` | 3 |
| `defineModel 的 prop 选项` | 3 |
| `带参数 v-model 修饰符的 defineModel 用法` | 3 |
| `3.4 之前的组件 v-model 实现` | 3 |
| `可写 computed 实现组件 v-model` | 3 |
| `原生元素上的 v-model` | 3 |
| `多个 v-model 绑定` | 3 |
| `带参数的 v-model 修饰符` | 3 |
| `组件上的 v-model 展开` | 3 |
| `default 值导致的父子不同步` | 2 |
| `通过 defineModel 访问修饰符` | 2 |
| `可变引用类型默认值的函数包装` | 2 |
| `组件 v-model` | 2 |

（试跑 1 丢掉的 `原生元素上的 v-model` 在试跑 2 回来了。）

## 试跑 3：解决「细节点单独出现很突兀」

qql2 反馈：`default 值导致的父子不同步` 这种节点脱离语境就看不懂——
它其实是「defineModel 的一个坑」，孤立出现时不知道在说谁。

prompt 新增硬要求**「孤立可读」**：把节点标题和陈述单独抽出来、不参照任何其他节点也必须看得懂；
标题要自带所属语境；带不上语境的（或带上后已不像概念）干脆**别拆**，留在所属概念里。

节点名变化：

| 试跑 2（突兀） | 试跑 3（自带语境） |
|---|---|
| `default 值导致的父子不同步` | `defineModel default 值导致的父子不同步` |
| `可变引用类型默认值的函数包装` | `defineModel 在 withDefaults 下的默认值函数包装` |
| `defineModel 的底层机制` | `defineModel 宏的编译展开` |
| `3.4 之前的组件 v-model 实现` | `3.4 之前组件 v-model 的手动实现` |
| `Options API 下的 modelModifiers prop` | `Options API 通过 modelModifiers prop 获取修饰符` |

## 需要你判断的副作用

1. **节点名从「概念名」变成「小知识点名」**（试跑 3 已带语境，但更长）：
   `defineModel 声明的底层 prop 选项`、`defineModel 在 withDefaults 下的默认值函数包装`。
   更具体了，但不再是干净的名词概念——这是「细粒度」的必然代价，接不接受是风格选择。

2. **试跑 3 仍有的瑕疵**：
   - `CustomInput 组件实现 v-model 的两件事`——把文档里的**示例组件名**写进了节点名，仍显突兀
   - `defineModel 宏的编译展开` 首条陈述「展开为若干内容」被拆得偏空洞（概述句撑不起一条）

## 教训（已写进 prompt）

给模型加上限类约束（"每个节点 1-5 条"）会被理解成**"少写点"**——
试跑 1 因此丢了 22 条陈述。必须同时钉死「覆盖率优先 / 拆不是删」。
