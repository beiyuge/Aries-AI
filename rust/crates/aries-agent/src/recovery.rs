//! A missing frame is an I/O condition, not a failed model decision. Retry
//! capture without spending model calls, user steps or action repairs. Keep
//! a separate limit on replanning after rejected, never-sent inputs.

#[derive(Default)]
pub(crate) struct Recovery {
    frames: usize,
    targets: usize,
}

impl Recovery {
    /// A total of 2.9 s for activity transitions or delayed image delivery.
    /// The host waits cancellably; the reducer never sleeps or touches a device.
    pub fn frame_delay(&mut self) -> Option<u64> {
        Self::next(&mut self.frames, &[100, 200, 300, 500, 800, 1000])
    }

    /// Replan the first invalidated decision immediately. A stream of
    /// invalidations must not trigger a tight model loop.
    pub fn target_delay(&mut self) -> Option<u64> {
        Self::next(&mut self.targets, &[0, 150, 300, 600])
    }

    /// Reset only once a *usable* observation exists. A text-only preflight
    /// followed by a missing required image is still one failed observation.
    pub fn frame_ready(&mut self) {
        self.frames = 0;
    }

    fn next(index: &mut usize, delays: &[u64]) -> Option<u64> {
        let delay = *delays.get(*index)?;
        *index += 1;
        Some(delay)
    }
}
