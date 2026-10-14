/**
 * P0-2 验收测试（node:test，零依赖，node --test tests/ 直接跑）
 *
 * 覆盖 task_plan「做完怎么算」：
 *   1. 从 P0-1 探针真实数据写出节点文件，读回拆出每句依据与历史
 *   2. 写→读→写 roundtrip 逐字节相等（幂等）
 *   3. 中间插句 + 新脚注，其余脚注不乱（具名脚注的意义）
 *   4. 引文逐字校验（对 data/raw/）
 *   5. 手改容错：块式 edges、你的理解（含历史与原话）
 *   6. 报错路径：缺脚注、双标记、无法识别行
 */

import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { readNode, writeNode, validateCitations } from '../lib/node_file.ts';
import type { CondenseNode, Statement, Footnote } from '../lib/node_file.ts';

const ROOT = path.resolve(import.meta.dirname, '..');
const RAW = path.join(ROOT, 'data', 'raw');

/** 从 P0-1 探针输出构造 ref() 节点（真实提取数据，非手造） */
function realRefNode(): CondenseNode {
  const probe = JSON.parse(fs.readFileSync(path.join(ROOT, 'scripts/out/p01_ds64k_full.json'), 'utf8'));
  const call = probe.calls.find((c: any) => c.file.startsWith('04') && c.round === 1);
  const ext = call.extraction.nodes.find((n: any) => n.title === 'ref()');
  const at = '2026-10-13T15:30';
  const footnotes: Footnote[] = ext.statements.map((s: any, i: number) => ({
    id: `ref-s${i + 1}`, kind: s.kind, at, by: 'deepseek-flash',
    text: '', citations: s.citations.map((c: any) => ({ file: c.file, line: c.line, quote: c.quote })),
    history: [],
  }));
  const edge = ext.edges ? undefined : undefined; // 提取的边是文件级的，这里取真实的一条
  void edge;
  return {
    title: 'ref()',
    status: '候选',
    srs: { due: null, interval: 0, ease: 2.5, reps: 0 },
    edges: [{
      type: 'Base', to: '依赖追踪的响应式系统', status: '候选', noteId: 'e-base',
      noteText: 'ref 之所以能在被读改写时精确触发组件更新，是因为它建立在基于依赖追踪的响应式系统之上：getter 中追踪、setter 中触发。',
    }],
    built: [{ by: 'ai', model: 'deepseek-flash', at, via: 'extract', src: call.file }],
    statements: ext.statements.map((s: any, i: number) => ({ text: s.content, footnoteId: `ref-s${i + 1}` })),
    footnotes: [
      ...footnotes,
      { id: 'e-base', text: 'ref 之所以能在被读改写时精确触发组件更新，是因为它建立在基于依赖追踪的响应式系统之上：getter 中追踪、setter 中触发。', citations: [], history: [] },
    ],
  };
}

test('写→读：每句的 kind/引文/历史完整拆出（验收①②）', () => {
  const node = realRefNode();
  const md = writeNode(node);
  const back = readNode(md);
  assert.equal(back.title, 'ref()');
  assert.equal(back.status, '候选');
  assert.equal(back.statements.length, 5);
  // 每句都有引文，引文含 file/line/quote
  for (const st of back.statements) {
    const fn = back.footnotes.find(f => f.id === st.footnoteId)!;
    assert.equal(fn.kind, 'ai_written');
    assert.equal(fn.by, 'deepseek-flash');
    assert.ok(fn.citations.length >= 1);
    assert.ok(fn.citations[0].file.startsWith('04-官方-响应式基础.md'));
    assert.ok(fn.citations[0].quote.length > 10);
  }
  // 边说明从脚注解析回来
  assert.equal(back.edges.length, 1);
  assert.equal(back.edges[0].noteId, 'e-base');
  assert.ok(back.edges[0].noteText.includes('依赖追踪'));
  // built 历史回读
  assert.equal(back.built[0].model, 'deepseek-flash');
  assert.equal(back.built[0].via, 'extract');
});

test('roundtrip 幂等：写→读→写 逐字节相等（验收②）', () => {
  const md1 = writeNode(realRefNode());
  const md2 = writeNode(readNode(md1));
  assert.equal(md2, md1);
});

test('中间插句+新脚注：其余脚注不乱（验收③，具名的意义）', () => {
  const node = realRefNode();
  const before = readNode(writeNode(node));
  const inserted: Statement = { text: '在组合式 API 中，`ref()` 接收任意类型的值。', footnoteId: 'ref-new' };
  node.statements.splice(2, 0, inserted);
  node.footnotes.push({
    id: 'ref-new', kind: 'ai_inferred', at: '2026-10-14T09:20', by: 'deepseek-flash',
    text: '', citations: [], history: [],
  });
  const md = writeNode(node);
  const back = readNode(md);
  assert.equal(back.statements[2].footnoteId, 'ref-new');       // 插进去了
  assert.equal(back.statements.length, 6);
  // 原有 5 个脚注逐个完好：id、kind、引文 quote 一字不差
  for (const old of before.footnotes) {
    const now = back.footnotes.find(f => f.id === old.id)!;
    assert.deepEqual(now.citations, old.citations, `脚注 ${old.id} 引文被搅乱`);
    assert.equal(now.kind, old.kind);
    assert.equal(now.at, old.at);
  }
  // 再来一轮 roundtrip 确认插入后的文件也幂等
  assert.equal(writeNode(readNode(md)), md);
});

test('引文校验：真实数据全过；改一个字立刻抓出（验收④）', () => {
  const ok = validateCitations(realRefNode(), RAW);
  assert.deepEqual(ok, { ok: true, errors: [] });
  const bad = realRefNode();
  bad.footnotes[0].citations[0].quote = '这句引文是编造的，原文没有';
  const res = validateCitations(bad, RAW);
  assert.equal(res.ok, false);
  assert.ok(res.errors[0].includes('04-官方-响应式基础.md'));
});

test('手改容错：块式 edges 也能读（用户手编文件的现实形态）', () => {
  const md = `---
title: 响应式对象
status: 正式
edges:
  - type: Child
    to: vue
    status: 正式
    note: [^e-child]
---

# 响应式对象

响应式对象是 Vue 用来追踪数据变化的数据结构。[^resp-def]

<!-- ── 脚注区：正文不显示，点角标才展开 ── -->

[^resp-def]: ai_written · 2026-09-23T13:24 · deepseek-flash
     依据《04-官方-响应式基础.md:272》
     > Ref 可以持有任何类型的值，包括深层嵌套的对象、数组或者 JavaScript 内置的数据结构，比如 \`Map\`。

[^e-child]: 响应式对象是 Vue 的子概念之一
`;
  const node = readNode(md);
  assert.equal(node.edges[0].type, 'Child');
  assert.equal(node.edges[0].to, 'vue');
  assert.equal(node.edges[0].noteText, '响应式对象是 Vue 的子概念之一');
  assert.ok(writeNode(readNode(writeNode(node))).startsWith('---'));
});

test('你的理解 + 历史 + 原话：user 覆盖场景完整解析', () => {
  const md = `---
title: ref()
status: 你的
srs: {due: 2026-10-16, interval: 3, ease: 2.5, reps: 2}
edges: []
built:
- {by: ai, model: deepseek-flash, at: 2026-10-13T15:30, via: extract, src: 04-官方-响应式基础.md}
- {by: user, at: 2026-10-14T01:58, via: speak}
---

# ref()

声明响应式状态就用 ref，模板里不用 .value。[^ref-main]

<!-- ── 脚注区：正文不显示，点角标才展开 ── -->

[^ref-main]: user · 2026-10-14T01:58 · qql2
     原话「声明响应式状态就用 ref，模板里不用 .value」
     历史[ai_written · 2026-10-13T15:30]: 由于 reactive() 存在诸多限制，官方建议把 ref() 作为声明响应式状态的主要 API。
     依据《04-官方-响应式基础.md:417》
     > 由于这些限制，我们建议使用 \`ref()\` 作为声明响应式状态的主要 API。
`;
  const node = readNode(md);
  assert.equal(node.status, '你的');
  assert.equal(node.footnotes[0].kind, 'user');
  assert.equal(node.footnotes[0].by, 'qql2');
  assert.ok(node.footnotes[0].text.startsWith('原话「'));
  assert.equal(node.footnotes[0].history.length, 1);
  assert.equal(node.footnotes[0].history[0].kind, 'ai_written');
  assert.ok(node.footnotes[0].history[0].citation!.quote.includes('建议使用'));
  assert.equal(node.built.length, 2);
  assert.equal(node.built[1].via, 'speak');
  // 校验：历史依据也要逐字对上
  assert.deepEqual(validateCitations(node, RAW), { ok: true, errors: [] });
  assert.equal(writeNode(readNode(writeNode(node))), writeNode(node));
});

test('报错路径：缺脚注 / 双标记 / 无法识别行 / 孤儿脚注', () => {
  const base = realRefNode();
  // 缺脚注（陈述引用的 ref-s1 没了）
  const n1 = realRefNode();
  n1.footnotes = n1.footnotes.filter(f => f.id !== 'ref-s1');
  assert.throws(() => writeNode(n1), /缺失或无 kind/);
  // 孤儿脚注（writer 只输出被引用的脚注，孤儿只能从手写/损坏文件进来——字符串注入测 reader）
  const mdOrphan = writeNode(realRefNode()) + '\n[^ref-orphan]: ai_inferred · 2026-01-01 · m\n     无依据\n';
  assert.throws(() => readNode(mdOrphan), /孤儿脚注/);
  void base;
  // 双标记
  const md2 = writeNode(realRefNode()).replace(
    /^(\#.*)$/m, '$1',
  ).replace(
    /^在组件模板中使用 ref 时不需要附加 `\.value`，ref 在模板中会自动解包。\[\^ref-s3\]$/m,
    '模板里[^extra]用 ref 不用 .value。[^ref-s3]',
  );
  assert.throws(() => readNode(md2), /只能有一个句尾脚注/);
  // 无法识别行
  const md3 = writeNode(realRefNode()).replace(/^# ref\(\)$/m, '# ref()\n随手写的一句话');
  assert.throws(() => readNode(md3), /无法识别的行/);
});
