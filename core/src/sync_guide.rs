//! 微力同步的配置指引 —— **两端共用一份文案**。
//!
//! 为什么放内核：这是一段「教用户做什么」的文字，PC 与手机必须说的是同一件事。
//! 各写一份的下场是——手机说「选 Documents/Condense」，Web 说「选 data/nodes」，
//! 用户照着做，同步出来的目录层级不对，第一次同步就把两端的库对错层。
//!
//! 这里只放**内容与结构**，不掺渲染：两端各自决定用卡片还是对话框展示。

/// 在哪一端看这份指引（决定先说哪边的目录）。
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Platform {
    Phone,
    Desktop,
}

/// 一个步骤。`body` 用 String，因为里面要塞平台专有的路径。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GuideStep {
    pub title: &'static str,
    pub body: String,
}

/// 整篇指引。
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncGuide {
    pub intro: &'static str,
    pub steps: Vec<GuideStep>,
    pub cautions: Vec<&'static str>,
}

/// 手机上要选的那个目录（相对内部存储）。
pub const PHONE_ROOT_HINT: &str = "内部存储/Documents/Condense";

/// PC 上要选的那个目录（相对项目根）。
pub const PC_ROOT_HINT: &str = "condense/data";

pub fn guide(platform: Platform) -> SyncGuide {
    let pick_step = match platform {
        Platform::Phone => GuideStep {
            title: "先在手机上添加目录",
            body: format!(
                "微力同步 → 右上角「+」→ 标准文件夹 → 选 {PHONE_ROOT_HINT}。\n\
                 这是「库的根」（里面只有一个 repos/），不要选到 nodes 那一层——\
                 选错了新建的库同步不过去。"
            ),
        },
        Platform::Desktop => GuideStep {
            title: "先在电脑上添加目录",
            body: format!(
                "微力同步 → 添加文件夹 → 选项目里的 {PC_ROOT_HINT}。\n\
                 这是「库的根」（里面只有一个 repos/），不要选到 nodes 那一层——\
                 选错了新建的库同步不过去。"
            ),
        },
    };
    let pair_step = match platform {
        Platform::Phone => GuideStep {
            title: "再在电脑上配对",
            body: "手机上点刚加的文件夹 → 生成「同步密钥」（或二维码），\
                   电脑端「输入密钥」填进去。电脑接受后开始同步。"
                .into(),
        },
        Platform::Desktop => GuideStep {
            title: "再用手机配对",
            body: "电脑上点刚加的文件夹 → 生成「同步密钥」（或二维码），\
                   手机端「输入密钥」填进去。手机接受后开始同步。"
                .into(),
        },
    };

    SyncGuide {
        intro: "手机和电脑用同一个同步工具（微力同步）把知识库目录连起来：\
                两端改的是同一批文件，不用导出导入。",
        steps: vec![
            GuideStep {
                title: "两端都装微力同步",
                body: "电脑装微力同步（verysync）客户端，手机装同名 App。\
                       两端都打开、都允许访问存储。"
                    .into(),
            },
            pick_step,
            pair_step,
            GuideStep {
                title: "等第一次同步跑完",
                body: "首次是全量复制（几百个文件），看着进度跑完再动手改内容。\
                       这期间不要在两端同时编辑同一个节点——那是冲突副本的主要来源。"
                    .into(),
            },
            GuideStep {
                title: "核对目录层级",
                body: "同步完成后两端应该是同一个形状：根目录下只有一个 repos/，\
                       里面是 default/ 和其它库。\n\
                       如果某一端的根上还躺着 nodes/ 或 raw/，说明选错了层级，重新选根目录。"
                    .into(),
            },
        ],
        cautions: vec![
            "同步的是「库的根」：电脑的 condense/data ↔ 手机的 Documents/Condense。\
             两端内容一致，换库不用改同步设置。",
            "两端同时改同一个条目会产生冲突副本（文件名带 sync-conflict）。\
             在「知识库」页能看到并处理，不要直接手删副本。",
            "手机端要把微力同步设成「允许后台运行 / 不受电池优化限制」，\
             否则熄屏一会儿就停，改动看起来「没传过去」。",
            "建议在微力同步里忽略：`**/.sync`、`**/.stfolder`、`**/backup/`\
             （backup 是写盘前的备份，同步它是白占空间）。",
            "也可以设成单向：手机端「仅接收」就不会误改，代价是手机上写的改动传不回去。",
        ],
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn 指引两端说的是同一件事_只是先讲哪边不同() {
        let phone = guide(Platform::Phone);
        let desktop = guide(Platform::Desktop);
        assert_eq!(phone.steps.len(), desktop.steps.len());
        assert_eq!(phone.cautions, desktop.cautions, "注意事项必须一样");
        // 第一个「选目录」步骤的标题要跟着端走
        assert!(phone.steps[1].title.contains("手机"));
        assert!(desktop.steps[1].title.contains("电脑"));
        // 路径提示必须都在
        assert!(phone.steps[1].body.contains(PHONE_ROOT_HINT));
        assert!(desktop.steps[1].body.contains(PC_ROOT_HINT));
    }

    #[test]
    fn 每个步骤都有正文_不出现空壳() {
        for p in [Platform::Phone, Platform::Desktop] {
            for s in guide(p).steps {
                assert!(!s.title.is_empty());
                assert!(s.body.trim().len() > 10, "步骤「{}」正文太短", s.title);
            }
        }
    }
}
