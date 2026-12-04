//! Global mouse listener that turns a drag into a word-capture trigger.
//!
//! Two behaviours matter here and neither is obvious:
//!
//! 1. `rdev::listen` blocks the thread and delivers every event on it. Anything
//!    slow in the callback stalls the OS hook and Windows silently drops it, so
//!    the callback only classifies the gesture and hands it to a channel.
//! 2. A plain click cannot select text. Firing on every release made every click
//!    on the desktop trigger a lookup, so a gesture only counts once the pointer
//!    travelled far enough, or two clicks landed on the same spot within the
//!    double-click window.

use std::sync::mpsc::Sender;
use std::time::{Duration, Instant};

use rdev::{Button, Event, EventType};

/// Minimum pointer travel that counts as a drag rather than a click.
const DRAG_THRESHOLD_PX: f64 = 5.0;

/// Two clicks within this window at nearly the same spot are a double click.
const DOUBLE_CLICK_WINDOW: Duration = Duration::from_millis(500);
const DOUBLE_CLICK_SLOP_PX: f64 = 4.0;

/// A gesture the caller should act on.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Gesture {
    /// Pointer dragged while the left button was held.
    Drag,
    /// Second click landed on the same spot in time (selects a word).
    DoubleClick,
    /// Any left press, with its screen position.
    ///
    /// Reported so the popup can close on an outside click. Relying on window
    /// focus alone missed this: the popup never takes focus, so it never sees a
    /// focus change to react to.
    Press { x: i32, y: i32 },
}

/// Tracks press/move/release to decide when a selection can exist.
pub struct GestureTracker {
    start: Option<(f64, f64)>,
    dragged: bool,
    last_click_at: Option<Instant>,
    last_click_pos: Option<(f64, f64)>,
    click_count: u32,
}

impl GestureTracker {
    pub fn new() -> Self {
        Self {
            start: None,
            dragged: false,
            last_click_at: None,
            last_click_pos: None,
            click_count: 0,
        }
    }

    fn on_press(&mut self, x: f64, y: f64, now: Instant) {
        self.start = Some((x, y));
        self.dragged = false;

        let same_spot = self
            .last_click_pos
            .map(|(px, py)| ((px - x).powi(2) + (py - y).powi(2)).sqrt() <= DOUBLE_CLICK_SLOP_PX)
            .unwrap_or(false);
        let in_time = self
            .last_click_at
            .map(|t| now.duration_since(t) <= DOUBLE_CLICK_WINDOW)
            .unwrap_or(false);

        self.click_count = if same_spot && in_time { self.click_count + 1 } else { 1 };
        self.last_click_at = Some(now);
        self.last_click_pos = Some((x, y));
    }

    fn on_move(&mut self, x: f64, y: f64) {
        if let Some((sx, sy)) = self.start {
            if ((sx - x).powi(2) + (sy - y).powi(2)).sqrt() >= DRAG_THRESHOLD_PX {
                self.dragged = true;
            }
        }
    }

    fn on_release(&mut self) -> Option<Gesture> {
        let was_drag = self.start.is_some() && self.dragged;
        self.start = None;
        self.dragged = false;

        if was_drag {
            // A drag is not part of a click sequence.
            self.click_count = 0;
            self.last_click_pos = None;
            return Some(Gesture::Drag);
        }
        if self.click_count >= 2 {
            self.click_count = 0;
            return Some(Gesture::DoubleClick);
        }
        None
    }
}

/// Classifies rdev events into gestures and forwards them to the app.
///
/// Runs forever; the caller spawns it on a dedicated thread.
pub fn listen_forever(tx: Sender<Gesture>) {
    let mut tracker = GestureTracker::new();
    // Shared with the closure: MouseMove updates it, ButtonPress reads it.
    let last_pos = std::cell::RefCell::new((0.0f64, 0.0f64));

    let callback = move |event: Event| {
        match event.event_type {
            EventType::ButtonPress(Button::Left) => {
                // rdev does not put coordinates on button events, so the last
                // MouseMove position stands in. At press time that is the
                // pointer location, which is what the gesture needs.
                let (x, y) = *last_pos.borrow();
                tracker.on_press(x, y, Instant::now());
                let _ = tx.send(Gesture::Press { x: x as i32, y: y as i32 });
            }
            EventType::MouseMove { x, y } => {
                *last_pos.borrow_mut() = (x, y);
                tracker.on_move(x, y);
            }
            EventType::ButtonRelease(Button::Left) => {
                if let Some(g) = tracker.on_release() {
                    // Non-blocking send: never stall the OS hook.
                    let _ = tx.send(g);
                }
            }
            _ => {}
        }
    };

    if let Err(e) = rdev::listen(callback) {
        log::error!("global mouse listener stopped: {e:?}");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t() -> Instant {
        Instant::now()
    }

    #[test]
    fn single_click_is_not_a_gesture() {
        let mut g = GestureTracker::new();
        let now = t();
        g.on_press(10.0, 10.0, now);
        assert_eq!(g.on_release(), None);
    }

    #[test]
    fn drag_is_a_gesture() {
        let mut g = GestureTracker::new();
        g.on_press(10.0, 10.0, t());
        g.on_move(40.0, 10.0);
        assert_eq!(g.on_release(), Some(Gesture::Drag));
    }

    #[test]
    fn tiny_move_does_not_count_as_drag() {
        let mut g = GestureTracker::new();
        g.on_press(10.0, 10.0, t());
        g.on_move(12.0, 11.0);
        assert_eq!(g.on_release(), None);
    }

    #[test]
    fn double_click_is_a_gesture() {
        let mut g = GestureTracker::new();
        let now = t();
        g.on_press(10.0, 10.0, now);
        assert_eq!(g.on_release(), None);
        g.on_press(10.0, 10.0, now + Duration::from_millis(120));
        assert_eq!(g.on_release(), Some(Gesture::DoubleClick));
    }

    #[test]
    fn slow_second_click_is_not_double() {
        let mut g = GestureTracker::new();
        let now = t();
        g.on_press(10.0, 10.0, now);
        g.on_release();
        g.on_press(10.0, 10.0, now + Duration::from_millis(900));
        assert_eq!(g.on_release(), None);
    }

    #[test]
    fn drag_resets_click_sequence() {
        let mut g = GestureTracker::new();
        let now = t();
        g.on_press(10.0, 10.0, now);
        g.on_release();
        g.on_press(10.0, 10.0, now + Duration::from_millis(100));
        g.on_move(50.0, 10.0);
        assert_eq!(g.on_release(), Some(Gesture::Drag));
        // The click sequence was cleared, so the next click is a first click.
        g.on_press(50.0, 10.0, now + Duration::from_millis(200));
        assert_eq!(g.on_release(), None);
    }
}