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
