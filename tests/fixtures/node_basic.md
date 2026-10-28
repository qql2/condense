---
title: NRSDK 的 Raycast 交点检测
status: 候选
srs: {due: null, interval: 0, ease: 2.5, reps: 0}
edges:
- {type: Related, to: NRSDK 的 PlaneDetector, status: 候选, note: "[^e-plane]"}
built:
- {by: ai, at: 2026-10-22T21:32, via: extract, model: deepseek-flash, src: Overview.md, targets: nrsdk的raycast交点检测-s1|nrsdk的raycast交点检测-s2}
---

# NRSDK 的 Raycast 交点检测

Raycast 用于查找与虚拟几何体的交点。[^nrsdk的raycast交点检测-s1]
交点结果可以用于放置物体或做遮挡判断。[^nrsdk的raycast交点检测-s2]

<!-- ── 脚注区：正文不显示，点角标才展开 ── -->

[^nrsdk的raycast交点检测-s1]: ai_written · 2026-10-22T21:32 · deepseek-flash
     问「NRSDK 的 Raycast 用来查找与什么对象的交点？」
     依据《Overview.md:16》
     > - How to use Raycast to find intersections with virtual geometry

[^nrsdk的raycast交点检测-s2]: ai_inferred · 2026-10-22T21:33 · deepseek-flash
     依据《PlaneDetector.md:42》
     > Placement requires a plane.
     > Use the hit pose to align the object.

[^e-plane]: 两者都在求解「平面在哪」：一个给点，一个给区域。
