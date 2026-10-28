---
title: ref() 的读写触发
status: 正式
srs: {due: null, interval: 0, ease: 2.5, reps: 0}
edges:
built:
---

# ref() 的读写触发

ref 的 getter 会追踪依赖，setter 会触发更新。[^ref-s1]

<!-- ── 脚注区：正文不显示，点角标才展开 ── -->

[^ref-s1]: user · 2026-10-27T09:10 · me
     原话「读的时候记一笔，写的时候通知」。
     依据《04-官方-响应式基础.md:118》
     > track() / trigger()
     历史[ai_written · 2026-10-20T11:02]: ref 把值包装成带 getter/setter 的对象。
     依据《04-官方-响应式基础.md:90》
     > ref() 返回一个响应式对象
     ↳历史[ai_inferred · 2026-10-21T08:30]: 依赖收集发生在渲染期间。
     ↳↳历史[fused · 2026-10-22T19:45]: 两处说法合并：追踪发生在 getter，触发发生在 setter。
     依据《04-官方-响应式基础.md:121》
     > setter 里调用 trigger
     历史[user · 2026-10-27T09:10]: 我用自己的话说了一遍。
