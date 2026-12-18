#![cfg_attr(any(target_os = "none", wp2_sim), no_main, cfg_attr(target_os = "none", no_std))]

//! CMF Navigator — Native Rust `.wp2app` turn-by-turn navigation watch application
//! for CMF Watch Pro 2 (466x466 round OLED), with Vietnamese Unicode support.

#[cfg_attr(not(any(target_os = "none", wp2_sim)), allow(dead_code))]
mod icons;
#[cfg_attr(not(any(target_os = "none", wp2_sim)), allow(dead_code))]
mod map_tile;
#[cfg_attr(not(any(target_os = "none", wp2_sim)), allow(dead_code))]
mod nav;
#[cfg_attr(not(any(target_os = "none", wp2_sim)), allow(dead_code))]
mod proto;
#[cfg_attr(not(any(target_os = "none", wp2_sim)), allow(dead_code))]
mod ui;
#[cfg_attr(not(any(target_os = "none", wp2_sim)), allow(dead_code))]
mod vn_font;
#[cfg_attr(not(any(target_os = "none", wp2_sim)), allow(dead_code))]
mod vn_font_data;

#[cfg(not(any(target_os = "none", wp2_sim)))]
fn main() {}

#[cfg(any(target_os = "none", wp2_sim))]
mod device {
    use crate::nav::{NavState, Screen};
    use crate::proto::{self, Effect};
    use crate::ui::{self, UiCtx};
    use cmf_wp2_app::{Api, BUTTON, CROWN, MESSAGE, MSG_MAX, PAUSE, RESUME, TOUCH_DOWN};
    use cmf_wp2_ui::haptic;

    cmf_wp2_app::entry!(main);
    cmf_wp2_app::app_icon!();
    cmf_wp2_app::app_features!(cmf_wp2_app::PAGE);

    /// Poll/sync cadence when awaiting live companion updates (ms).
    const SYNC_INTERVAL_MS: u32 = 3000;
    /// Crown sensitivity: require 3 detents and 400 ms cooldown between page flips.
    const CROWN_THRESHOLD: i32 = 3;
    const CROWN_COOLDOWN_MS: u32 = 400;
    const CROWN_RESET_MS: u32 = 600;

    // Keep NavigationState off the 8 KiB Zephyr thread stack.
    static mut STATE: NavState = NavState::new();

    fn buzz(api: &Api, duty: u16, ms: u32) {
        api.vibrate(duty, haptic::HZ);
        let t0 = api.now();
        while api.now().wrapping_sub(t0) < ms {}
        api.vibrate(0, haptic::HZ);
    }

    fn wait_while_paused(api: &Api) -> bool {
        api.vibrate(0, haptic::HZ);
        loop {
            match api.event(u32::MAX).map(|e| e.kind) {
                Some(RESUME) => return true,
                Some(BUTTON) => return false,
                _ => {}
            }
        }
    }

    fn main(api: &'static Api) -> i32 {
        // SAFETY: Watch app runs on a single thread; this is the sole mutable reference.
        let state = unsafe { &mut *core::ptr::addr_of_mut!(STATE) };
        // Start in clean idle state (in-place reset — never put ~8.7 KiB NavState on the 8 KiB stack!)
        state.reset();

        let mut screen = Screen::TurnByTurn;
        let mut dirty = true;
        let mut last_sync_ms: Option<u32> = None;
        let mut screen_on = false;
        let mut rx_buf = [0u8; MSG_MAX];
        let mut crown_acc: i32 = 0;
        let mut last_crown_tick_ms: u32 = 0;
        let mut last_crown_switch_ms: u32 = 0;
        let mut last_clock_hm: Option<(u8, u8)> = None;

        // Hide loader's 12h status bar so only our single 24h clock is shown.
        // In `wp2_sim` the desktop simulator unconditionally overlays a 12h bar,
        // so only draw our clock when the status bar is actually hidden on device.
        let show_our_clock = !cfg!(wp2_sim) && (api.status_bar(false) == 0);

        loop {
            let now = api.now();

            // Periodically announce readiness to Android companion when not yet receiving live BLE
            if !state.live_ble && last_sync_ms.is_none_or(|t| now.wrapping_sub(t) >= SYNC_INTERVAL_MS) {
                let _ = api.send(&proto::sync_req_packet());
                last_sync_ms = Some(now);
            }

            // Drain any pending K-channel messages from Android companion
            while let Some(pkt) = api.recv(&mut rx_buf) {
                match proto::apply(state, pkt) {
                    Effect::Updated { buzz_turn, buzz_speed } => {
                        dirty = true;
                        if buzz_speed {
                            buzz(api, 700, 120);
                        } else if buzz_turn {
                            buzz(api, 500, 70);
                        }
                    }
                    Effect::ResyncNeeded => {
                        let _ = api.send(&proto::sync_req_packet());
                        dirty = true;
                    }
                    Effect::None => {}
                }
            }

            let want_on = state.active && !state.arrived;
            if want_on != screen_on {
                screen_on = want_on;
                api.keep_screen_on(want_on);
            }

            // Refresh 24h clock automatically when the minute ticks over
            let cur_hm = if show_our_clock {
                api.time().map(|t| (t.hour, t.minute))
            } else {
                None
            };
            if cur_hm != last_clock_hm {
                last_clock_hm = cur_hm;
                dirty = true;
            }

            if dirty {
                let mut surf = api;
                let ctx = UiCtx { screen, clock: cur_hm };
                ui::render(&mut surf, state, &ctx);
                api.show();
                dirty = false;
            }

            if let Some(ev) = api.event(1000) {
                match ev.kind {
                    BUTTON => {
                        api.keep_screen_on(false);
                        api.vibrate(0, haptic::HZ);
                        return 0;
                    }
                    PAUSE => {
                        api.keep_screen_on(false);
                        screen_on = false;
                        if !wait_while_paused(api) {
                            return 0;
                        }
                        let _ = api.send(&proto::sync_req_packet());
                        dirty = true;
                    }
                    CROWN => {
                        if state.active {
                            let t = api.now();
                            if t.wrapping_sub(last_crown_tick_ms) > CROWN_RESET_MS {
                                crown_acc = 0;
                            }
                            last_crown_tick_ms = t;
                            // Reset accumulator if rotation direction changed
                            if (crown_acc > 0 && ev.delta < 0) || (crown_acc < 0 && ev.delta > 0) {
                                crown_acc = 0;
                            }
                            crown_acc += ev.delta as i32;
                            if crown_acc.abs() >= CROWN_THRESHOLD
                                && t.wrapping_sub(last_crown_switch_ms) >= CROWN_COOLDOWN_MS
                            {
                                screen = if crown_acc >= 0 { screen.next() } else { screen.prev() };
                                crown_acc = 0;
                                last_crown_switch_ms = t;
                                dirty = true;
                            }
                        }
                    }
                    TOUCH_DOWN => {
                        if state.active {
                            screen = screen.next();
                            dirty = true;
                        }
                    }
                    MESSAGE => {
                        // Handled at top of loop
                    }
                    _ => {}
                }
            }
        }
    }
}
