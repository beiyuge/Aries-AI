//! The Android vault owns encrypted key material. This reducer only ever sees
//! random handles and labels, and never chooses an alternate key after a failure.
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::collections::{BTreeMap, HashSet};

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub struct Registry {
    revision: u64,
    selected: String,
    services: Vec<Service>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Service {
    id: String,
    name: String,
    endpoint: String,
    model: String,
    #[serde(default, rename = "enabledModels")]
    enabled: Vec<String>,
    // Inactive keys may have different entitlements on the same endpoint.
    // Store only their model IDs, with the last selection first.
    #[serde(
        default,
        rename = "inactiveModels",
        skip_serializing_if = "BTreeMap::is_empty"
    )]
    inactive: BTreeMap<String, Vec<String>>,
    active: String,
    keys: Vec<Key>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Key {
    id: String,
    name: String,
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "snake_case", deny_unknown_fields)]
enum Edit {
    Select {
        id: String,
    },
    Create {
        id: String,
        name: String,
        endpoint: String,
        model: String,
        key: Option<Key>,
    },
    Update {
        name: String,
        endpoint: String,
    },
    Remove,
    SaveKey {
        previous: Option<String>,
        key: Key,
    },
    SelectKey {
        id: String,
    },
    RemoveKey {
        id: String,
    },
    SetModel {
        model: String,
    },
    SetEnabledModels {
        models: Vec<String>,
    },
    ActivateModel {
        id: String,
        model: String,
    },
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Change {
    registry: Registry,
    edit: Edit,
}

fn valid_id(s: &str) -> bool {
    !s.is_empty() && s.len() <= 64 && s.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'-')
}

fn text(s: &str, limit: usize) -> bool {
    !s.is_empty() && s.trim() == s && s.chars().count() <= limit && !s.chars().any(char::is_control)
}

fn model_id(s: &str) -> bool {
    text(s, 256)
        && !s.contains([
            '<', '>', '\u{202e}', '\u{2066}', '\u{2067}', '\u{2068}', '\u{2069}',
        ])
}

fn valid_list(items: &[String]) -> bool {
    let mut ids = HashSet::new();
    items.len() <= 2048 && items.iter().all(|id| model_id(id) && ids.insert(id))
}

impl Service {
    fn valid_models(&self) -> bool {
        valid_list(&self.enabled)
            && (self.model.is_empty() && self.enabled.is_empty()
                || self.enabled.contains(&self.model))
            && self.inactive.iter().all(|(key, models)| {
                *key != self.active && self.keys.iter().any(|k| k.id == *key) && valid_list(models)
            })
    }

    fn activate_key(&mut self, id: String) {
        if self.active == id {
            return;
        }
        if !self.active.is_empty() && !self.enabled.is_empty() {
            let mut models = std::mem::take(&mut self.enabled);
            models.retain(|item| item != &self.model);
            models.insert(0, std::mem::take(&mut self.model));
            self.inactive.insert(self.active.clone(), models);
        }
        if let Some(models) = self.inactive.remove(&id) {
            self.model = models.first().cloned().unwrap_or_default();
            self.enabled = models;
        }
        self.active = id;
    }

    // A legacy service's active ID is the only model the user has chosen.
    // A subsequent discovery must never silently enable the whole directory.
    fn migrate(&mut self) {
        if self.enabled.is_empty() && !self.model.is_empty() {
            self.enabled.push(self.model.clone());
        }
    }
}

impl Registry {
    fn valid(&self) -> bool {
        let mut ids = HashSet::from(["local", "aries"]);
        let mut names = HashSet::new();
        self.services.len() <= 64
            && self.services.iter().all(|s| {
                let mut labels = HashSet::new();
                valid_id(&s.id)
                    && ids.insert(&s.id)
                    && text(&s.name, 64)
                    && names.insert(s.name.to_lowercase())
                    && ((s.endpoint.is_empty() && s.id == "legacy-custom")
                        || (text(&s.endpoint, 2048)
                            && (s.endpoint.starts_with("https://")
                                || s.endpoint.starts_with("http://"))))
                    && !s.endpoint.contains(['?', '#', '@'])
                    && s.valid_models()
                    && s.keys.len() <= 64
                    && s.keys.iter().all(|key| {
                        valid_id(&key.id)
                            && ids.insert(&key.id)
                            && text(&key.name, 64)
                            && labels.insert(key.name.to_lowercase())
                    })
                    && (s.active.is_empty() || s.keys.iter().any(|k| k.id == s.active))
            })
            && self.services.iter().any(|s| s.id == "official")
            && (matches!(self.selected.as_str(), "aries" | "local")
                || self.services.iter().any(|s| s.id == self.selected))
    }

    fn current(&mut self) -> Option<&mut Service> {
        self.services.iter_mut().find(|s| s.id == self.selected)
    }
}

impl Change {
    pub fn apply(self) -> Option<Registry> {
        let mut r = self.registry;
        for service in &mut r.services {
            service.migrate();
        }
        if !r.valid() {
            return None;
        }
        match self.edit {
            Edit::Select { id } => r.selected = id,
            Edit::Create {
                id,
                name,
                endpoint,
                model,
                key,
            } => {
                r.selected.clone_from(&id);
                r.services.push(Service {
                    id,
                    name,
                    endpoint,
                    enabled: if model.is_empty() {
                        Vec::new()
                    } else {
                        vec![model.clone()]
                    },
                    model,
                    inactive: BTreeMap::new(),
                    active: key.as_ref().map(|k| k.id.clone()).unwrap_or_default(),
                    keys: key.into_iter().collect(),
                });
            }
            Edit::Update { name, endpoint } => {
                let s = r.current()?;
                // Changing an endpoint can never transfer existing credentials, even
                // between two paths on a shared gateway.
                if s.id == "official" || (s.endpoint != endpoint && !s.keys.is_empty()) {
                    return None;
                }
                s.name = name;
                if s.endpoint != endpoint {
                    s.endpoint = endpoint;
                    s.model.clear();
                    s.enabled.clear();
                }
            }
            Edit::Remove => {
                if r.current()?.id == "official" {
                    return None;
                }
                r.services.retain(|s| s.id != r.selected);
                r.selected = "official".into();
            }
            Edit::SaveKey { previous, key } => {
                let s = r.current()?;
                if let Some(old) = previous {
                    let target = s.keys.iter_mut().find(|k| k.id == old)?;
                    if old != key.id {
                        s.inactive.remove(&old);
                        if s.active == old {
                            s.active.clone_from(&key.id);
                            s.model.clear();
                            s.enabled.clear();
                        }
                    }
                    *target = key;
                } else {
                    s.activate_key(key.id.clone());
                    s.keys.push(key);
                }
            }
            Edit::SelectKey { id } => {
                if id.is_empty() {
                    return None;
                }
                r.current()?.activate_key(id);
            }
            Edit::RemoveKey { id } => {
                let s = r.current()?;
                let index = s.keys.iter().position(|k| k.id == id)?;
                s.keys.remove(index);
                s.inactive.remove(&id);
                if s.active == id {
                    s.active.clear();
                    s.model.clear();
                    s.enabled.clear();
                }
            }
            Edit::SetModel { model } => {
                if !model_id(&model) {
                    return None;
                }
                let service = r.current()?;
                if !service.enabled.contains(&model) {
                    service.enabled.push(model.clone());
                }
                service.model = model;
            }
            Edit::SetEnabledModels { models } => {
                let service = r.current()?;
                if !models.contains(&service.model) {
                    service.model = models.first().cloned().unwrap_or_default();
                }
                service.enabled = models;
            }
            Edit::ActivateModel { id, model } => {
                let service = r.services.iter_mut().find(|s| s.id == id)?;
                if service.active.is_empty()
                    || service.endpoint.is_empty()
                    || !service.enabled.contains(&model)
                {
                    return None;
                }
                service.model = model;
                r.selected = id;
            }
        }
        r.revision = r.revision.checked_add(1)?;
        r.valid().then_some(r)
    }
}

/// A listing is discovery, not proof of chat, vision or tool access. Preserve the
/// provider's order, and never pass arbitrary diagnostics to the display layer.
pub fn discover(raw: &str) -> Option<Vec<String>> {
    if raw.len() > 2 * 1024 * 1024 {
        return None;
    }
    let root: Value = serde_json::from_str(raw).ok()?;
    if root.get("error").is_some_and(|e| !e.is_null()) {
        return None;
    }
    let items = root
        .get("data")
        .or_else(|| root.get("models"))
        .unwrap_or(&root)
        .as_array()?;
    let mut seen = HashSet::new();
    Some(
        items
            .iter()
            .filter_map(|item| {
                if item.get("enabled") == Some(&Value::Bool(false))
                    || item.get("available") == Some(&Value::Bool(false))
                    || item.get("deleted") == Some(&Value::Bool(true))
                    || matches!(
                        item.get("status").and_then(Value::as_str),
                        Some("disabled" | "offline" | "deleted")
                    )
                {
                    return None;
                }
                let id = item
                    .as_str()
                    .or_else(|| {
                        ["id", "model", "name"]
                            .iter()
                            .find_map(|key| item.get(key)?.as_str())
                    })?
                    .trim();
                (model_id(id) && seen.insert(id)).then(|| id.to_owned())
            })
            .take(2048)
            .collect(),
    )
}
