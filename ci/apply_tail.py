#!/usr/bin/env python3
"""Apply the v3 FIBER0D tail fix on top of the v2 patch, as exact text replacements.

v2 makes `CMZDB30_*` maps select Fiber0d and gives them the lenient frame-tail
check, but every take opened a *new* strict fragmenter, so 100% of the firmware's
0xFC frames were rejected (`frames=0 decode_drops=312` over a 6.5 s take).
Keeping the lenient rule across stream restarts is the whole fix.
"""
import sys

PATH = "v1/crates/core/src/protocols.rs"

with open(PATH, encoding="utf-8") as f:
    s = f.read()


def sub(old, new, count=1):
    global s
    found = s.count(old)
    if found != count:
        sys.exit("expected %d occurrence(s) of %r, found %d" % (count, old[:70], found))
    s = s.replace(old, new)


# 1) Remember the wide-map decision on the session itself.
sub(
    "    fragments: Fiber0dFragments,\n    pub active: bool,",
    "    fragments: Fiber0dFragments,\n"
    "    /// `CMZDB30_*` builds need the lenient tail check on every (re)started stream too.\n"
    "    lenient_tail: bool,\n"
    "    pub active: bool,",
)

sub(
    "            },\n            active: false,",
    "            },\n            lenient_tail,\n            active: false,",
)

# 2) A fresh fragmenter that keeps the lenient tail rule.
sub(
    "    pub fn fragment_errors(&self) -> u32 {\n"
    "        self.fragments.errors\n"
    "    }\n",
    "    pub fn fragment_errors(&self) -> u32 {\n"
    "        self.fragments.errors\n"
    "    }\n"
    "\n"
    "    /// Every new stream starts a fresh fragment sequence; keep the wide tail rule with it.\n"
    "    fn fresh_fragments(&self) -> Fiber0dFragments {\n"
    "        if self.lenient_tail {\n"
    "            Fiber0dFragments::with_lenient_tail()\n"
    "        } else {\n"
    "            Fiber0dFragments::default()\n"
    "        }\n"
    "    }\n",
)

# 3) Both stream starts (voice key down, and the 20.8 s firmware cap reopen).
sub(
    "self.fragments = Fiber0dFragments::default();",
    "self.fragments = self.fresh_fragments();",
    count=2,
)

# 4) Test-only struct literals need the new field.
sub(
    "            fragments: Default::default(),\n            active: false,",
    "            fragments: Default::default(),\n            lenient_tail: false,\n            active: false,",
    count=3,
)

# 5) Give the real 224-byte Report Map a name so both tests can share it.
sub(
    "    #[test]\n"
    "    fn fiber0d_wide_map_is_recognized_from_cmzdb30_report_map() {\n"
    "        let map: [u8; 224] = [\n",
    "    fn cmzdb30_wide_report_map() -> [u8; 224] {\n"
    "        [\n",
)

sub(
    "        ];\n"
    '        let firmware = "CMZDB30_B304_1601_R01_11588";\n',
    "        ]\n"
    "    }\n"
    "\n"
    "    #[test]\n"
    "    fn fiber0d_wide_map_is_recognized_from_cmzdb30_report_map() {\n"
    "        let map = cmzdb30_wide_report_map();\n"
    '        let firmware = "CMZDB30_B304_1601_R01_11588";\n',
)

# 6) Session-level regression: a real press must actually produce PCM.
sub(
    "    /// 2026-11-30, Windows, dongle `0A12:0001`:",
    '''    /// The take has to survive its own start: every `feed()` on a new stream used to reset the
    /// fragmenter to the strict variant, which then rejected 100% of this firmware's frames
    /// (observed live as `frames=0 decode_drops=312` over a 6.5 s take).
    #[test]
    fn fiber0d_wide_session_decodes_audio_after_the_voice_key_press() {
        let map = cmzdb30_wide_report_map();
        let mut session = Fiber0dSession::new("CMZDB30_B304_1601_R01_11588", &map, true)
            .expect("wide map is accepted");

        // 0xF8 `82 03 01` opens the take, exactly as the firmware sends it on a press.
        let mut key_pkt = [0u8; 20];
        key_pkt[..3].copy_from_slice(&[0x82, 0x03, 0x01]);
        let opened = session.feed(FIBER0D_VOICE_KEY_REPORT, &key_pkt);
        assert_eq!(opened.voice, Some(true));
        assert_eq!(opened.commands, vec![vec![0x01]]);
        assert!(session.active);

        // Real 0xFC notifications (frame seq 0x259C) of the same firmware.
        let packets: [[u8; 20]; 3] = [
            [
                0x9c, 0x25, 0x00, 0x00, 0xb1, 0x59, 0x6c, 0xfd, 0xeb, 0xa8, 0x60, 0xe2, 0x55, 0x04,
                0x53, 0x24, 0x44, 0x55, 0xff, 0xcd,
            ],
            [
                0x9c, 0x25, 0x01, 0x00, 0xe7, 0xcc, 0xb0, 0x50, 0x15, 0x3a, 0xeb, 0xc4, 0x4a, 0xc8,
                0x0a, 0x9a, 0x04, 0x8d, 0x4c, 0xad,
            ],
            [
                0x9c, 0x25, 0x02, 0x00, 0x2b, 0xe7, 0x5d, 0xb6, 0x22, 0x63, 0xe9, 0x47, 0x00, 0x00,
                0x34, 0x00, 0x00, 0x00, 0x00, 0x00,
            ],
        ];
        let mut pcm = 0usize;
        for packet in packets {
            let events = session.feed(FIBER0D_VOICE_FRAME_REPORT, &packet);
            pcm += events.pcm_16k.len();
        }
        assert!(pcm > 0, "the take must deliver PCM instead of dropping every frame");
        assert_eq!(session.fragment_errors(), 0);
    }

    /// 2026-11-30, Windows, dongle `0A12:0001`:''',
)

with open(PATH, "w", encoding="utf-8", newline="\n") as f:
    f.write(s)

print("v3 tail applied to %s" % PATH)
