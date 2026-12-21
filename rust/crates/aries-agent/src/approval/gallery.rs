//! Minimal facts for reviewing photos. No filenames, coordinates, unrelated
//! labels or screenshots are included in the reviewer's request.
use aries_core::{Control, Observation};
use serde_json::{Value, json};

fn gallery(o: &Observation, user: &str) -> bool {
    let user = user.to_ascii_lowercase();
    !o.window_key.is_empty()
        && matches!(
            o.package.as_str(),
            "com.android.gallery3d"
                | "com.google.android.apps.photos"
                | "com.google.android.apps.photosgo"
                | "com.miui.gallery"
                | "com.oplus.gallery"
                | "com.coloros.gallery3d"
                | "com.huawei.photos"
                | "com.honor.photos"
                | "com.sec.android.gallery3d"
                | "com.vivo.gallery"
        )
        && [
            "相册", "图库", "照片", "图片", "截图", "gallery", "photo", "picture", "image",
        ]
        .iter()
        .any(|word| user.contains(word))
}

fn tile(o: &Observation, node: &Control) -> Option<[i32; 4]> {
    let bounds @ [left, top, right, bottom] = node.bounds?;
    if !node.clickable
        || node.editable
        || node.disabled
        || node.checked.is_some()
        || node.selected
        || left < 0
        || top < 0
        || right > o.width as i32
        || bottom > o.height as i32
    {
        return None;
    }
    let (w, h) = (right.checked_sub(left)?, bottom.checked_sub(top)?);
    let width = o.width as i32;
    // Exclude toolbar icons, full-width rows and narrow handles.
    (w > 0 && h > 0 && w >= width / 7 && w <= width / 2 && w.abs_diff(h) <= (w / 4) as u32)
        .then_some(bounds)
}

pub(super) fn thumbnail(o: &Observation, user: &str, id: &str, label: &str) -> Option<Value> {
    if !gallery(o, user) || label.len() > 512 {
        return None;
    }
    // Long timestamps are common in media descriptions. Never forward the
    // actual label, and still reject risky words and secret markers in it.
    if !safe_description(label) {
        return None;
    }
    let node = o.controls.get(id)?;
    let [left, top, right, bottom] = tile(o, node)?;
    let mut index = 1;
    let mut count = 0;
    let mut same_row = false;
    for (other_id, other) in &o.controls {
        let Some([x, y, r, b]) = tile(o, other) else {
            continue;
        };
        if (r - x).abs_diff(right - left) > 4 || (b - y).abs_diff(bottom - top) > 4 {
            continue;
        }
        if other_id != id && x < right && r > left && y < bottom && b > top {
            return None;
        }
        same_row |= other_id != id && y == top;
        index += usize::from((y, x) < (top, left));
        count += 1;
    }
    // Some ROMs expose thumbnails as generic clickable containers. Require
    // a matching sibling in the same grid row and a media-like or empty label.
    if node.role != "图片"
        && !(same_row
            && (label.trim().is_empty()
                || [
                    "照片", "图片", "截图", ".jpg", ".png", ".jpeg", ".webp", "photo", "image",
                ]
                .iter()
                .any(|s| label.to_ascii_lowercase().contains(s))))
    {
        return None;
    }
    Some(json!({"control":"image_thumbnail","visible_index":index,"visible_count":count}))
}

pub(super) fn safe_description(label: &str) -> bool {
    let masked = label.replace(|c: char| c.is_ascii_digit(), "#");
    label.len() <= 512
        && (masked.trim().is_empty()
            || (super::clean(&masked, 512) && aries_policy::reviewable(&masked)))
}

pub(super) fn viewer(o: &Observation, user: &str, node: &Control) -> bool {
    node.role == "图片"
        && !node.editable
        && node.checked.is_none()
        && gallery(o, user)
        && node.bounds.is_some_and(|[l, t, r, b]| {
            r.abs_diff(l) >= o.width - o.width / 4 && b.abs_diff(t) >= o.height / 3
        })
}
