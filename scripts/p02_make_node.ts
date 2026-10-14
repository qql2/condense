/**
 * p02_make_node —— P0-2 验收演示：从 P0-1 探针真实输出生成第一个节点文件
 *
 * 用法：node scripts/p02_make_node.ts
 * 产出：data/nodes/ref().md（写出后立刻 readNode 回读 + 引文校验）
 */

import { writeNode, readNode, validateCitations } from '../lib/node_file.ts';
import type { CondenseNode } from '../lib/node_file.ts';
import fs from 'node:fs';
import path from 'node:path';

const ROOT = path.resolve(import.meta.dirname, '..');
const AT = '2026-10-13T15:30'; // 65536 全量重跑 r1/04 的提取时间窗
const BY = 'deepseek-flash';

const probe = JSON.parse(fs.readFileSync(path.join(ROOT, 'scripts/out/p01_ds64k_full.json'), 'utf8'));
const ext = probe.calls.find((c: any) => c.file.startsWith('04') && c.round === 1)
  .extraction.nodes.find((n: any) => n.title === 'ref()');

const node: CondenseNode = {
  title: ext.title,
  status: '候选',
  srs: { due: null, interval: 0, ease: 2.5, reps: 0 },
  edges: [{
    type: 'Base', to: '依赖追踪的响应式系统', status: '候选', noteId: 'e-base',
    noteText: 'ref 之所以能在被读改写时精确触发组件更新，是因为它建立在基于依赖追踪的响应式系统之上：getter 中追踪、setter 中触发。',
  }],
  built: [{ by: 'ai', model: BY, at: AT, via: 'extract', src: '04-官方-响应式基础.md' }],
  statements: ext.statements.map((s: any, i: number) => ({ text: s.content, footnoteId: `ref-s${i + 1}` })),
  footnotes: [
    ...ext.statements.map((s: any, i: number) => ({
      id: `ref-s${i + 1}`, kind: s.kind, at: AT, by: BY, text: '',
      citations: s.citations.map((c: any) => ({ file: c.file, line: c.line, quote: c.quote })),
      history: [],
    })),
    {
      id: 'e-base', text: 'ref 之所以能在被读改写时精确触发组件更新，是因为它建立在基于依赖追踪的响应式系统之上：getter 中追踪、setter 中触发。',
      citations: [], history: [],
    },
  ],
};

const md = writeNode(node);
const outPath = path.join(ROOT, 'data', 'nodes', 'ref().md');
fs.writeFileSync(outPath, md);

// 闭环验证：写出 → 读回 → 引文逐字校验
const back = readNode(md);
const v = validateCitations(back, path.join(ROOT, 'data', 'raw'));
console.log(`写出 ${path.relative(ROOT, outPath)}`);
console.log(`读回：${back.statements.length} 句 / ${back.footnotes.length} 脚注 / ${back.edges.length} 边 / built ${back.built.length} 条`);
console.log(`引文校验：${v.ok ? '全部逐字命中' : '失败'}`);
if (!v.ok) { v.errors.forEach(e => console.error('  ' + e)); process.exit(1); }
console.log('roundtrip：' + (writeNode(readNode(md)) === md ? '逐字节相等 ✓' : '不一致 ✗'));
