//! Shared navigation data model, fixed-size UTF-8 text buffers, and Vietnam mock scenarios.
//! Pure `no_std` so the same types run on the CMF Watch Pro 2 and in host unit tests.

pub const TEXT_BUF_LEN: usize = 96;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum Maneuver {
    None = 0,
    Straight = 1,
    SlightLeft = 2,
    Left = 3,
    SharpLeft = 4,
    SlightRight = 5,
    Right = 6,
    SharpRight = 7,
    UTurnLeft = 8,
    UTurnRight = 9,
    Roundabout = 10,
    KeepLeft = 11,
    KeepRight = 12,
    Arrive = 13,
    OffRoute = 14,
}

impl Maneuver {
    pub const fn from_u8(v: u8) -> Self {
        match v {
            1 => Self::Straight,
            2 => Self::SlightLeft,
            3 => Self::Left,
            4 => Self::SharpLeft,
            5 => Self::SlightRight,
            6 => Self::Right,
            7 => Self::SharpRight,
            8 => Self::UTurnLeft,
            9 => Self::UTurnRight,
            10 => Self::Roundabout,
            11 => Self::KeepLeft,
            12 => Self::KeepRight,
            13 => Self::Arrive,
            14 => Self::OffRoute,
            _ => Self::None,
        }
    }

    pub const fn label_vi(self) -> &'static str {
        match self {
            Self::None => "Chờ dẫn đường",
            Self::Straight => "Đi thẳng",
            Self::SlightLeft => "Chếch trái",
            Self::Left => "Rẽ trái",
            Self::SharpLeft => "Rẽ ngoặt trái",
            Self::SlightRight => "Chếch phải",
            Self::Right => "Rẽ phải",
            Self::SharpRight => "Rẽ ngoặt phải",
            Self::UTurnLeft | Self::UTurnRight => "Quay đầu",
            Self::Roundabout => "Vào vòng xoay",
            Self::KeepLeft => "Đi làn trái",
            Self::KeepRight => "Đi làn phải",
            Self::Arrive => "Đã đến nơi",
            Self::OffRoute => "Lệch tuyến",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum RoadSign {
    None = 0,
    SpeedCamera = 1,
    SchoolZone = 2,
    NoEntry = 3,
    NoTurnLeft = 4,
    NoTurnRight = 5,
    RailwayCrossing = 6,
    Merge = 7,
}

impl RoadSign {
    pub const fn from_u8(v: u8) -> Self {
        match v {
            1 => Self::SpeedCamera,
            2 => Self::SchoolZone,
            3 => Self::NoEntry,
            4 => Self::NoTurnLeft,
            5 => Self::NoTurnRight,
            6 => Self::RailwayCrossing,
            7 => Self::Merge,
            _ => Self::None,
        }
    }

    pub const fn label_vi(self) -> &'static str {
        match self {
            Self::None => "",
            Self::SpeedCamera => "Camera phạt nguội",
            Self::SchoolZone => "Khu trường học",
            Self::NoEntry => "Đường cấm",
            Self::NoTurnLeft => "Cấm rẽ trái",
            Self::NoTurnRight => "Cấm rẽ phải",
            Self::RailwayCrossing => "Đường sắt",
            Self::Merge => "Nhập làn",
        }
    }
}

pub const MAX_MAP_SEGS: usize = 80;

pub const SEG_MINOR: u8 = 0;
pub const SEG_SECONDARY: u8 = 1;
pub const SEG_PRIMARY: u8 = 2;
pub const SEG_ROUTE: u8 = 3;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct MapSeg {
    pub x0: i8,
    pub y0: i8,
    pub x1: i8,
    pub y1: i8,
    pub kind: u8,
}

impl MapSeg {
    pub const ZERO: Self = Self { x0: 0, y0: 0, x1: 0, y1: 0, kind: 0 };
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Screen {
    TurnByTurn,
    Map,
    Overview,
}

impl Screen {
    pub const fn next(self) -> Self {
        match self {
            Self::TurnByTurn => Self::Map,
            Self::Map => Self::Overview,
            Self::Overview => Self::TurnByTurn,
        }
    }

    pub const fn prev(self) -> Self {
        match self {
            Self::TurnByTurn => Self::Overview,
            Self::Map => Self::TurnByTurn,
            Self::Overview => Self::Map,
        }
    }
}

/// Fixed-capacity UTF-8 buffer that safely truncates on char boundaries.
#[derive(Clone, Copy)]
pub struct TextBuf {
    bytes: [u8; TEXT_BUF_LEN],
    len: usize,
}

impl TextBuf {
    pub const fn new() -> Self {
        Self { bytes: [0; TEXT_BUF_LEN], len: 0 }
    }

    pub fn set(&mut self, s: &str) {
        let mut n = 0usize;
        for ch in s.chars() {
            let clen = ch.len_utf8();
            if n + clen > TEXT_BUF_LEN {
                break;
            }
            let mut tmp = [0u8; 4];
            let enc = ch.encode_utf8(&mut tmp).as_bytes();
            self.bytes[n..n + clen].copy_from_slice(enc);
            n += clen;
        }
        self.len = n;
    }

    pub fn as_str(&self) -> &str {
        core::str::from_utf8(&self.bytes[..self.len]).unwrap_or("")
    }

    pub fn is_empty(&self) -> bool {
        self.len == 0
    }
}

/// Complete live or mock navigation state stored off-stack in `static mut`.
pub struct NavState {
    pub active: bool,
    pub arrived: bool,
    pub off_route: bool,
    pub live_ble: bool,
    pub maneuver: Maneuver,
    pub distance_m: u16,
    pub remaining_m: u32,
    pub eta_seconds: Option<u16>,
    pub speed_limit_kmh: Option<u8>,
    pub traffic_light_m: Option<u16>,
    pub next_road_sign: RoadSign,
    pub progress_pct: Option<u8>,
    pub current_speed_kmh: Option<u8>,
    pub next_maneuver: Maneuver,
    pub next_distance_m: u16,
    pub street_name: TextBuf,
    pub destination: TextBuf,
    pub instruction_vi: TextBuf,
    pub map_radius_m: u16,
    pub map_high_contrast: bool,
    pub map_seg_count: u8,
    pub map_segs: [MapSeg; MAX_MAP_SEGS],
    pub map_staging_frame: u8,
    pub map_staging_count: u8,
    pub map_staging: [MapSeg; MAX_MAP_SEGS],
    #[cfg(test)]
    pub mock_index: usize,
    pub last_seq: Option<u8>,
    pub packets_rx: u32,
}

impl NavState {
    pub const fn new() -> Self {
        Self {
            active: false,
            arrived: false,
            off_route: false,
            live_ble: false,
            maneuver: Maneuver::None,
            distance_m: 0,
            remaining_m: 0,
            eta_seconds: None,
            speed_limit_kmh: None,
            traffic_light_m: None,
            next_road_sign: RoadSign::None,
            progress_pct: None,
            current_speed_kmh: None,
            next_maneuver: Maneuver::None,
            next_distance_m: 0,
            street_name: TextBuf::new(),
            destination: TextBuf::new(),
            instruction_vi: TextBuf::new(),
            map_radius_m: 0,
            map_high_contrast: false,
            map_seg_count: 0,
            map_segs: [MapSeg::ZERO; MAX_MAP_SEGS],
            map_staging_frame: 0,
            map_staging_count: 0,
            map_staging: [MapSeg::ZERO; MAX_MAP_SEGS],
            #[cfg(test)]
            mock_index: 0,
            last_seq: None,
            packets_rx: 0,
        }
    }

    /// Resets all navigation state in-place (zero stack allocation — safe on 8 KiB Zephyr stack).
    pub fn reset(&mut self) {
        self.active = false;
        self.arrived = false;
        self.off_route = false;
        self.live_ble = false;
        self.maneuver = Maneuver::None;
        self.distance_m = 0;
        self.remaining_m = 0;
        self.eta_seconds = None;
        self.speed_limit_kmh = None;
        self.traffic_light_m = None;
        self.next_road_sign = RoadSign::None;
        self.progress_pct = None;
        self.current_speed_kmh = None;
        self.next_maneuver = Maneuver::None;
        self.next_distance_m = 0;
        self.street_name.set("");
        self.destination.set("");
        self.instruction_vi.set("");
        self.map_radius_m = 320;
        self.map_high_contrast = false;
        self.map_seg_count = 0;
        self.map_staging_count = 0;
        self.last_seq = None;
        self.packets_rx = 0;
    }

    /// Loads one of the built-in Hanoi mock navigation steps (matches `data/mock/hanoi_navigation.json`).
    #[cfg(test)]
    pub fn load_mock(&mut self, idx: usize) {
        let step = &MOCK_STEPS[idx % MOCK_STEPS.len()];
        self.mock_index = idx % MOCK_STEPS.len();
        self.live_ble = false;
        self.active = true;
        self.arrived = step.maneuver == Maneuver::Arrive;
        self.off_route = false;
        self.maneuver = step.maneuver;
        self.distance_m = step.distance_m;
        self.remaining_m = step.remaining_m;
        self.eta_seconds = step.eta_seconds;
        self.speed_limit_kmh = step.speed_limit_kmh;
        self.traffic_light_m = step.traffic_light_m;
        self.next_road_sign = step.next_road_sign;
        self.progress_pct = Some(step.progress_pct);
        self.current_speed_kmh = step.current_speed_kmh;
        self.street_name.set(step.street_name);
        self.destination.set(step.destination);
        self.instruction_vi.set(step.instruction_vi);
    }

    #[cfg(test)]
    pub fn next_mock(&mut self) {
        self.load_mock(self.mock_index + 1);
    }
}

#[cfg(test)]
pub struct MockStep {
    pub maneuver: Maneuver,
    pub distance_m: u16,
    pub remaining_m: u32,
    pub eta_seconds: Option<u16>,
    pub speed_limit_kmh: Option<u8>,
    pub traffic_light_m: Option<u16>,
    pub next_road_sign: RoadSign,
    pub progress_pct: u8,
    pub current_speed_kmh: Option<u8>,
    pub street_name: &'static str,
    pub destination: &'static str,
    pub instruction_vi: &'static str,
}

#[cfg(test)]
pub const MOCK_STEPS: [MockStep; 5] = [
    MockStep {
        maneuver: Maneuver::Left,
        distance_m: 200,
        remaining_m: 3500,
        eta_seconds: Some(600),
        speed_limit_kmh: Some(50),
        traffic_light_m: Some(120),
        next_road_sign: RoadSign::None,
        progress_pct: 25,
        current_speed_kmh: Some(38),
        street_name: "Nguyễn Trãi",
        destination: "Hồ Hoàn Kiếm",
        instruction_vi: "Rẽ trái vào Nguyễn Trãi",
    },
    MockStep {
        maneuver: Maneuver::Straight,
        distance_m: 850,
        remaining_m: 2800,
        eta_seconds: Some(480),
        speed_limit_kmh: Some(50),
        traffic_light_m: Some(310),
        next_road_sign: RoadSign::SpeedCamera,
        progress_pct: 42,
        current_speed_kmh: Some(46),
        street_name: "Tây Sơn",
        destination: "Hồ Hoàn Kiếm",
        instruction_vi: "Đi thẳng trên Tây Sơn",
    },
    MockStep {
        maneuver: Maneuver::Right,
        distance_m: 150,
        remaining_m: 1950,
        eta_seconds: Some(360),
        speed_limit_kmh: Some(40),
        traffic_light_m: Some(90),
        next_road_sign: RoadSign::SchoolZone,
        progress_pct: 60,
        current_speed_kmh: Some(32),
        street_name: "Nguyễn Lương Bằng",
        destination: "Hồ Hoàn Kiếm",
        instruction_vi: "Rẽ phải vào Nguyễn Lương Bằng",
    },
    MockStep {
        maneuver: Maneuver::Roundabout,
        distance_m: 320,
        remaining_m: 650,
        eta_seconds: Some(140),
        speed_limit_kmh: Some(40),
        traffic_light_m: None,
        next_road_sign: RoadSign::None,
        progress_pct: 85,
        current_speed_kmh: Some(28),
        street_name: "Đinh Tiên Hoàng",
        destination: "Hồ Hoàn Kiếm",
        instruction_vi: "Vào vòng xoay ra lối thứ 2",
    },
    MockStep {
        maneuver: Maneuver::Arrive,
        distance_m: 0,
        remaining_m: 0,
        eta_seconds: Some(0),
        speed_limit_kmh: None,
        traffic_light_m: None,
        next_road_sign: RoadSign::None,
        progress_pct: 100,
        current_speed_kmh: Some(0),
        street_name: "Đinh Tiên Hoàng",
        destination: "Hồ Hoàn Kiếm",
        instruction_vi: "Đã đến Hồ Hoàn Kiếm",
    },
];

/// Formats meters into `"200 m"`, `"1.2 km"`, or `"12 km"` without heap allocation.
pub fn format_distance(meters: u32, buf: &mut [u8; 16]) -> &str {
    let mut n = 0usize;
    if meters < 1000 {
        n += write_u32(meters, &mut buf[n..]);
        n += write_bytes(b" m", &mut buf[n..]);
    } else if meters < 10_000 {
        let tenths = (meters + 50) / 100;
        let km = tenths / 10;
        let frac = tenths % 10;
        n += write_u32(km, &mut buf[n..]);
        if km < 10 {
            buf[n] = b'.';
            n += 1;
            n += write_u32(frac, &mut buf[n..]);
        }
        n += write_bytes(b" km", &mut buf[n..]);
    } else {
        let km = (meters + 500) / 1000;
        n += write_u32(km, &mut buf[n..]);
        n += write_bytes(b" km", &mut buf[n..]);
    }
    core::str::from_utf8(&buf[..n]).unwrap_or("")
}

/// Formats ETA seconds into `"10 phút"`, `"1g 15 phút"`, or `"<1 phút"`.
pub fn format_eta_vi(seconds: u16, buf: &mut [u8; 24]) -> &str {
    let mut n = 0usize;
    let mins = (seconds as u32 + 30) / 60;
    if seconds == 0 {
        n += write_bytes("0 phút".as_bytes(), &mut buf[n..]);
    } else if mins == 0 {
        n += write_bytes("<1 phút".as_bytes(), &mut buf[n..]);
    } else if mins < 60 {
        n += write_u32(mins, &mut buf[n..]);
        n += write_bytes(" phút".as_bytes(), &mut buf[n..]);
    } else {
        let h = mins / 60;
        let m = mins % 60;
        n += write_u32(h, &mut buf[n..]);
        n += write_bytes(b"g ", &mut buf[n..]);
        n += write_u32(m, &mut buf[n..]);
        n += write_bytes(" phút".as_bytes(), &mut buf[n..]);
    }
    core::str::from_utf8(&buf[..n]).unwrap_or("")
}

pub fn write_u32(mut v: u32, out: &mut [u8]) -> usize {
    if out.is_empty() {
        return 0;
    }
    if v == 0 {
        out[0] = b'0';
        return 1;
    }
    let mut tmp = [0u8; 10];
    let mut i = 0usize;
    while v > 0 {
        tmp[i] = b'0' + (v % 10) as u8;
        v /= 10;
        i += 1;
    }
    let n = i.min(out.len());
    for j in 0..n {
        out[j] = tmp[i - 1 - j];
    }
    n
}

pub fn write_bytes(src: &[u8], out: &mut [u8]) -> usize {
    let n = src.len().min(out.len());
    out[..n].copy_from_slice(&src[..n]);
    n
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn format_distance_ranges() {
        let mut b = [0u8; 16];
        assert_eq!(format_distance(0, &mut b), "0 m");
        assert_eq!(format_distance(200, &mut b), "200 m");
        assert_eq!(format_distance(999, &mut b), "999 m");
        assert_eq!(format_distance(1250, &mut b), "1.3 km");
        assert_eq!(format_distance(3500, &mut b), "3.5 km");
        assert_eq!(format_distance(12400, &mut b), "12 km");
    }

    #[test]
    fn format_eta_ranges() {
        let mut b = [0u8; 24];
        assert_eq!(format_eta_vi(0, &mut b), "0 phút");
        assert_eq!(format_eta_vi(20, &mut b), "<1 phút");
        assert_eq!(format_eta_vi(600, &mut b), "10 phút");
        assert_eq!(format_eta_vi(4500, &mut b), "1g 15 phút");
    }

    #[test]
    fn text_buf_truncates_utf8_cleanly() {
        let mut tb = TextBuf::new();
        let long_vi = "Nguyễn Trãi — Đường Nguyễn Lương Bằng — Hồ Hoàn Kiếm — Hà Nội — Việt Nam — Thanh Xuân — Đống Đa";
        tb.set(long_vi);
        assert!(tb.as_str().len() <= TEXT_BUF_LEN);
        assert!(tb.as_str().starts_with("Nguyễn Trãi"));
    }

    #[test]
    fn mock_steps_cycle() {
        let mut s = NavState::new();
        s.load_mock(0);
        assert_eq!(s.street_name.as_str(), "Nguyễn Trãi");
        assert_eq!(s.distance_m, 200);
        assert_eq!(s.speed_limit_kmh, Some(50));
        assert_eq!(s.traffic_light_m, Some(120));
        s.next_mock();
        assert_eq!(s.street_name.as_str(), "Tây Sơn");
        assert_eq!(s.next_road_sign, RoadSign::SpeedCamera);
    }
}
