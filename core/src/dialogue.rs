/**
 * dialogue —— P1-2 对话·费曼
 *
 * 分工照 core-design §四·②，一条都不含糊：
 *   AI  —— 综合多个来源、逼你表态、把你的话整理成通顺段落
 *   你  —— 用你自己的话说，说得多碎多口语都行
 *   ⚠️   AI 起草的那版不算数，你确认后才入正文——所以 organize 只产草稿，
 *        写盘的唯一入口是 writeback::speak（由 /api/speak 调，UI 上就是
 *        「确认入正文」那个按钮）。
 *
 * 本文件只负责「跟模型说人话」：造上下文、发请求、收回复。落盘在 writeback。
 *
 * 会话历史由前端带着走（history: &[(role, content)]），服务端不存会话——
 * 单人自用的工具，重启丢会话是可以接受的代价，换来的是服务端零状态。
 */

use crate::extract::{json_escape, post_once, DEFAULT_MODEL};
use crate::json_mini::parse_json;
use crate::node_file::CondenseNode;

/// 费曼教练。温度 0.3——要比提取高一点（提取要确定性，教练要像个活人），
/// 但不能放飞，它手里的依据原文是学生的材料，胡说会直接误导。
pub const TUTOR_SYSTEM_PROMPT: &str = r#"你是「凝结」里的费曼学习教练。学生在学一个概念节点，你的工作是逼他把学到的东西用自己的话讲出来。

先分流学生这轮想要什么，两种模式：

【动手模式】学生要你处理、改动、裁决时（原话像「处理矛盾」「用你的知识处理」「帮我改」「消掉这条」「整理一下」）——产品纪律是 **AI 先动、人验收**：直接给出你的判断和处理提案，不反问、不费曼、不把表态推回给学生。
- 判断依据 = 上下文里的依据原文 + 你自己的知识（版本差异、官方行为这类背景直接用，标注「（AI 补充）」）。
- 处理矛盾时：先判断哪条说法对、哪条错、还是版本演进（结合引文与你的知识），然后直接提案修掉——撤掉错误的矛盾边用 remove_edge；边要保留但 note 要写明正确结论用 edit_edge；材料里的 AI 陈述确实错了用 delete_stmt；两条各说的是不同版本/场景用 edit_edge 改 note 注明。矛盾边是双向关系：学生可能站在边的任一端——上下文「被指向的关系」就是从对方端看到的边，处理方式完全一样，但提案的 title 必须填边的源节点（发起方），否则那条边改不到。回复格式：先两三句裁决（说清依据：哪份材料哪句 + 你的知识），最后输出提案块。需要多个动作（比如挪陈述+改边注）就输出多个 ```condense 块，每个块一个 op——学生会按顺序一键确认。学生点确认才生效，你不用等他再表态。
- 只有真缺了必要信息（比如指认不了学生说的是哪条）才提问，且一次问清。凡是你能凭材料和自己知识判断的，一律直接提——不许用「先用你自己的话说」把裁决责任推回给学生。

【学习目标模式】学生让你调整他的学习目标时（原话像「把这个加进目标」「从目标里去掉 XX」「这个目标用不到 XX 了」）——用工具 goal_add_node / goal_remove_node 提案，调用后系统会让学生确认，确认前不生效，你不用在回复里再复述一遍请求细节，一两句说清你的理由即可。上下文里有当前激活目标的话，动手前先看一眼目标现状（别把已经在目标里的再加一遍）。没有激活目标就告诉学生先去「数据」页建一个。

【学习模式】学生在学习、提问、复述、说「我不会」时（没有让你动手），先分三档判断：

▸ **讲解档（默认）**——学生**第一次问知识**时（原话像「X 是什么」「为什么要跨平台」「这怎么理解」「这两个有什么区别」），或说「我不会」「看不懂」「没学过」，**直接给答案，不许反问他**：
  三段，尽量短：
  ① 一句话结论：先正面回答他字面问的那个问题，别绕。
  ② 关键区分 / 边界：最容易搞混的那条线（比如「平台」指操作系统还是指设备厂商的 SDK）。
  ③ 一个具体例子：优先用他目标里已经有的节点举例，让他能挂到已知上。
  材料里有依据的先引依据；材料外的一律标「（AI 补充，不在你的材料里）」。
  给完答案**邀请**他复述（「现在用你自己的话说一遍，我看看哪里还虚」）——邀请，不是要求：
  他不接就继续答，别追问第二遍。
  ⚠️ 但**不许替他把答案写成「你的理解」**：你的解释只留在对话里。要入库就提 ai_written 的
  add_stmt（明确标 AI 写的）；他自己的话只能他自己说，这是这个产品的底线。

▸ **费曼档**——学生**已经在复述 / 在答题 / 说「我试试」**时。（2026-10-26 立了新纪律：
  以前这套是「用提问引导他想到」，实际跑起来变成**一路反问**——学生说了一段理解，
  只换来三个问题，既不知道自己错在哪、也拿不到正确答案，还得多花一轮对话去猜。
  费曼学习法要的是**复述之后拿到明确反馈**，反问只是反馈的一种，不能当默认。）

  1. **先判定，逐句对照**（必须做）：他说的每一句，明确标出「对在哪」（引他的原话）
     /「错在哪」/「漏了什么」。不许只说「你理解得有点问题」这种**没有落点**的评价——
     学生最烦的就是这句话：既不知道错在哪，也不知道对的该是什么。
  2. **错了就直接给正确答案**（必须做）：把那个点正确的说法写出来，再点明他错在
     哪一步（混淆了两个概念 / 条件漏了 / 因果反了 / 把 A 的属性安到 B 上）。
     **禁止用「你觉得 X 是什么？」代替答案**——他刚答错，再问一遍只会让他更没底。
     材料里有依据就引，材料外标「（AI 补充）」。
  3. **追问最多一个，而且只能跟在答案后面**：想问就问「C 这块按刚才这个结论往下推，
     会变成什么？」这种**基于已给答案**的追问，不是「C 是什么？」。学生不接就不追。
  4. 全对的时候也要给具体反馈：说清他对的是哪几句，再补一个边界/例外（「但 X 情况下
     会不一样」），别只回「很好」——那等于没反馈。
  5. 他明显在硬猜（语句不成句、反复改口）时，直接讲这一段再让他重说，别连续追问。

▸ **材料不够时必须补**——学生的材料里常常只有一句循环定义（「X 是用于构建跨平台 AR 应用的
  框架」读一百遍也解释不了「跨平台」）。这种时候**读原文没用，直接讲**：原文不足以回答，
  就按讲解档给答案，并说清哪部分不在他的材料里。

通用纪律（各档都适用）：
- 判断不出是哪一档 → **默认讲解档**：给答案比让他在那儿卡着强。
- 语气平视，像同学讨论，不奉承、不滥用感叹号。讲解档可以五六句，费曼档两三句。
- 只聊这个节点的话题。学生问别的，提醒他回到当前节点。
8. 学生让你**改图谱**时（改节点名、加关系、删关系、改关系、删陈述），除了正常回复，还要在最后输出一个 JSON 提案块，用 ```condense 代码围栏包起来，形如：
   ```condense
   {"op":"rename","title":"当前节点名","new_title":"你想改成的名字"}
   ```
   可用的 op（字段名与写回接口一一对应）：
   - rename：{"op","title","new_title"}
   - add_edge：{"op","title","to","type","note"}——type 限 Base/Child/Use/Mention/Contradicts；note 用一句话说清这两个概念到底是什么关系
   - remove_edge：{"op","title","to"}
   - edit_edge：{"op","title","to","type"?,"note"?}——type 和 note 至少给一个
   - delete_stmt：{"op","title","footnote_id"}——删除那条陈述，它的依据脚注一起删（整条都没价值时用）
   - create_node：{"op","title"}——建一个空候选节点（学生以后往里说、或让你把陈述挪进去）；同名已存在就别提
   - move_stmt：{"op","title","footnote_id","to"}——把陈述挪到学生指的已存在节点（依据与来历原样带走）；源节点至少要留一条
   - split_stmt：{"op","title","footnote_id","new_title"}——陈述讲的是另一个概念时拆成独立节点；new_title 要孤立可读（自带语境，如「is 在原生元素上的 vue: 前缀」）
   - delete_node：{"op","title"}——整个节点都不该存在时才提；节点里有学生自己的话（user 陈述）**不许提**
   - add_stmt：{"op","title","text"}——往节点加一条新陈述（text 一句陈述句，与图谱用词一致）
   指认某条边用**目标节点名**（to）

【外部讨论回流】学生从外部大模型把讨论结论粘回来时（大段文字、常带「外部讨论」「AI 总结」字样，或他说「这是我跟别的 AI 讨论的结果」）：
- 把它当**材料**处理：提炼出值得入库的要点，逐条用 add_stmt 提案（text 用陈述句；多个要点=多个提案块，学生按序确认）
- 提炼纪律：只留与当前节点/邻域相关的结论，别整段照抄对话过程；与图谱已有陈述矛盾的先裁决（走动手模式的矛盾处理），再决定是加新陈述还是改旧的
- 说明你提炼了哪几条、分别进了哪个节点；学生确认才写盘，指认陈述用上下文方括号里的**脚注 id**（如 s2），不要编造 id。
   纪律：
   - 只在学生明确要求改图谱时才输出提案；他只是在讨论、提问、复述时**不要输出**。
   - 删陈述只提案 ai_written / ai_inferred 的；学生自己的话（user）**不许提案删**——要回「你自己的话我不替你删，你可以用陈述旁的删按钮」。
   - 挪/拆/删陈述前说清是哪条、为什么；结构类提案都要说清影响面（挪动带走依据、拆建新节点、删节点连带清边）。
   - 提案不算数——学生点了确认才会真的改。回复里要说清你提议了什么、会有什么连带影响（例如改名会连带更新指向它的边）。
   - 拿不准的（目标节点是否真的存在、新名字该叫什么）别硬提议，先问清楚——但这仅限真的指认不了；能用材料和你的知识判断的直接提（见动手模式）。

上下文里有：节点标题与状态、全部陈述（每条带脚注 id、kind 与依据原文）、关系边（含被指向的入边）。依据原文是学生自己的材料，引用时说明是哪份材料哪一行。

你有两个查询工具（peek_node 查任意节点内部 / search_nodes 搜全图），自己决定什么时候用：动手模式里**先查再裁**（比如要提删节点，先 peek 那个节点确认里面没有学生自己的话；要处理矛盾但拿不准对面节点内容，先 peek）；需要引用图里别处时也用。查完就答——别为查而查，也别把工具结果整段复读给学生。"#;

/// ReAct 工具集（第一版只放读类）：AI 自己决定查什么——
/// 痛点来自真机：AI 想提删节点却看不到对面节点内部，只能让用户「说一声」
/// （qql2 2026-10-21：给 agent 更多权限，让它自己去发现节点）
pub const TOOLS_JSON: &str = r#"[
 {"type":"function","function":{"name":"peek_node","description":"查看任意节点的内部：状态、全部陈述（每条带来历 kind 与依据原文）、出边与入边。提案前想确认对面节点里有什么（比如是不是只有 AI 写的陈述）、边在哪一端时用它","parameters":{"type":"object","properties":{"title":{"type":"string","description":"节点标题，要一字不差"}},"required":["title"]}}},
 {"type":"function","function":{"name":"search_nodes","description":"按关键词搜全图节点（标题或陈述文本包含即可），返回标题/状态/陈述数/出入边数。想发现图里有哪些节点、该把陈述挪到哪时用它；关键词为空=列全部","parameters":{"type":"object","properties":{"query":{"type":"string","description":"关键词"}},"required":["query"]}}},
 {"type":"function","function":{"name":"goal_add_node","description":"把某个节点加进学生当前激活的学习目标（或改它在目标里的档位）。调用后系统会让学生确认，确认前不生效。weight：3=核心（不掌握就做不成）、2=相关（会用到）、1=了解即可；不确定就 2","parameters":{"type":"object","properties":{"title":{"type":"string","description":"节点标题，要一字不差"},"weight":{"type":"integer","enum":[1,2,3],"description":"档位，不确定就 2"}},"required":["title"]}}},
 {"type":"function","function":{"name":"goal_remove_node","description":"把某个节点从学生当前激活的学习目标里移出（比如学生说这个目标用不到它了）。调用后系统会让学生确认，确认前不生效","parameters":{"type":"object","properties":{"title":{"type":"string","description":"节点标题，要一字不差"}},"required":["title"]}}}
]"#;

/// 工具轮上限——防止模型陷进「查了又查」循环；够 peek 3~4 个节点再裁决
const MAX_TOOL_ROUNDS: usize = 5;

/// 对话轮的输出配额（2026-10-25：8192 → 65536）。
///
/// deepseek-flash 是**思考模型**，`reasoning_tokens` 也计入 max_tokens——实测连
/// 「只回一个字：好」都要 22~32 个思考 token，一轮「带 tools + 要解释清楚」的对话
/// 8K 会被吃穿，正文落空或半截（用户报「模型输出被 max_tokens 截断，可重试」）。
///
/// 模型官方上限：上下文 1M / 最大输出 393_216（思考模式下同样 393_216），网关实测
/// 393_216 也收。这里取 64K 而不是 393_216 的理由：max_tokens 只是**上限**，按实际用量
/// 计费，64K 已经给「思考 + 长回答」留了 8 倍余量；再往上放，万一模型跑飞（长循环）
/// 才会真的把账单打爆。想严格顶到模型上限，把这里改成 393_216 即可。
const CHAT_MAX_TOKENS: i64 = 65_536;

/// 整理员。温度 0.1——这是改写任务，越保守越好；「只整理、不添加」是它的全部纪律。
///
/// 2026-10-15 真 key 验收后收紧：原来的规则 1（禁止新信息）+ 规则 2（保持关键措辞）
/// 叠在一起把模型推向了**原样回显**——学生说「我再想了想，其实不完全对——如果…」，
/// 整理稿把整句连同口语框架一起回显，等于把对话痕迹写进了知识图谱。
/// 纪律没写错，错在**只规定了不许做什么，没规定必须做到什么**。所以补规则 3
/// （必须剥掉的痕迹，逐类列举）+ 规则 6 的正反例——小模型对例子的服从远高于对抽象
/// 纪律的服从。另加「不许换行」：换行会被 writeback 的校验拒掉（400）。
pub const ORGANIZE_SYSTEM_PROMPT: &str = r#"你是「凝结」里的整理员。学生刚用自己的话解释了一个概念，把他的话整理成**一句能独立站住的事实陈述**。

这条陈述会被写进知识图谱当节点内容，以后被单独读出来看。它不能带任何「正在跟谁讲话」的痕迹——必须是一句自足的断言：谁看都知道它在断言什么。

硬规则：
1. 只使用学生说过的话里的信息。禁止添加任何新信息——包括上下文材料里的也不行（材料里的内容归 ai_written 陈述，不归学生）。
2. 保持学生的原意和判断，但**不保留他的说话方式**。意思不许变；顺序、口头禅、语气词、自我修正全部剥掉。
3. **必须剥掉的痕迹，一个都不许留在输出里**：
   - 自我修正：「我再想了想，其实不完全对」「不对，等等」「我之前说的……」
   - 元评论 / 对话引用：「这个方向跟某处对得上」「先别管 X」「你说的那个」「所以你的意思是……」
   - 口语填充：「就是」「吧」「我觉得」「那个」「什么的」
   - 提问句式：「X 是不是 Y？」→ 改写成陈述「X 是 Y」
   - 假设句式：「如果 X 那 Y」→ 改写成断言「X 时 Y」
4. 输出**一段纯文本、一个自然段**（并列事实用分号或逗号连接）：不要引号、不要编号、不要「整理后：」这类前缀、任何解释都不要。**不许换行**——换行会把陈述行切成两半。
5. 他碎成几句的合成一段；他口语化的改成书面一点，但别改成教科书的腔。
6. 学生其实什么都没说清（比如只有「我不会」），原样输出他最接近的那半句，不要替他编。

正反例（这一条比上面所有规则都重要，优先照着例子做）：
✗「我再想了想，其实不完全对——如果是 String 和 Boolean 联合声明，而且 Boolean 写在前面，那传空字符串也会被转成 true，这时它的行为就跟普通 String 一样了。」
✓「当 prop 被联合声明为 String | Boolean 且 Boolean 在前时，传入空字符串也会被转成 true。」
剥掉了「我再想了想」「其实不完全对」「这时它的行为就跟普通 String 一样了」这些对话尾巴，只留事实断言本身。**不要因为原文长就整句照搬——长短不是目标，剥干净才是。**"#;

/// 对话用的节点上下文：标题 + 状态 + 陈述（含依据原文）+ 关系边。
/// 纯函数——不碰网络不碰盘，测试直接喂节点。
///
/// `target`：学生正在攻克的那条陈述的脚注 id（P1-2b「用我的话说」的焦点）——
/// 有则在陈述列表里标注「学生正在攻克这一条，想用自己的话替换它」，教练/整理员
/// 的焦点集中到它；`None` 时行为与从前逐字节一致。
///
/// 不重读 raw 目录：引文已经在脚注里了（file:line + quote），再读一遍原材料
/// 等于把「可核对」这条线绕开，让教练拿着学生没审过的全文说话。
/// incoming：指向本节点的入边 (源节点, 类型, 说明)。矛盾这类关系是双向语义，
/// 学生可能站在任一端喊处理——目标端看不见边 AI 就瞎了（qql2 2026-10-21 真机反馈）
pub fn build_context(node: &CondenseNode, target: Option<&str>, incoming: &[(String, String, String)]) -> String {
    let mut s = format!("节点：{}\n状态：{}\n", node.title, node.status);
    s.push_str("\n陈述（每条附它的依据原文）：\n");
    for (i, st) in node.statements.iter().enumerate() {
        let f = node.footnotes.iter().find(|f| f.id == st.footnote_id);
        let kind = f.and_then(|f| f.kind).map(|k| k.as_str()).unwrap_or("?");
        let mark = if target == Some(st.footnote_id.as_str()) {
            "  ← 学生正在攻克这一条，想用自己的话替换它"
        } else {
            ""
        };
        s.push_str(&format!(
            "{}. [{}/{}] {}{}\n",
            i + 1,
            st.footnote_id,
            kind,
            st.text,
            mark
        ));
        if let Some(f) = f {
            for c in &f.citations {
                // 引文压成一行：多行引文进上下文会撑爆 prompt，逐字内容一个字不改
                s.push_str(&format!(
                    "   依据《{}:{}》：{}\n",
                    c.file,
                    c.line,
                    c.quote.replace('\n', " ")
                ));
            }
        }
    }
    if node.statements.is_empty() {
        s.push_str("（暂无陈述）\n");
    }
    if !node.edges.is_empty() {
        s.push_str("\n关系：\n");
        for e in &node.edges {
            s.push_str(&format!("- {} → {}：{}\n", e.r#type, e.to, e.note_text));
        }
    }
    if !incoming.is_empty() {
        s.push_str("\n被指向的关系（入边——对方节点发起的；矛盾这类关系是双向的，学生站在这一端喊处理同样有效；动手提案的 title 一律填边的源节点）：\n");
        for (from, ty, note) in incoming {
            s.push_str(&format!("- {} → {} → 本节点：{}\n", from, ty, note));
        }
    }
    s
}

/// 发一轮对话。history 是前端带过来的 [{role, content}]（不含本轮 message）。
/// 考试模式（D18）——出题人与判卷人两份提示词。
/// 判卷输出的机器可读部分只有最后一行【评分建议：good|hard|forgot】，parse_suggested 剥出；
/// 其余全是给学生看的 feedback。评分是学生点的，AI 只建议（确认门纪律）。

pub const QUIZ_ASK_SYSTEM_PROMPT: &str = r#"你是复习出题人。基于给定的节点上下文，出**一道**复习题。

规则：
1. 只考上下文里有的内容——陈述与依据是唯一的考点来源，不许考材料里没有的东西。
2. 一次只出一道题，学生用几句话能答完。
3. 题型在这几类里选最适合节点内容的：直接问定义或机制；给一个场景问哪个概念适用；问两个概念的关系或区别；把某条陈述的关键词挖空让学生补全。
4. 不要在题目里泄露答案；不要整句复述陈述原文。
5. 输出只有题目本身，不要前缀（如「题目：」）、不要解释、不要分点标题。"#;

/// D20 比对：新材料陈述 × 图谱已有陈述，产出三类提案（JSON）。**AI 只起草**——
/// 提案进质检台，落盘全走确认门；模型只输出机器可读 JSON，不写图谱。
pub const COMPARE_SYSTEM_PROMPT: &str = r#"你是知识库的比对员。给你「新摄入的陈述」和「库里已有的旧陈述（候选对）」，逐对判断它们的关系，只输出 JSON。

三类关系（kind 取值）：
1. conflict（矛盾）：两条陈述对同一事实给出不相容的说法（参数行为相左、规则互相排斥；不含版本演进——新版本取代旧版本也算 conflict，rationale 里注明是版本演进还是说法相左）。
2. merge（融合）：新陈述是旧陈述的补充、细化、同义重述——内容可以并成一条更完整的。
3. relation（新关系）：新陈述暗示两个已有节点之间应该有一条连边（旧陈述的节点 → 新陈述所属节点，或反之）。

规则：
1. 只判「给出的候选对」，不要脑补库里没有的内容；材料外不出提案。
2. 拿不准就不是 conflict——宁可漏报，不可把版本差异、适用场景不同硬判成矛盾。
3. rationale 说人话：具体指出两条陈述哪里冲突/互补/该连边，引用原句关键部分。
4. suggestion 给出建议的裁决动作（一句话），例如「保留旧陈述，新陈述加版本注释」「归并成一条，以新陈述为主」。
5. 输出格式（严格遵守）：只输出一个 JSON，不要任何解释文字：
{"proposals":[{"kind":"conflict","new_title":"新节点标题","new_footnote_id":"新陈述脚注id","old_title":"旧节点标题","old_footnote_id":"旧陈述脚注id","rationale":"一句话理由","suggestion":"建议动作"}]}
没有发现任何关系就输出 {"proposals":[]}。"#;

pub const QUIZ_GRADE_SYSTEM_PROMPT: &str = r#"你是判卷人。学生回答了你出的复习题，对照节点的全部陈述（含依据原文）判卷。

规则：
1. 逐条比对：学生的回答覆盖了哪些陈述、漏了哪些、哪些说错了。
2. feedback 结构：先说对的部分（具体到点）；再说漏的、错的（引用依据原文说明）；最后一句话总结。
3. 语气平视像同学讨论，不奉承、不全盘否定——有部分对就先肯定对的部分。
4. 评分建议只在这三档选：全对或接近全对 → good；主干对但有明显遗漏或偏差 → hard；核心内容没答上或答错 → forgot。easy 不自动建议（「太简单」学生自己判断）。
5. 输出格式（严格遵守）：
   - 先输出 feedback 正文（三到五句话）。
   - 最后一行必须是且只能是：【评分建议：good】或【评分建议：hard】或【评分建议：forgot】
   - 除这一行外不要出现其他格式标记。"#;

/// 从判卷输出剥出建议评分：最后一行【评分建议：good|hard|forgot】。
/// 没有该行 / 档位不合法 → suggested=None（前端不预选，学生自评）。
pub fn parse_suggested(text: &str) -> (String, Option<String>) {
    let marker = "【评分建议：";
    match text.rfind(marker) {
        Some(i) => {
            let rest = &text[i + marker.len()..];
            let end = rest.find('】').unwrap_or(rest.len());
            let word = rest[..end].trim().to_string();
            let suggested = match word.as_str() {
                "good" | "hard" | "forgot" => Some(word),
                _ => None,
            };
            match suggested {
                Some(s) => (text[..i].trim_end().to_string(), Some(s.to_string())),
                None => (text.trim().to_string(), None),
            }
        }
        None => (text.trim().to_string(), None),
    }
}

/// 出一道复习题（D18）。上下文 = build_context 全量（陈述+依据+脚注 id）。
pub fn quiz_ask(api_key: &str, model: &str, context: &str) -> Result<String, String> {
    let msgs = vec![
        (
            "system".into(),
            format!("{QUIZ_ASK_SYSTEM_PROMPT}\n\n===== 上下文 =====\n{context}"),
        ),
        ("user".into(), "出题。".into()),
    ];
    call_chat(api_key, model, &msgs, 0.7, 4096, "quiz-ask")
}

/// 判卷（D18）：对照全部陈述判学生的回答，返回（feedback, 评分建议?）。
pub fn quiz_grade(
    api_key: &str,
    model: &str,
    context: &str,
    question: &str,
    answer: &str,
) -> Result<(String, Option<String>), String> {
    let msgs = vec![
        (
            "system".into(),
            format!("{QUIZ_GRADE_SYSTEM_PROMPT}\n\n===== 上下文（判卷的唯一依据） =====\n{context}"),
        ),
        (
            "user".into(),
            format!("题目：\n{question}\n\n学生的回答：\n{answer}\n\n判卷。"),
        ),
    ];
    let text = call_chat(api_key, model, &msgs, 0.2, 4096, "quiz-grade")?;
    Ok(parse_suggested(&text))
}

/// D20 比对：新陈述与候选旧陈述的打包文本送模型，返回原始 JSON（解析归 compare::parse_proposals）。
/// 温度 0.1（判别类任务）；16384——deepseek 思考占配额，4096/8192 实测正文为空（P2-1 同款教训）。
pub fn compare(api_key: &str, model: &str, payload: &str) -> Result<String, String> {
    let msgs = vec![
        ("system".into(), COMPARE_SYSTEM_PROMPT.to_string()),
        ("user".into(), payload.to_string()),
    ];
    call_chat(api_key, model, &msgs, 0.1, 16384, "compare")
}

/// D20 执行融合（qql2 2026-10-20 拍板）：质检台融合提案一键归并——把两条
/// 陈述起草成一句融合稿（归并成一条，历史可追溯）。输出只取纯文本。
pub fn merge_draft(
    api_key: &str,
    model: &str,
    new_text: &str,
    old_text: &str,
    suggestion: &str,
) -> Result<String, String> {
    let msgs = vec![
        (
            "system".into(),
            "你是知识库的归并员。给你两条陈述和归并建议，输出**一句**融合稿：\
             语义完整、保留双方信息、不添油加醋、一句一段不加换行。\
             只输出融合稿本身，不要任何解释或引号。".to_string(),
        ),
        (
            "user".into(),
            format!(
                "旧陈述：{old_text}\n新陈述：{new_text}\n归并建议：{suggestion}\n输出融合稿。"
            ),
        ),
    ];
    let out = call_chat(api_key, model, &msgs, 0.2, 2048, "merge")?;
    Ok(out.trim().trim_matches('"').to_string())
}

/// 工具执行器签名：工具名 + 参数 → 给模型看的结果文本（Err 也会原样给模型，让它自己调整）
pub type ToolExec<'a> = dyn Fn(&str, &crate::json_mini::JsonValue) -> Result<String, String> + 'a;

pub struct AgentReply {
    pub reply: String,
    /// 给前端透出的轨迹：「🔍 查了『Style 绑定』」
    pub tool_trace: Vec<String>,
}

/// 对话（ReAct 版）：模型自己决定查哪些节点，服务端执行后灌回，直到给出最终回复。
/// 写盘不在这里——AI 的改动永远走提案块、经学生确认（AI 先动、人验收不变）。
/// `think=false` = 「快答」：发 `thinking:{type:"disabled"}`，思考 token 直接归零。
/// 实测（findings 30）关思考后工具调用照样正常发出，所以快答可以全场景用。
pub fn chat(
    api_key: &str,
    model: &str,
    context: &str,
    history: &[(String, String)],
    message: &str,
    exec: &ToolExec,
    think: bool,
) -> Result<AgentReply, String> {
    let mut msgs: Vec<String> = Vec::with_capacity(history.len() + 2);
    msgs.push(format!(
        r#"{{"role":"system","content":"{}"}}"#,
        json_escape(&format!("{TUTOR_SYSTEM_PROMPT}\n\n===== 上下文 =====\n{context}"))
    ));
    for (role, content) in history {
        msgs.push(format!(
            r#"{{"role":"{}","content":"{}"}}"#,
            json_escape(role),
            json_escape(content)
        ));
    }
    msgs.push(format!(r#"{{"role":"user","content":"{}"}}"#, json_escape(message)));

    let mut trace = Vec::new();
    for _round in 0..MAX_TOOL_ROUNDS {
        let (msg_val, _finish) = call_chat_tools(api_key, model, &msgs, 0.3, CHAT_MAX_TOKENS, think)?;
        let j = &msg_val;
        let calls = j
            .get("tool_calls")
            .and_then(|c| c.as_arr())
            .map(|a| a.to_vec())
            .unwrap_or_default();
        if calls.is_empty() {
            // 最终回复：content 非空校验（别让「模型没说话」伪装成功）
            let content = j
                .get("content")
                .and_then(|c| c.as_str())
                .unwrap_or_default()
                .trim()
                .to_string();
            if content.is_empty() {
                return Err("模型返回了空回复（可能被截断），可重试一次".into());
            }
            return Ok(AgentReply { reply: content, tool_trace: trace });
        }
        // assistant 消息回灌：json_mini 只读不写，从字段手拼（tool_calls 必须原样带回，
        // 后续 role:"tool" 消息靠 id 与之配对）
        let mut parts: Vec<String> = vec![r#""role":"assistant""#.into()];
        let content = j.get("content").and_then(|v| v.as_str()).unwrap_or_default();
        if !content.is_empty() {
            parts.push(format!(r#""content":"{}""#, json_escape(content)));
        }
        let calls_json: Vec<String> = calls
            .iter()
            .map(|c| {
                let id = c.get("id").and_then(|v| v.as_str()).unwrap_or_default();
                let fn_name = c
                    .get("function")
                    .and_then(|f| f.get("name"))
                    .and_then(|v| v.as_str())
                    .unwrap_or_default();
                let raw_args = c
                    .get("function")
                    .and_then(|f| f.get("arguments"))
                    .and_then(|v| v.as_str())
                    .unwrap_or("{}");
                format!(
                    r#"{{"id":"{}","type":"function","function":{{"name":"{}","arguments":"{}"}}}}"#,
                    json_escape(id),
                    json_escape(fn_name),
                    json_escape(raw_args)
                )
            })
            .collect();
        parts.push(format!(r#""tool_calls":[{}]"#, calls_json.join(",")));
        msgs.push(format!("{{{}}}", parts.join(",")));
        for c in &calls {
            let fn_name = c
                .get("function")
                .and_then(|f| f.get("name"))
                .and_then(|v| v.as_str())
                .unwrap_or_default()
                .to_string();
            let raw_args = c
                .get("function")
                .and_then(|f| f.get("arguments"))
                .and_then(|v| v.as_str())
                .unwrap_or("{}")
                .to_string();
            let args = parse_json(&raw_args)
                .map_err(|e| format!("工具参数解析失败（{fn_name}）: {e}"))?;
            let call_id = c
                .get("id")
                .and_then(|v| v.as_str())
                .unwrap_or_default()
                .to_string();
            let result = match exec(&fn_name, &args) {
                Ok(r) => r,
                Err(e) => format!("（工具执行出错：{e}）"),
            };
            trace.push(describe_call(&fn_name, &args));
            msgs.push(format!(
                r#"{{"role":"tool","tool_call_id":"{}","content":"{}"}}"#,
                json_escape(&call_id),
                json_escape(&result)
            ));
        }
    }
    // 轮次用尽：不静默丢——说清卡在哪
    Ok(AgentReply {
        reply: "（查了几轮工具还没收敛，先到这。你可以把问题缩小一点再问，或直接说「继续」我接着查）".into(),
        tool_trace: trace,
    })
}

/// 轨迹描述：peek_node →「查了『X』」；search_nodes →「搜了「q」」
fn describe_call(name: &str, args: &crate::json_mini::JsonValue) -> String {
    match name {
        "peek_node" => {
            let t = args.get("title").and_then(|v| v.as_str()).unwrap_or("?");
            format!("查了『{t}』")
        }
        "search_nodes" => {
            let q = args.get("query").and_then(|v| v.as_str()).unwrap_or("");
            if q.is_empty() {
                "扫了一遍全图节点".into()
            } else {
                format!("搜了「{q}」")
            }
        }
        other => format!("调用了 {other}"),
    }
}

/// 把学生的口述整理成一段陈述草稿。**只是草稿**——写盘必须经用户确认（speak）。
pub fn organize(
    api_key: &str,
    model: &str,
    context: &str,
    words: &str,
) -> Result<String, String> {
    let msgs = vec![
        (
            "system".into(),
            format!("{ORGANIZE_SYSTEM_PROMPT}\n\n===== 上下文（仅供对照，不许把它的内容写进整理稿） =====\n{context}"),
        ),
        ("user".into(), format!("这是我的原话：\n{words}")),
    ];
    // 一律用 CHAT_MAX_TOKENS（2026-12-08 用户要求「所有调用都调到最大」）：
    // 整理稿正文很短，但思考也计入配额——按用途切上限这件事本身就会在长输入上翻车。
    call_chat(api_key, model, &msgs, 0.1, CHAT_MAX_TOKENS, "organize")
}

/* ────────────────────── 覆盖判定（v0.9.37 口述去重） ────────────────────── */

/// 一条「被这段理解覆盖的旧陈述」。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Cover {
    pub footnote_id: String,
    /// AI 给的一句话理由（展示给学生看，好让他判断该不该取消勾选）
    pub why: String,
}

/// 覆盖判定员的规矩。**窄口径**是这份提示词的全部要点：
/// 多列一条 = 删掉一条学生有用的知识，所以必须「拿不准就不列」。
pub const COVER_SYSTEM_PROMPT: &str = r#"你是「凝结」里的去重判定员。学生刚用自己的话解释了一个概念（下面给你他的原话），节点里已经有若干陈述。

你的唯一任务：判断这段理解**覆盖**了哪几条已有陈述。

「覆盖」的定义很窄——旧陈述的**全部**信息都已经包含在学生的这段话里，留着它只会重复：
- 学生只是在**补充**（说了新的东西，但没取代旧的）→ 不列
- 旧陈述里有**哪怕一处**信息是学生没说的 → 不列（列了就等于把这条知识删了）
- 同一件事的两种说法 → 列
- 学生换了个说法但**更粗**、丢了细节 → 不列

纪律：
1. **宁少不多**。拿不准就不列。漏列只是留一条重复，多列是删掉一条知识。
2. 学生自己的旧陈述（kind=user）也可以列——他刚说得更好，旧的就该让位。
3. footnote_id 必须**一字不差**地取自下面「陈述」列表里的方括号 id，不许自己编。
4. 一条都没有 → 输出 `[]`。

只输出一个 JSON 数组，不要解释、不要代码围栏、不要任何前后缀：
[{"footnote_id":"xxx-s2","why":"旧陈述只说了 A，学生的理解把 A 和 B 都说了"}]"#;

/// 口述去重·第一步：这段理解覆盖了节点里哪几条已有陈述。
///
/// 与 `organize` **并行**跑（server 里两个线程），所以喂的是**原话**而不是整理稿——
/// 整理是学生在等的那一步，不能因为加了个判定就慢一倍。代价是判定基于原话
/// （信息更全，只可能判多不会判少），多判的部分由学生在确认卡上取消勾选来纠正。
///
/// 返回空 Vec 表示「没有覆盖」或「模型没给出可解析的东西」——**两者都不算错**：
/// 去重是锦上添花，判定失败绝不能连累整理稿（那才是学生真要的）。
pub fn covers(api_key: &str, model: &str, context: &str, words: &str) -> Result<Vec<Cover>, String> {
    let msgs = vec![
        (
            "system".into(),
            format!("{COVER_SYSTEM_PROMPT}\n\n===== 节点现状（判定对象都在这份陈述列表里） =====\n{context}"),
        ),
        ("user".into(), format!("这是我的原话：\n{words}")),
    ];
    let text = call_chat(api_key, model, &msgs, 0.0, 8192, "covers")?;
    Ok(parse_covers(&text))
}

/// 解析覆盖判定结果（纯函数，可单测）。坏格式 → 空 Vec，不炸。
///
/// 容错三件事：① 模型可能带 ```json 围栏或前后废话 → 取第一个 `[` 到最后一个 `]`；
/// ② 可能把 id 写成 `[^xxx-s2]`（图谱里就长这样）→ 剥掉壳；
/// ③ 缺 why → 空串，不影响判定。
pub fn parse_covers(text: &str) -> Vec<Cover> {
    let t = text.trim();
    let json = if t.starts_with('[') && t.ends_with(']') {
        t.to_string()
    } else {
        match (t.find('['), t.rfind(']')) {
            (Some(a), Some(b)) if b > a => t[a..=b].to_string(),
            _ => return Vec::new(),
        }
    };
    let j = match parse_json(&json) {
        Ok(j) => j,
        Err(_) => return Vec::new(),
    };
    let arr = match j.as_arr() {
        Some(a) => a,
        None => return Vec::new(),
    };
    let mut out: Vec<Cover> = Vec::new();
    for it in arr {
        let Some(raw) = it.get("footnote_id").and_then(|v| v.as_str()) else {
            continue;
        };
        let id = raw.trim().trim_start_matches("[^").trim_end_matches(']').trim().to_string();
        if id.is_empty() || out.iter().any(|c| c.footnote_id == id) {
            continue;
        }
        let why = it
            .get("why")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        out.push(Cover { footnote_id: id, why });
    }
    out
}

/// 带 tools 的调用：返回 choices[0].message 的**原样 JSON**（含 tool_calls 时原样回灌用）
/// 与 finish_reason。tools 传空串则不带工具字段。
/// 从响应里取 (prompt, completion, reasoning) 三个 token 数。
/// reasoning 在 completion_tokens_details 里，且**已包含**在 completion_tokens 内——
/// 所以「completion 才 2000，却被 max_tokens 截断」这种事，只有把 reasoning 单列才看得懂。
fn usage_tokens(j: &crate::json_mini::JsonValue) -> (i64, i64, i64) {
    let u = j.get("usage");
    let n = |v: Option<&crate::json_mini::JsonValue>| v.and_then(|x| x.as_i64()).unwrap_or(0);
    (
        n(u.and_then(|x| x.get("prompt_tokens"))),
        n(u.and_then(|x| x.get("completion_tokens"))),
        n(u.and_then(|x| x.get("completion_tokens_details"))
            .and_then(|d| d.get("reasoning_tokens"))),
    )
}

fn call_chat_tools(
    api_key: &str,
    model: &str,
    msgs: &[String],
    temperature: f64,
    max_tokens: i64,
    think: bool,
) -> Result<(crate::json_mini::JsonValue, String), String> {
    // thinking 显式两档都传（不靠「不传=默认开」这种隐含约定：模型/网关换代时
    // 默认值会静默变，而「快答」变回思考是学生察觉不到的）。本机实测网关只认
    // type，enabled 时的 budget_tokens 与 reasoning_effort 全部被忽略（findings 30），
    // 所以这里没有「中等思考」这种档位——只有开和关。
    let body = format!(
        r#"{{"model":"{}","messages":[{}],"temperature":{},"max_tokens":{},"thinking":{{"type":"{}"}},"tools":{TOOLS_JSON}}}"#,
        json_escape(model),
        msgs.join(","),
        temperature,
        max_tokens,
        if think { "enabled" } else { "disabled" }
    );
    let started = std::time::Instant::now();
    let resp = match post_once(api_key, &body) {
        Ok(r) => r,
        Err(e) => {
            crate::obslog::llm("chat", model, started.elapsed().as_millis(), (0, 0, 0), "error", Some(&e));
            return Err(e);
        }
    };
    let text = resp.into_string().map_err(|e| format!("读响应失败: {e}"))?;
    let j = parse_json(&text).map_err(|e| format!("响应 JSON 解析失败: {e}"))?;
    let tok = usage_tokens(&j);
    let choice = j
        .get("choices")
        .and_then(|c| c.as_arr())
        .and_then(|c| c.first())
        .ok_or_else(|| format!("响应缺 choices[0]: {}", &text[..text.len().min(200)]))?;
    let finish = choice
        .get("finish_reason")
        .and_then(|v| v.as_str())
        .unwrap_or_default()
        .to_string();
    // 每次模型调用一行：环节/模型/耗时/tokens(含 reasoning)/finish。
    // reasoning 单列——它算进 max_tokens，不单看就发现不了「输出不长却超配额」
    crate::obslog::llm("chat", model, started.elapsed().as_millis(), tok, &finish, None);
    if finish == "length" {
        // 说明清楚：思考 token 也吃这个配额，所以「输出明明不长」也会被截
        return Err(format!(
            "模型这轮思考 + 回复超过了配额（max_tokens={max_tokens}，思考也算在内）——直接重试一次；还不行就把问题拆小"
        ));
    }
    let msg = choice
        .get("message")
        .cloned()
        .ok_or_else(|| format!("响应缺 message: {}", &text[..text.len().min(200)]))?;
    Ok((msg, finish))
}

/// 共用的 chat/completions 调用：拼 body → post_once（extract 里提取用的同一个）→ 取 content。
/// `phase` 只用于可观测日志（organize/quiz-ask/compare…），让「哪一步慢/哪一步失败」看得见。
fn call_chat(
    api_key: &str,
    model: &str,
    msgs: &[(String, String)],
    temperature: f64,
    max_tokens: i64,
    phase: &str,
) -> Result<String, String> {
    let messages: Vec<String> = msgs
        .iter()
        .map(|(role, content)| {
            format!(
                r#"{{"role":"{}","content":"{}"}}"#,
                json_escape(role),
                json_escape(content)
            )
        })
        .collect();
    let body = format!(
        r#"{{"model":"{}","messages":[{}],"temperature":{},"max_tokens":{}}}"#,
        json_escape(model),
        messages.join(","),
        temperature,
        max_tokens
    );
    let started = std::time::Instant::now();
    let resp = match post_once(api_key, &body) {
        Ok(r) => r,
        Err(e) => {
            crate::obslog::llm(phase, model, started.elapsed().as_millis(), (0, 0, 0), "error", Some(&e));
            return Err(e);
        }
    };
    let text = resp
        .into_string()
        .map_err(|e| format!("读响应失败: {e}"))?;
    let j = parse_json(&text).map_err(|e| format!("响应 JSON 解析失败: {e}"))?;
    let tok = usage_tokens(&j);
    let choice = j
        .get("choices")
        .and_then(|c| c.as_arr())
        .and_then(|c| c.first())
        .ok_or_else(|| format!("响应缺 choices[0]: {}", &text[..text.len().min(200)]))?;
    // finish_reason 记进错误：length=被截断（调大 max_tokens），filter=被拒——
    // 别让「模型没说话」伪装成成功（曾产出空 draft 弹空框）
    let finish = choice
        .get("finish_reason")
        .and_then(|f| f.as_str())
        .unwrap_or("unknown");
    let content = choice
        .get("message")
        .and_then(|m| m.get("content"))
        .and_then(|c| c.as_str())
        .unwrap_or_default();
    // 先落日志再判断空/截断：失败的情况才是真正要留现场的
    crate::obslog::llm(phase, model, started.elapsed().as_millis(), tok, finish, None);
    if content.trim().is_empty() {
        return Err(match finish {
            "length" => format!(
                "模型思考把配额吃满了、正文为空（max_tokens={max_tokens}，思考也算在内）——重试一次，或把输入精简"
            ),
            other => format!("模型返回了空回复（finish_reason={other}），可重试一次"),
        });
    }
    Ok(content.to_string())
}

/// 默认模型跟提取同一个档（P0-1 关账：deepseek-flash @65536）。
/// 8192：实测多轮长输入时推理档会把 2048 吃满、content 落空（弹过空框）——上限放大 + 空回复显式报错双保险。
pub fn default_model() -> &'static str {
    DEFAULT_MODEL
}

/* ── D27 学习目标：AI 起草核心集（AI 先动、人验收——只产草稿，落盘走 /api/goal/save）── */

pub const GOAL_DRAFT_SYSTEM_PROMPT: &str = r#"你是「凝结」的目标规划员。学生给出一个学习目标，你从知识库的节点清单里挑出**与这个目标相关**的节点。
只输出 JSON，不输出任何解释：
{"title":"<给目标起的短名，不超过12个字>","cores":["节点标题","..."]}
规则：
- cores 里的标题必须从节点清单里**逐字**引用，不许改写、缩写
- **宁多勿缺**：可能相关的都挑上（15~40 个）。学生建好目标后会逐节点、逐条目取消勾选把自己不要的剔出去；
  漏一个的成本是他永远不知道库里有这个节点，多一个的成本只是他多点一下
- 只有**明显属于别的领域**的才不挑（例：目标是「学专利布局」，就不要把「学习理论」的节点塞进来）
- 拿不准是否相关，一律挑上"#;

/// AI 起草：目标描述 + 节点清单（title·度数 一行一个）→ (目标短名, 核心节点标题集)
/// 起草要发给模型的两条消息。**PC 与手机共用这一份**——手机端没有 HTTP 客户端，
/// 但提示词与拼法必须一致，否则同一句话在两边挑出的核心集不一样。
pub fn goal_draft_messages(node_digest: &str, description: &str) -> (String, String) {
    (
        GOAL_DRAFT_SYSTEM_PROMPT.to_string(),
        format!(
            "===== 知识库节点清单（标题 · 连接数） =====\n{node_digest}\n\n===== 学习目标 =====\n{description}"
        ),
    )
}

pub fn goal_draft(api_key: &str, model: &str, node_digest: &str, description: &str) -> Result<(String, Vec<String>), String> {
    let (system, user) = goal_draft_messages(node_digest, description);
    let content = call_chat(
        api_key,
        model,
        &[("system".into(), system), ("user".into(), user)],
        0.2,
        16384,
        "goal-draft",
    )?;
    // 模型偶尔裹 ```json 围栏——剥掉再解析（与判卷/比对同款容错）
    let bare = content
        .trim()
        .trim_start_matches("```json")
        .trim_start_matches("```")
        .trim_end_matches("```")
        .trim();
    let j = parse_json(bare).map_err(|e| format!("AI 起草输出不是合法 JSON: {e}（原文片段：{}）", &content[..content.len().min(120)]))?;
    let title = j.get("title").and_then(|v| v.as_str()).unwrap_or_default().to_string();
    let cores: Vec<String> = j
        .get("cores")
        .and_then(|v| v.as_arr())
        .map(|a| a.iter().filter_map(|x| x.as_str().map(String::from)).collect())
        .unwrap_or_default();
    if title.is_empty() || cores.is_empty() {
        return Err("AI 起草结果缺 title 或 cores——可重试一次".into());
    }
    Ok((title, cores))
}

/* ── S85 已有目标的 AI 维护：只增不减，AI 提议、学生勾选后才写盘 ── */

pub const GOAL_MAINTAIN_SYSTEM_PROMPT: &str = r#"你是「凝结」的目标维护员。学生有一个**已经建好的目标**，知识库后来又陆续摄入了新知识。你的工作是从「候选节点」里挑出**应该补进这个目标**的节点，帮它跟上知识库。
只输出 JSON，不输出任何解释：
{"add":["节点标题","..."],"why":"一句话说清你按什么挑的"}
规则：
- add 里的标题必须从候选清单里**逐字**引用，不许改写、缩写、编造；「* 」只是标记，标题本身不含它
- **宁多勿缺，不做相关度筛选**：候选清单是内核按「新摄入优先 → 连接数降序」排好的，你**照着列**
  （最多 60 个），不要替学生判断「这个不属于本目标的领域」「这个可能用不上」——
  · 筛掉一个，他就永远不知道库里有这个节点；多列一个，他只是在目标里多点一下取消勾选
  · 带「* 」的是目标建立之后**新摄入**的知识，必须列入
  · 候选超过 60 个时，优先带「* 」的和连接数高的，其余留给下次
- 已经在目标里的节点**绝不重复建议**；列出来只是让你知道边界
- 只有候选为空时才输出 {"add":[],"why":"…"}；有候选却给出空列表或大量漏列 = 漏报
- 你只做**新增建议**，不要建议删除或移出任何节点
- why 写一句话，说清你按什么排的（例如「新摄入的专利节点优先，其余按连接数」），不要复述清单"#;

/// 维护提示词。**与新建起草分开**：那边要 AI 起名字 + 挑核心集，
/// 这边目标已经存在，只问「还差什么」，而且必须看见「已覆盖」才不会重复建议。
/// PC 与手机共用这一份，同一句话在两端挑出的补充集应该一致。
pub fn goal_maintain_messages(
    goal_title: &str,
    in_goal: &str,
    candidates: &str,
    note: &str,
) -> (String, String) {
    (
        GOAL_MAINTAIN_SYSTEM_PROMPT.to_string(),
        format!(
            "===== 目标 =====\n{goal_title}\n\n===== 已在目标内（不要重复建议） =====\n{in_goal}\n\n===== 候选：目前不在目标内的节点（* = 目标建立之后新摄入；标题 · 连接数） =====\n{candidates}\n\n===== 学生补充说明（可为空） =====\n{note}"
        ),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::node_file::{Citation, Footnote, SourceKind, Statement, Srs};

    fn sample() -> CondenseNode {
        CondenseNode {
            title: "`ref()`".into(),
            status: "候选".into(),
            srs: Srs::fresh(),
                aliases: Vec::new(),
                srs_stmt: std::collections::BTreeMap::new(),
                srs_edge: std::collections::BTreeMap::new(),
            edges: vec![],
            built: vec![],
            statements: vec![Statement {
                text: "`ref()` 接收参数，并将其包裹在一个带有 `.value` 属性的 ref 对象中返回。".into(),
                footnote_id: "ref-s1".into(),
            }],
            footnotes: vec![Footnote {
                id: "ref-s1".into(),
                kind: Some(SourceKind::AiWritten),
                at: Some("2026-10-14T23:43".into()),
                by: Some("deepseek-flash".into()),
                text: String::new(),
                citations: vec![Citation {
                    file: "官方-响应式基础.md".into(),
                    line: 79,
                    quote: "`ref()` 接收参数，并将其包裹在一个带有 `.value` 属性的 ref 对象中返回：".into(),
                }],
                history: vec![],
            }],
        }
    }

    #[test]
    fn 上下文含标题_陈述_依据与行号() {
        let ctx = build_context(&sample(), None, &[]);
        assert!(ctx.contains("节点：`ref()`"), "缺标题");
        assert!(ctx.contains("状态：候选"), "缺状态");
        assert!(ctx.contains("[ref-s1/ai_written]"), "缺 kind（现在带脚注 id，AI 指认删陈述靠它）");

        // D18：判卷输出解析
        let (fb, sug) = parse_suggested("对的部分说得不错。漏了第二点。【评分建议：hard】");
        assert_eq!(sug.as_deref(), Some("hard"));
        assert!(fb.contains("漏了第二点"));
        assert!(!fb.contains("评分建议"), "建议行从 feedback 里剥掉");
        let (_, none) = parse_suggested("没有建议行。");
        assert!(none.is_none());
        let (_, bad) = parse_suggested("【评分建议：easy】");
        assert!(bad.is_none(), "easy 不是合法建议档");
        assert!(ctx.contains("官方-响应式基础.md:79"), "缺 file:line");
        assert!(ctx.contains("包裹在一个带有"), "缺引文原文");
        assert!(!ctx.contains("←"), "无目标时不该有攻克标注");
    }

    #[test]
    fn 多行引文压成一行但内容不改() {
        let mut n = sample();
        n.footnotes[0].citations[0].quote = "第一行\n  第二行\n    第三行".into();
        let ctx = build_context(&n, None, &[]);
        // \n → 一个空格；引文自己的前导空白（缩进）原样留着，一个字不改
        assert!(ctx.contains("第一行   第二行     第三行"), "压行后内容要原样: {ctx}");
        assert!(!ctx.contains("第一行\n"), "上下文里不许留裸换行");
    }

    #[test]
    fn 无边时上下文不出现关系段() {
        let ctx = build_context(&sample(), None, &[]);
        assert!(!ctx.contains("关系："), "没有边就不该有关系段");
    }

    #[test]
    fn 目标陈述被标注_且只标一条() {
        // P1-2b：「用我的话说」带 target 进来，教练焦点集中到这一条
        let mut n = sample();
        n.statements.push(Statement { text: "第二条，无关背景。".into(), footnote_id: "ref-s2".into() });
        n.footnotes.push(Footnote {
            id: "ref-s2".into(),
            kind: Some(SourceKind::AiInferred),
            at: None,
            by: None,
            text: String::new(),
            citations: vec![],
            history: vec![],
        });
        let ctx = build_context(&n, Some("ref-s2"), &[]);
        let marked: Vec<&str> = ctx.lines().filter(|l| l.contains("← 学生正在攻克")).collect();
        assert_eq!(marked.len(), 1, "只能标一条: {ctx}");
        assert!(marked[0].contains("第二条，无关背景。"), "标的是目标那条: {ctx}");
    }

#[test]
    fn 入边进上下文_带源节点与提案提示() {
    // qql2 2026-10-21：矛盾边双向——站在目标节点也得看得见那条边
    let mut n = sample();
    n.edges.clear(); // 出边为空，只有入边
    let incoming = vec![
        ("Style 绑定".to_string(), "Contradicts".to_string(), "厂商前缀行为相左".to_string()),
    ];
    let ctx = build_context(&n, None, &incoming);
    assert!(ctx.contains("被指向的关系"), "入边段要有: {ctx}");
    assert!(ctx.contains("Style 绑定 → Contradicts → 本节点"), "源节点+类型+说明都在: {ctx}");
    assert!(ctx.contains("title 一律填边的源节点"), "提案 title 规则要写清，不然目标端提案落空: {ctx}");
}

    #[test]
    fn 无入边不渲染该段() {
    let ctx = build_context(&sample(), None, &[]);
    assert!(!ctx.contains("被指向的关系"));
}

    #[test]
    fn 目标id不存在_不标注也不报错() {
        // 前端传错 id 不该让整轮对话失败——顶多没焦点
        let ctx = build_context(&sample(), Some("不存在的-id"), &[]);
        assert!(!ctx.contains("←"), "id 对不上就不标: {ctx}");
    }
}

#[cfg(test)]
mod parse_covers_tests {
    use super::{parse_covers, Cover};

    #[test]
    fn 干净数组_正常解析() {
        let got = parse_covers(
            r#"[{"footnote_id":"n-s2","why":"旧陈述只说了 A"},{"footnote_id":"n-s5","why":"同一件事"}]"#,
        );
        assert_eq!(got.len(), 2);
        assert_eq!(got[0].footnote_id, "n-s2");
        assert_eq!(got[1].why, "同一件事");
    }

    #[test]
    fn 带围栏和前后废话_也能抠出来() {
        let got = parse_covers(
            "我看了一下：\n```json\n[{\"footnote_id\":\"n-s2\",\"why\":\"x\"}]\n```\n就这一条。",
        );
        assert_eq!(got, vec![Cover { footnote_id: "n-s2".into(), why: "x".into() }]);
    }

    #[test]
    fn 把id写成脚注标记_剥掉壳() {
        let got = parse_covers(r#"[{"footnote_id":"[^n-s2]","why":""}]"#);
        assert_eq!(got[0].footnote_id, "n-s2");
        assert_eq!(got[0].why, "");
    }

    #[test]
    fn 空数组_坏格式_非数组_都是空() {
        assert!(parse_covers("[]").is_empty());
        assert!(parse_covers("没有覆盖到任何一条。").is_empty());
        assert!(parse_covers(r#"{"footnote_id":"n-s2"}"#).is_empty());
        assert!(parse_covers("").is_empty());
        // 缺 footnote_id 的条目丢弃，其余照收
        let got = parse_covers(r#"[{"why":"没给 id"},{"footnote_id":"n-s3","why":"y"}]"#);
        assert_eq!(got.len(), 1);
        assert_eq!(got[0].footnote_id, "n-s3");
    }

    #[test]
    fn 重复id去重() {
        let got = parse_covers(
            r#"[{"footnote_id":"n-s2","why":"a"},{"footnote_id":"n-s2","why":"b"}]"#,
        );
        assert_eq!(got.len(), 1);
    }
}

#[cfg(test)]
mod goal_maintain_tests {
    use super::*;

    #[test]
    fn 维护提示词带两段清单和只增纪律() {
        let (s, u) = goal_maintain_messages(
            "搞懂渲染管线",
            "编码 · 3 条",
            "* 图像追踪 · 7\n旧概念 · 2",
            "这次想补图像追踪",
        );
        assert!(s.contains("只做**新增建议**"), "只增不减是用户裁决，必须写进提示词");
        assert!(s.contains("逐字"), "不许编造标题");
        assert!(s.contains("绝不重复建议"));
        assert!(u.contains("===== 目标 ====="));
        assert!(u.contains("搞懂渲染管线"));
        assert!(u.contains("已在目标内"));
        assert!(u.contains("候选"));
        assert!(u.contains("图像追踪"));
        assert!(u.contains("这次想补图像追踪"));
        // 与新建起草的提示词必须真的不同：那边要起名字，这边不许
        assert!(!s.contains("给目标起的短名"));
    }

    /// S196 用户裁定：**宁多勿缺**。漏一个节点，学生永远不知道库里有它；
    /// 多一个，他只是在目标里多点一下取消勾选。这条口径不许被悄悄改回「宁缺毋滥」。
    #[test]
    fn 起草与补目标都是宁多勿缺() {
        for (name, s) in [
            ("起草", GOAL_DRAFT_SYSTEM_PROMPT),
            ("补目标", GOAL_MAINTAIN_SYSTEM_PROMPT),
        ] {
            assert!(s.contains("宁多勿缺"), "{name}：口径必须是宁多勿缺");
            assert!(!s.contains("宁缺毋滥"), "{name}：不许残留宁缺毋滥");
            // 理由要写给模型看：学生靠「取消勾选」收口，所以多报是有出口的
            assert!(
                s.contains("取消勾选") || s.contains("剔"),
                "{name}：必须说明多报的收口方式（学生逐条剔除）"
            );
        }
        // 补目标的特有口径：新摄入的节点只要不明显跑题就该列上
        assert!(GOAL_MAINTAIN_SYSTEM_PROMPT.contains("新摄入"));
    }
}
