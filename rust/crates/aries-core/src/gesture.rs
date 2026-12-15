//! Device coordinates and durations for the observation used for authorization.
//! Every Android transport uses the same pixel grid, including text focus checks.
use crate::Action;
use serde::Serialize;

#[derive(Clone, Copy, Debug, Serialize, PartialEq, Eq)]
pub struct Pixel {
    pub x: u32,
    pub y: u32,
}

impl Pixel {
    pub fn plan(raw: &str, width: u32, height: u32) -> Result<Self, &'static str> {
        Self::project(point(raw).ok_or("坐标无效")?, width, height)
    }

    fn project((x, y): (f32, f32), width: u32, height: u32) -> Result<Self, &'static str> {
        if width == 0 || height == 0 || width > i32::MAX as u32 || height > i32::MAX as u32 {
            return Err("缺少有效屏幕尺寸");
        }
        let pixel = |value: f32, size: u32| ((value * size as f32 / 1000.0) as u32).min(size - 1);
        Ok(Pixel {
            x: pixel(x, width),
            y: pixel(y, height),
        })
    }
}

#[derive(Clone, Copy, Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum Scroll {
    Down,
    Up,
}

#[derive(Clone, Copy, Debug, Serialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct Swipe {
    pub start_x: u32,
    pub start_y: u32,
    pub end_x: u32,
    pub end_y: u32,
    pub duration_ms: u64,
    /// Only ordinary vertical browsing can prefer a semantic scroll action.
    pub scroll: Option<Scroll>,
}

pub fn point(s: &str) -> Option<(f32, f32)> {
    let (x, y) = s.split_once(',')?;
    let coordinate = |raw: &str| {
        raw.trim()
            .parse::<f32>()
            .ok()
            .filter(|v| (0.0..=1000.0).contains(v))
    };
    Some((coordinate(x)?, coordinate(y)?))
}

fn duration(s: &str) -> Option<u64> {
    let raw = s.trim();
    let ms = if let Some(seconds) = raw.strip_suffix('s').filter(|_| !raw.ends_with("ms")) {
        let n = seconds.trim().parse::<f64>().ok()?;
        if !n.is_finite() || !(0.001..=5.0).contains(&n) {
            return None;
        }
        (n * 1000.0).round() as u64
    } else {
        raw.strip_suffix("ms").unwrap_or(raw).trim().parse().ok()?
    };
    (1..=5000).contains(&ms).then_some(ms)
}

impl Swipe {
    pub fn plan(action: &Action, width: u32, height: u32) -> Result<Self, &'static str> {
        let (sx, sy) = point(action.field("start")).ok_or("滑动起点或终点无效")?;
        let (ex, ey) = point(action.field("end")).ok_or("滑动起点或终点无效")?;
        let duration_ms = match action.fields.get("duration") {
            None => 400,
            Some(raw) => duration(raw).ok_or("滑动时长无效")?,
        };
        let Pixel {
            x: start_x,
            y: start_y,
        } = Pixel::project((sx, sy), width, height)?;
        let Pixel { x: end_x, y: end_y } = Pixel::project((ex, ey), width, height)?;
        let dy = sy - ey;
        let scroll = if dy.abs() >= 80.0
            && (sx - ex).abs() < dy.abs() / 2.0
            && (80..=800).contains(&duration_ms)
            && start_y != end_y
        {
            Some(if dy > 0.0 { Scroll::Down } else { Scroll::Up })
        } else {
            None
        };
        Ok(Self {
            start_x,
            start_y,
            end_x,
            end_y,
            duration_ms,
            scroll,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn sample(start: &str, end: &str, ms: &str) -> Action {
        let mut a = Action::new("swipe");
        for (k, v) in [("start", start), ("end", end), ("duration", ms)] {
            a.fields.insert(k.into(), v.into());
        }
        a
    }

    #[test]
    fn taps_and_editor_targets_share_the_same_screen_grid() {
        for (raw, x, y) in [
            ("0,0", 0, 0),
            ("500, 250", 540, 600),
            ("500.5, 35", 540, 84),
            ("1000,1000", 1079, 2399),
        ] {
            assert_eq!(Pixel::plan(raw, 1080, 2400), Ok(Pixel { x, y }));
        }
        for invalid in ["1", "2,3,4", "1001,5", "NaN,200", "200,-1", "500%,300"] {
            assert!(Pixel::plan(invalid, 1080, 2400).is_err());
        }
        assert!(Pixel::plan("1,2", 0, 2400).is_err());
    }

    #[test]
    fn converts_dimensions_and_directions_consistently() {
        let a = sample("500, 800", "500,200", "0.4s");
        assert_eq!(
            Swipe::plan(&a, 1080, 2400).unwrap(),
            Swipe {
                start_x: 540,
                start_y: 1920,
                end_x: 540,
                end_y: 480,
                duration_ms: 400,
                scroll: Some(Scroll::Down)
            }
        );
        let p = Swipe::plan(&sample("1000,0", "1000,1000", "350ms"), 360, 800).unwrap();
        assert_eq!((p.start_x, p.end_y, p.scroll), (359, 799, Some(Scroll::Up)));
    }

    #[test]
    fn a_hold_drag_or_horizontal_gesture_cannot_become_a_browsing_action() {
        for (start, end, d) in [
            ("500,500", "500,500", "400"),
            ("0,0", "900,100", "200"),
            ("500,800", "500,200", "2s"),
            ("1,2", "1,4", "500"),
        ] {
            assert!(
                Swipe::plan(&sample(start, end, d), 1080, 2400)
                    .unwrap()
                    .scroll
                    .is_none()
            );
        }
    }

    #[test]
    fn rejects_nonfinite_missing_and_unbounded_input() {
        for d in ["0", "6s", "-10", "0.0001s", "nan", "NaNs", "5001ms", ""] {
            assert!(Swipe::plan(&sample("500,500", "500,50", d), 360, 800).is_err());
        }
        assert!(Swipe::plan(&sample("500,500", "500,50", "150"), 0, 800).is_err());
        assert!(Swipe::plan(&sample("NaN,500", "500,50", "150"), 360, 800).is_err());
        assert!(Swipe::plan(&sample("1,1001", "500,50", "150"), 360, 800).is_err());
    }
}
