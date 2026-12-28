//! Resolve only the target of a launch. The installed app inventory stays on
//! the device. A pinned alias can never fall back to a look-alike label.
use serde::Serialize;
use std::collections::HashMap;
use std::sync::LazyLock;

const ALIASES: &str = include_str!("app_aliases.tsv");
static PACKAGES: LazyLock<HashMap<&str, &str>> = LazyLock::new(|| {
    ALIASES
        .lines()
        .filter_map(|line| line.split_once('\t'))
        .flat_map(|(package, names)| names.split('\t').map(move |name| (name, package)))
        .collect()
});

#[derive(Clone, Debug, PartialEq, Eq, Serialize)]
#[serde(tag = "kind", rename_all = "snake_case")]
pub enum LaunchTarget {
    Package {
        app: String,
    },
    Clock {
        app: String,
    },
    Label {
        app: String,
        #[serde(skip_serializing_if = "Option::is_none")]
        pin: Option<&'static str>,
    },
}

/// A lookup target is one literal name in the displayed instruction. No intents,
/// URI schemes, implicit destinations, hidden lines or action sequences.
pub fn inspection_target(goal: &str, app: &str) -> bool {
    let name = app.trim();
    !name.is_empty()
        && name == app
        && name.chars().count() <= 120
        && name
            .chars()
            .all(|ch| ch.is_alphanumeric() || " .·_-+&()（）".contains(ch))
        && name.chars().any(char::is_alphanumeric)
        && mentions_app(&goal.to_lowercase(), &name.to_lowercase())
}

/// Match an alias already present in the user's request to the observed
/// package. Never use an app's self-declared name as proof of identity.
pub fn requested_alias(package: &str, request: &str) -> Option<&'static str> {
    let (_, names) = ALIASES
        .lines()
        .filter_map(|line| line.split_once('\t'))
        .find(|(id, _)| *id == package)?;
    let request = request.to_lowercase();
    names
        .split('\t')
        .filter(|name| mentions_app(&request, name))
        .max_by_key(|name| name.len())
}

// Do not open one app because its short name occurs inside a different
// registered label (e.g. 微信读书) or a longer package identifier.
fn mentions_app(goal: &str, app: &str) -> bool {
    let word = |c: char| c.is_ascii_alphanumeric() || c == '_';
    goal.match_indices(app).any(|(start, _)| {
        let before = &goal[..start];
        let after = &goal[start + app.len()..];
        // A full stop is punctuation unless it continues an identifier.
        !(app.starts_with(word) && before.strip_suffix('.').unwrap_or(before).ends_with(word)
            || app.ends_with(word) && after.strip_prefix('.').unwrap_or(after).starts_with(word)
            || PACKAGES.iter().any(|(alias, id)| {
                alias.len() > app.len()
                    && PACKAGES.get(app) != Some(id)
                    && alias.match_indices(app).any(|(offset, _)| {
                        start
                            .checked_sub(offset)
                            .and_then(|n| goal.get(n..))
                            .is_some_and(|tail| tail.starts_with(alias))
                    })
            }))
    })
}

fn package_id(value: &str) -> bool {
    value.starts_with(|c: char| c.is_ascii_alphabetic())
        && value.contains('.')
        && value.split('.').all(|part| {
            !part.is_empty() && part.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'_')
        })
}

impl From<&str> for LaunchTarget {
    fn from(value: &str) -> Self {
        let name = value.trim();
        let app = name.to_owned();
        let key = name.to_lowercase();
        let pin = PACKAGES.get(key.as_str()).copied();
        if pin.is_none() && package_id(name) {
            return Self::Package { app };
        }
        if pin == Some("com.android.deskclock") || key == "闹钟" {
            // Ask the platform for its trusted clock, including OEM variants.
            return Self::Clock { app };
        }
        Self::Label { app, pin }
    }
}

impl LaunchTarget {
    pub fn accepts(&self, package: &str) -> bool {
        package_id(package)
            && match self {
                Self::Package { app } => app == package,
                Self::Clock { .. } => true, // Android verifies FLAG_SYSTEM and the alarm intent.
                Self::Label { app, pin } => !app.is_empty() && pin.is_none_or(|id| id == package),
            }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn review_alias_binds_the_foreground_package_and_respects_longer_names() {
        assert_eq!(
            requested_alias("com.android.chrome", "去 Chrome 看"),
            Some("chrome")
        );
        assert_eq!(
            requested_alias("com.sankuai.meituan", "看美团首页"),
            Some("美团")
        );
        assert_eq!(requested_alias("com.tencent.mm", "打开微信读书"), None);
        assert_eq!(requested_alias("other.app", "打开美团"), None);
    }

    #[test]
    fn aliases_are_normalized_unambiguous_and_addressable() {
        let mut count = 0;
        for line in ALIASES.lines() {
            let (id, aliases) = line.split_once('\t').unwrap();
            assert!(package_id(id), "{id}");
            for alias in aliases.split('\t') {
                assert_eq!(alias, alias.trim().to_lowercase());
                assert!(!alias.is_empty());
                assert!(LaunchTarget::from(alias).accepts(id), "{alias}: {id}");
                count += 1;
            }
        }
        assert_eq!(count, PACKAGES.len());
    }

    #[test]
    fn aliases_preserve_package_case_and_never_use_substring_matches() {
        for (name, id) in [
            (" 支付宝 ", "com.eg.android.AlipayGphone"),
            ("WeCHAT", "com.tencent.mm"),
            ("微信读书", "com.tencent.weread"),
            ("移动云手机", "com.cmcc.pocophone"),
            ("移动云", "com.chinamobile.cmcccloud"),
            ("com.Example.reader", "com.Example.reader"),
        ] {
            let q = LaunchTarget::from(name);
            assert!(q.accepts(id));
            assert!(!q.accepts("other.reader"));
        }
        let q = LaunchTarget::from("微信读");
        assert!(matches!(q, LaunchTarget::Label { pin: None, .. }));
        assert!(!q.accepts("bad package"));
        assert!(!q.accepts(""));
        assert!(!q.accepts("reader..bad"));
        assert!(!LaunchTarget::from(" ").accepts("com.example.reader"));
    }

    #[test]
    fn inspection_requires_a_literal_app_and_never_a_different_alias_or_partial_package() {
        for (goal, app) in [
            ("打开美团外卖", "美团"),
            ("打开微信读书", "微信"),
            ("打开x.com.shop", "com.shop"),
            ("打开com.shop.plus", "com.shop"),
            ("打开美团单车", "美团"),
            ("打开app://美团", "app://美团"),
            ("打开美团", "美团\n"),
            ("打开美团", ""),
        ] {
            assert!(!inspection_target(goal, app), "{goal} {app}");
        }
        for (goal, app) in [
            ("打开美团看看首页", "美团"),
            ("打开美团外卖", "美团外卖"),
            ("看看微信，别打开微信读书", "微信"),
            ("Open WeChat for me", "wechat"),
            ("Open WeChat.", "WeChat"),
            ("打开com.ai.phoneagent.test", "com.ai.phoneagent.test"),
        ] {
            assert!(inspection_target(goal, app), "{goal} {app}");
        }
    }

    #[test]
    fn clock_names_use_android_but_explicit_package_stays_pinned() {
        for name in ["时钟", "闹钟", "CLOCK"] {
            let q = LaunchTarget::from(name);
            assert!(matches!(q, LaunchTarget::Clock { .. }));
            assert!(q.accepts("com.google.android.deskclock"));
        }
        assert!(
            !LaunchTarget::from("com.android.deskclock").accepts("com.google.android.deskclock")
        );
    }
}
