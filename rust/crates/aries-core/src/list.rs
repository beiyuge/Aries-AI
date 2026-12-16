//! List IDs and row/column numbers start at 1. Unknown dimensions and indices are 0.
//! The host alone converts collection metadata and action arguments to Android indices.
use crate::gesture::Scroll;
use serde::{Deserialize, Serialize};

#[derive(Debug, Default, Clone, Deserialize, PartialEq, Eq)]
#[serde(default, rename_all = "camelCase")]
pub struct ListInfo {
    /// Opaque, window-scoped identity. The index in the list array is frame-local.
    pub key: String,
    pub bounds: [u32; 4],
    pub rows: u32,
    pub columns: u32,
    pub can_position: bool,
    pub up: bool,
    pub down: bool,
    pub visible: Vec<ListItem>,
}

impl ListInfo {
    pub fn range(&self) -> Option<(u32, u32)> {
        let mut rows = self.visible.iter().map(|i| i.row).filter(|&n| n > 0);
        let first = rows.next()?;
        Some(rows.fold((first, first), |(lo, hi), n| (lo.min(n), hi.max(n))))
    }
}

#[derive(Debug, Default, Clone, Deserialize, PartialEq, Eq, Hash)]
#[serde(default)]
pub struct ListItem {
    pub row: u32,
    pub column: u32,
    pub label: String,
    pub top: i32,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct ListPlan {
    pub id: u32,
    pub key: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub direction: Option<Scroll>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub position: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub column: Option<u32>,
}
