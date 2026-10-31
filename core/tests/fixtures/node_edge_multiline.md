---
title: 依赖追踪的响应式系统
status: 候选
srs: {due: null, interval: 0, ease: 2.5, reps: 0}
edges:
- {type: Base, to: ref() 的读写触发, status: 正式, note: "[^e-ref]"}
built:
---

# 依赖追踪的响应式系统

依赖追踪是 ref 与 reactive 的共同地基。[^dep-s1]

<!-- ── 脚注区：正文不显示，点角标才展开 ── -->

[^dep-s1]: ai_written · 2026-10-19T16:20 · deepseek-flash
     依据《04-官方-响应式基础.md:33》
     > 

[^e-ref]: ref 是它的一个入口。
     reactive 是另一个入口。
