//! The preview has its own read-only allowlist. Android's global tool registry
//! can read other displays, access files and issue network requests, so it must
//! never receive arbitrary model calls from this reducer.
use aries_core::{Action, Observation};

#[derive(Clone, Copy)]
pub enum Query {
    CurrentPackage,
    PageInfo,
}

impl Query {
    pub fn parse(action: &Action) -> Result<Self, &'static str> {
        if action
            .fields
            .keys()
            .any(|key| !matches!(key.as_str(), "name" | "desc" | "description"))
        {
            return Err("未注册的工具或参数，不能请求网址或指定其他目标");
        }
        match action.field("name") {
            "get_current_package" => Ok(Self::CurrentPackage),
            "get_page_info" => Ok(Self::PageInfo),
            _ => Err("工具未注册，请改用提示中列出的能力"),
        }
    }

    pub fn confirmation(self, package: &str) -> String {
        let scope = match self {
            Self::CurrentPackage => "当前应用的包名",
            Self::PageInfo => "当前页面的包名、尺寸和可见元素数量",
        };
        format!("允许本次工具查询 {package} 的{scope}并返回给模型？")
    }

    pub fn result(self, obs: &Observation) -> String {
        match self {
            Self::CurrentPackage => format!("get_current_package 返回：{}", obs.package),
            Self::PageInfo => format!(
                "get_page_info 返回：{}，{}×{}，{} 个可见元素",
                obs.package,
                obs.width,
                obs.height,
                obs.targets.len()
            ),
        }
    }
}
