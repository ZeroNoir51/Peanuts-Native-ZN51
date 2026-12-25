// SPDX-License-Identifier: GPL-3.0-or-later
// FINAL FANTASY VII (0100A5B00BDC6000, update 1.0.3): the companion's reader. It only reads the game's data. While its page is
// up in a battle it asks the game to leave out its panel and to write its menus down instead of drawing them, through the package's load
// plan (guest/panel.c); nothing else is written.
//
// The Switch game is the PC game recompiled, and it still names its data by the PC's 32-bit addresses. main turns one into a
// real pointer with a table of 4 KiB pages (its function at main+0x10FC3A0): host = table[pc >> 12] + (pc & 0xFFF), the table
// at main+0x12EACE8 (.bss). Peek() does the same, so every address below is the PC game's own.
#include <algorithm>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <new>
#include <string>
#include <string_view>
#include <vector>

#include "core/mods/modules/dsmod_module_sdk.h"

namespace {
using namespace dsmod_sdk::int_types;

constexpr u64 TitleId = UINT64_C(0x0100A5B00BDC6000);
constexpr const char* Build = "8CAAD5A4E142D2B8";
constexpr u64 PageTable = 0x12EACE8;

constexpr u32 Mode = 0xCBF9DC;         // u16, the module that runs (ModeName below)
constexpr u32 Savemap = 0xDBFD38;      // the running game's save data
constexpr u32 Chars = Savemap + 0x54;  // 9 records
constexpr u32 CharSize = 0x84;
constexpr u32 Party = Savemap + 0x4F8;   // 3 x u8, 0xFF = nobody
constexpr u32 Gil = Savemap + 0xB7C;     // u32
constexpr u32 Seconds = Savemap + 0xB80; // u32, play time
constexpr u32 Place = Savemap + 0xF0C;   // the place's name as the menu shows it: at most 23 letters, then 0xFF
constexpr u32 PlaceSize = 24;
constexpr u32 Actors = 0x9AB0DC;         // the fighters of a battle; the first 3 are the party's places
constexpr u32 ActorSize = 0x68;
// What the battle panel draws, one record per place: u16 TIME +0x18 and LIMIT +0x1A (0xFFFF = full), barrier +0x1C and magic barrier +0x1E (256)
constexpr u32 Gauges = 0xDBA498;
constexpr u32 GaugeSize = 0x440;
constexpr u32 LimitReady = 0x9A889E; // u16, one bit per place
constexpr u32 CommandOpen = 0xDC2069; // u8, 2 while a member is choosing a command ...
constexpr u32 CommandOf = 0xDC3C7C;   // ... u8, and whose turn it is (the panel makes that name blink)
constexpr u32 PanelHidden = 120;      // the countdown of guest/panel.c, in frames: two seconds at 60
constexpr u32 WindowOpen = 0xDC2068;  // u8 for each of the battle's 32 windows, 0 = closed
constexpr u32 WindowTable = 0xDC3630; // pointer to their records: s16 x, y; +0x10 the number of boxes; +0x12 s16 x, y, width, height of each
constexpr u32 WindowSize = 0x98;
constexpr u32 ContentsCase = 0x6D7B5A; // how x86 0x6D797C finds what a window shows: a u8 per window at +0x44 picks one of these addresses

// The mailbox, as guest/panel.c has it
constexpr u32 MailMask = 4, MailFrames = 8, MailFrame = 0x1000, MailFrameSize = 0x1800, MailRecord = 64, MailMost = 95;
enum Kind : u8 { KindText = 1, KindLetter, KindNumber, KindIcon, KindScroll, KindGlyph };

// The page's place for the menus (gen_manifest.py): the bottom of the game's 640 x 480 screen, enlarged
constexpr int MenuX = 20, MenuY = 48, MenuW = 1200, MenuH = 316, MenuHeight = 156;
// The sizes of letters gen_manifest.py has widgets for; one step of them is for this many pixels to one of the game's
constexpr int SizeLeast = 5, SizeMost = 10;
constexpr double PerSize = 0.375;
constexpr double LetterMiddle = 6.7; // from a text's y to the middle of its capitals, in the game's pixels
constexpr int MenuTexts = 40, MenuIcons = 16, ScrollThumb = 45;
constexpr double DigitWidth = 3.4; // of the page's font, by size

// Mode's values (FFNx, enum ff7_game_modes)
constexpr u16 ModeBattle = 2;
bool Playing(u16 mode) {
    switch (mode) {
    case 0:                              // starting
    case 18: case 19: case 20: case 21:  // leaving, the title and its Continue menu
    case 22:                             // the opening
    case 25: case 26: case 27: case 28:  // ending, game over, credits
        return false;
    default:
        return mode < 28;
    }
}

bool Peek(const EdenDsmodHostApi& h, u32 pc, void* out, std::size_t size) {
    auto* to = static_cast<u8*>(out);
    while (size) {
        u64 page = 0;
        const std::size_t n = std::min<std::size_t>(size, 0x1000 - (pc & 0xFFF));
        if (!dsmod_sdk::ReadGuest<dsmod_sdk::MissingIsMapped::Reject>(h, h.main_base + PageTable + u64(pc >> 12) * 8, &page, 8) ||
            !page ||
            !dsmod_sdk::ReadGuest<dsmod_sdk::MissingIsMapped::Reject>(h, page + (pc & 0xFFF), to, n))
            return false;
        pc += u32(n);
        to += n;
        size -= n;
    }
    return true;
}

// The game's letters are ASCII - 0x20 up to 0x5F; above that Mac Roman + 0x20's accents, of which these are Latin-1's (0 = none).
std::string Text(const u8* p, std::size_t n) {
    static constexpr u8 High[] = {0xC4, 0xC5, 0xC7, 0xC9, 0xD1, 0xD6, 0xDC, 0xE1, 0xE0, 0xE2, 0xE4, 0xE3, 0xE5, 0xE7, 0xE9, 0xE8,
                                  0xEA, 0xEB, 0xED, 0xEC, 0xEE, 0xEF, 0xF1, 0xF3, 0xF2, 0xF4, 0xF6, 0xF5, 0xFA, 0xF9, 0xFB, 0xFC};
    std::string s;
    for (std::size_t i = 0; i < n && p[i] != 0xFF; ++i) {
        const u8 c = p[i];
        if (c < 0x5F) {
            s += char(c + 0x20);
        } else if (c >= 0x60 && c < 0x60 + sizeof(High)) {
            const u8 l = High[c - 0x60];
            s += char(0xC0 | l >> 6);
            s += char(0x80 | (l & 0x3F));
        } else if (c == 0xB5) {
            s += '\'';
        }
    }
    while (!s.empty() && s.back() == ' ')
        s.pop_back();
    return s;
}

// The states of a fighter by bit; none for death, the barriers (they have bars) and what the game keeps to itself
std::string States(u32 mask) {
    static constexpr const char* Names[32] = {
        nullptr, nullptr, "Sleep", "Poison", "Sadness", "Fury", "Confusion", "Silence", "Haste", "Slow", "Stop", "Frog", "Small", "Slow-numb",
        "Petrify", "Regen", nullptr, nullptr, "Reflect", "Dual", "Shield", "Death-sentence", "Manipulate", "Berserk", "Peerless", "Paralysis",
        "Darkness", nullptr, "Death force", "Resist", nullptr, nullptr};
    std::string s;
    for (int i = 0; i < 32; ++i)
        if (mask >> i & 1 && Names[i])
            s += (s.empty() ? "" : ", ") + std::string(Names[i]);
    return s;
}

// ---- The art: pictures of the player's own menu_us.lgp, decoded while the game runs (the package holds none) ----

// base: is the game without its mods: a mod's menu_us.lgp (7th Heaven NX) has other sizes and another title picture
constexpr const char* MenuLgp = "base:ff7/workingdir/data/menu/menu_us.lgp";
constexpr const char* Faces[] = {"cloud", "barre", "tifa", "earith", "red", "yufi", "ketc", "bins", "cido", "pcloud", "pcefi"}; // by character id
constexpr u32 TexHeader = 0xEC;

// One file of an LGP archive: 12 bytes of creator, u32 count, then per file name[20], u32 offset, 3 bytes; at the offset name[20], u32 size, data
std::vector<u8> LgpFile(const EdenDsmodHostApi& h, const std::string& want) {
    const auto read = [&](u64 at, void* out, std::size_t n) { return h.read_romfs(h.userdata, MenuLgp, at, out, n) == n; };
    u8 head[16];
    if (!read(0, head, sizeof(head)))
        return {};
    const u32 count = dsmod_sdk::Le32(head + 12);
    if (!count || count > 4096)
        return {};
    std::vector<u8> toc(std::size_t(count) * 27);
    if (!read(16, toc.data(), toc.size()))
        return {};
    for (u32 i = 0; i < count; ++i) {
        const u8* e = toc.data() + std::size_t(i) * 27;
        const char* name = reinterpret_cast<const char*>(e);
        if (std::string_view(name, strnlen(name, 20)) != want)
            continue;
        const u32 at = dsmod_sdk::Le32(e + 20);
        u8 file[24];
        if (!read(at, file, sizeof(file)))
            return {};
        const u32 size = dsmod_sdk::Le32(file + 20);
        if (size < TexHeader || size > 8 * 1024 * 1024)
            return {};
        std::vector<u8> data(size);
        return read(u64(at) + 24, data.data(), size) ? data : std::vector<u8>{};
    }
    return {};
}

// A TEX with one 256-colour palette (BGRA), cut to its top left w/256 x h/256, as RGBA. glow: the brightness becomes the alpha, so black shows the page.
bool Picture(const std::vector<u8>& t, u32 w256, u32 h256, bool glow, std::vector<u8>& out, u32& w, u32& h) {
    if (t.size() < TexHeader)
        return false;
    const auto field = [&](int i) { return dsmod_sdk::Le32(t.data() + i * 4); };
    const u32 tw = field(15), th = field(16), colours = field(22);
    if (field(0) != 1 || !tw || !th || tw > 2048 || th > 2048 || !field(19) || colours != 256 ||
        t.size() < TexHeader + colours * 4 + std::size_t(tw) * th)
        return false;
    const u8* pal = t.data() + TexHeader;
    const u8* px = pal + colours * 4;
    w = tw * w256 / 256;
    h = th * h256 / 256;
    if (!w || !h)
        return false;
    out.resize(std::size_t(w) * h * 4);
    u8* o = out.data();
    for (u32 y = 0; y < h; ++y)
        for (u32 x = 0; x < w; ++x, o += 4) {
            const u8* c = pal + px[std::size_t(y) * tw + x] * 4;
            const u32 a = glow ? std::max({c[0], c[1], c[2]}) : 255;
            for (int i = 0; i < 3; ++i)
                o[i] = a ? u8(c[2 - i] * 255u / a) : 0;
            o[3] = u8(a);
        }
    return true;
}

// The numbers of a key, "12_-3_4"
std::vector<int> Numbers(std::string_view s) {
    std::vector<int> out;
    while (!s.empty() && out.size() < 64) {
        const bool minus = s.front() == '-';
        if (minus)
            s.remove_prefix(1);
        int v = 0, digits = 0;
        for (; !s.empty() && s.front() >= '0' && s.front() <= '9' && digits < 5; ++digits, s.remove_prefix(1))
            v = v * 10 + (s.front() - '0');
        if (!digits || (!s.empty() && s.front() != '_'))
            return {};
        if (!s.empty())
            s.remove_prefix(1);
        out.push_back(minus ? -v : v);
    }
    return out;
}

// "u_v_w_h_palette_zoom": a piece of the battle's four sheets, which lie 2 x 2, in one of their 16 palettes of 16 colours; colour 0 is clear.
// It goes, zoom/100 times as large, to the top left of an IconW x IconH picture, so that every icon can share a widget's size.
constexpr u32 IconW = 180, IconH = 120;
bool Icon(const EdenDsmodHostApi& h, std::string_view key, std::vector<u8>& out) {
    const auto n = Numbers(key);
    if (n.size() != 6 || n[0] < 0 || n[1] < 0 || n[2] < 1 || n[3] < 1 || n[4] < 0 || n[4] > 15 || n[5] < 50 || n[5] > 800)
        return false;
    out.assign(std::size_t(IconW) * IconH * 4, 0);
    static constexpr const char* Sheets[] = {"btl_win_a_h.tex", "btl_win_b_h.tex", "btl_win_c_h.tex", "btl_win_d_h.tex"};
    std::vector<u8> sheet[4];
    constexpr u32 Fine = 4; // samples a pixel each way, for even edges at any zoom
    for (u32 y = 0; y < IconH && y * 100 < u32(n[3] * n[5]); ++y)
        for (u32 x = 0; x < IconW && x * 100 < u32(n[2] * n[5]); ++x) {
            u32 sum[3]{}, hits = 0;
            for (u32 s = 0; s < Fine * Fine; ++s) {
                const u32 dx = (x * Fine + s % Fine) * 100 / (Fine * u32(n[5])), dy = (y * Fine + s / Fine) * 100 / (Fine * u32(n[5]));
                const u32 u = u32(n[0]) + dx, v = u32(n[1]) + dy;
                if (dx >= u32(n[2]) || dy >= u32(n[3]) || u > 511 || v > 511)
                    continue;
                const u32 at = (u >> 8) + 2 * (v >> 8);
                auto& t = sheet[at];
                if (t.empty())
                    t = LgpFile(h, Sheets[at]);
                if (t.size() < TexHeader + 1024 + 65536 || dsmod_sdk::Le32(t.data() + 60) != 256 || dsmod_sdk::Le32(t.data() + 64) != 256)
                    return false;
                const u32 c = t[TexHeader + 1024 + (v & 255) * 256 + (u & 255)] & 15;
                const u8* p = t.data() + TexHeader + (u32(n[4]) * 16 + c) * 4;
                if (c)
                    sum[0] += p[2], sum[1] += p[1], sum[2] += p[0], ++hits;
            }
            u8* o = out.data() + (std::size_t(y) * IconW + x) * 4;
            if (hits)
                o[0] = u8(sum[0] / hits), o[1] = u8(sum[1] / hits), o[2] = u8(sum[2] / hits), o[3] = u8(255 * hits / (Fine * Fine));
        }
    return true;
}

// "x_y_w_h_x_y_w_h...": the boxes of the open menus, on the page's place for them; drawn here, in the game's style
bool Boxes(std::string_view key, std::vector<u8>& out, u32& w, u32& h) {
    const auto n = Numbers(key);
    if (n.empty() || n.size() % 4)
        return false;
    w = MenuW;
    h = MenuH;
    out.assign(std::size_t(w) * h * 4, 0);
    for (std::size_t i = 0; i < n.size(); i += 4) {
        const int x0 = n[i], y0 = n[i + 1], bw = n[i + 2], bh = n[i + 3];
        for (int y = std::max(0, -y0); y < bh && y0 + y < int(h); ++y)
            for (int x = std::max(0, -x0); x < bw && x0 + x < int(w); ++x) {
                const int edge = std::min({x, y, bw - 1 - x, bh - 1 - y});
                const int cx = std::min(x, bw - 1 - x), cy = std::min(y, bh - 1 - y);
                if (cx + cy < 5)
                    continue; // the corners
                u8* o = out.data() + (std::size_t(y0 + y) * w + u32(x0 + x)) * 4;
                const bool line = edge < 5 || cx + cy < 9;
                const int shade = 176 - 112 * (x * bh + y * bw) / std::max(1, 2 * bw * bh); // from light at the top left to dark
                o[0] = u8(line ? (edge < 1 || edge > 3 ? 88 : 208) : shade / 10);
                o[1] = u8(line ? (edge < 1 || edge > 3 ? 92 : 212) : shade / 8);
                o[2] = u8(line ? (edge < 1 || edge > 3 ? 104 : 224) : shade);
                o[3] = 255;
            }
    }
    return true;
}

// Keys: "module:face/<character id>", "module:title", "module:icon/<Icon>" and "module:menu/<Boxes>"
EdenDsmodBool LoadImage(void*, const EdenDsmodHostApi* h, const char* key, void* to, EdenDsmodImageSink sink) {
    try {
        if (!h || !key || !sink || !h->read_romfs)
            return EDEN_DSMOD_FALSE;
        const std::string_view k{key};
        constexpr std::string_view Face = "module:face/";
        const bool title = k == "module:title";
        for (const std::string_view kind : {std::string_view{"module:icon/"}, std::string_view{"module:menu/"}}) {
            if (!k.starts_with(kind))
                continue;
            std::vector<u8> px;
            u32 pw = IconW, ph = IconH;
            if (!(kind == "module:icon/" ? Icon(*h, k.substr(kind.size()), px) : Boxes(k.substr(kind.size()), px, pw, ph)))
                return EDEN_DSMOD_FALSE;
            sink(to, pw, ph, px.data(), px.size());
            return EDEN_DSMOD_TRUE;
        }
        std::string name = "buster";
        if (!title) {
            if (!k.starts_with(Face))
                return EDEN_DSMOD_FALSE;
            u32 id = 0;
            const std::string_view n = k.substr(Face.size());
            if (n.empty() || n.size() > 2)
                return EDEN_DSMOD_FALSE;
            for (const char c : n) {
                if (c < '0' || c > '9')
                    return EDEN_DSMOD_FALSE;
                id = id * 10 + u32(c - '0');
            }
            if (id >= std::size(Faces))
                return EDEN_DSMOD_FALSE;
            name = Faces[id];
        }
        std::vector<u8> out;
        u32 w = 0, height = 0;
        // A face is 84x96 of 128x128, the sword 150x150 of 256x256
        const auto tex = LgpFile(*h, name + ".tex");
        if (!(title ? Picture(tex, 150, 150, true, out, w, height) : Picture(tex, 168, 192, false, out, w, height)))
            return EDEN_DSMOD_FALSE;
        sink(to, w, height, out.data(), out.size());
        return EDEN_DSMOD_TRUE;
    } catch (...) { // out of memory
        return EDEN_DSMOD_FALSE;
    }
}
EdenDsmodBool OnAction(void*, const char*, int64_t) { return EDEN_DSMOD_FALSE; }

struct Member {
    bool on = false;
    int face = 0;
    std::string name;
    int level = 0, hp = 0, hp_max = 0, mp = 0, mp_max = 0;
    bool fighting = false, turn = false, limit_ready = false; // the rest only while fighting
    int time = 0, limit = 0, barrier = 0, magic_barrier = 0;
    bool has_barrier = false, has_magic_barrier = false;
    std::string states;
};

// The battle menus of one frame, on the page
struct Menu {
    struct Text { int x = 0, y = 0, colour = 0; std::string text; };
    int size = SizeLeast;
    struct Icon { int x = 0, y = 0; std::string key; };
    std::vector<Text> texts;
    std::vector<Icon> icons;
    std::string boxes, hand_key;
    bool hand = false, scroll = false;
    int hand_x = 0, hand_y = 0, scroll_x = 0, scroll_y = 0;
};

class Reader {
public:
    void SetMailbox(const EdenDsmodHostExtensions* e) {
        if (e && e->store_u32 && e->mailbox_size >= 4)
            mailbox_ = *e;
    }
    /// `menus`: the windows the game is to write down, not draw
    void HidePanel(bool hide, u32 menus = 0) {
        if (!mailbox_.store_u32)
            return;
        if (mailbox_.mailbox_size >= MailFrame + 2 * MailFrameSize)
            mailbox_.store_u32(mailbox_.userdata, MailMask, hide ? menus : 0);
        mailbox_.store_u32(mailbox_.userdata, 0, hide ? PanelHidden : 0);
    }
    void Sample(const EdenDsmodHostApi& h) {
        samples_ += samples_ < 3;
        u16 mode = 0;
        const bool playing = Peek(h, Mode, &mode, 2) && Playing(mode);
        Member party[3];
        int count = 0;
        u32 gil = 0, seconds = 0;
        u8 place[PlaceSize]{};
        const bool ready = playing && ReadParty(h, mode, party, count) && count && Peek(h, Gil, &gil, 4) &&
                           Peek(h, Seconds, &seconds, 4) && Peek(h, Place, place, sizeof(place));
        if (!ready) {
            // A change of module can pass through 0 for a moment: the page only goes back to the logo when it lasts.
            HidePanel(false);
            menu_ = {};
            if (loaded_ && ++missing_ < 30 && mode != 20)
                return Publish(h);
            loaded_ = false;
            return Publish(h);
        }
        missing_ = 0;
        loaded_ = true;
        std::copy(party, party + 3, party_);
        gil_ = gil;
        seconds_ = seconds;
        place_ = Text(place, sizeof(place));
        battle_ = mode == ModeBattle;
        // Only when everything the panel shows was read for every member
        const bool hide = battle_ && std::all_of(party_, party_ + 3, [](const Member& m) { return !m.on || m.fighting; });
        const u32 menus = hide ? MenuWindows(h) : 0;
        if (!menus || !ReadMenu(h, menus))
            menu_ = {};
        Publish(h);
        HidePanel(hide, menus);
    }

private:
    // The windows that are menus this page can show, found the way the game finds what to draw in them. Not among them: the panel, the texts
    // at the top, and what is more picture than text (the reels of Tifa and Cait Sith, the arena). 0 when the game's tables are not as known.
    static u32 MenuWindows(const EdenDsmodHostApi& h) {
        static constexpr u32 Menus[] = {0x6D79AF /* commands */, 0x6D79CF /* items */, 0x6D79D9 /* magic */, 0x6D79E3 /* enemy skills */,
                                        0x6D79ED /* summons */, 0x6D79F7 /* change */, 0x6D7A9E /* defend */, 0x6D7B1B /* limits */,
                                        0x6D7B22 /* coin */, 0x6D7B29 /* targets */, 0x6D7B30 /* manipulate */};
        u8 pick[29];
        if (!Peek(h, ContentsCase + 0x44, pick, sizeof(pick)))
            return 0;
        u32 out = 0;
        for (u32 w = 0; w < sizeof(pick); ++w) {
            u8 at[4];
            if (!Peek(h, ContentsCase + pick[w] * 4u, at, 4))
                return 0;
            const u32 to = dsmod_sdk::Le32(at);
            if (w == 0 ? to != 0x6D79A5 : w == 1 && to != Menus[0])
                return 0;
            if (w && std::find(std::begin(Menus), std::end(Menus), to) != std::end(Menus))
                out |= 1u << w;
        }
        return out;
    }

    // The last frame the game finished writing. It fills the other one meanwhile, and this one again after that: a copy counts only when no
    // frame was finished while it was made.
    bool CopyFrame(std::vector<u8>& out) const {
        if (!mailbox_.load_u32 || !mailbox_.load_u64 || mailbox_.mailbox_size < MailFrame + 2 * MailFrameSize)
            return false;
        void* const to = mailbox_.userdata;
        for (int tries = 0; tries < 3; ++tries) {
            u32 frames = 0, count = 0, after = 0;
            if (!mailbox_.load_u32(to, MailFrames, &frames) || !frames)
                return false;
            const u32 at = MailFrame + ((frames - 1) & 1) * MailFrameSize;
            if (!mailbox_.load_u32(to, at, &count))
                return false;
            count = std::min(count, MailMost);
            out.resize(16 + std::size_t(count) * MailRecord);
            for (u32 i = 0; i < out.size(); i += 8) {
                u64 v = 0;
                if (!mailbox_.load_u64(to, at + i, &v))
                    return false;
                std::memcpy(out.data() + i, &v, 8);
            }
            if (mailbox_.load_u32(to, MailFrames, &after) && after == frames)
                return true;
        }
        return false;
    }

    struct Box { int x, y, w, h; };
    bool ReadMenu(const EdenDsmodHostApi& h, u32 menus) {
        std::vector<u8> f;
        if (!CopyFrame(f))
            return !menu_.boxes.empty(); // the last one stays for this tick
        const u32 count = u32((f.size() - 16) / MailRecord);
        if (!count)
            return false; // nothing open, or the game's low resolution drawing, whose menus stay in the game
        const auto s16_at = [](const u8* p) { return int(s16(dsmod_sdk::Le16(p))); };
        u8 open[29], pointer[4];
        if (!Peek(h, WindowOpen, open, sizeof(open)) || !Peek(h, WindowTable, pointer, 4))
            return false;
        std::vector<Box> boxes[32], all;
        for (u32 w = 1; w < sizeof(open); ++w) {
            if (!open[w] || !(menus >> w & 1))
                continue;
            if (open[w] == 1) // opening: it grows for a few frames, and what was there stays until it has its size
                return !menu_.boxes.empty();
            if (open[w] != 2) // closing
                continue;
            u8 r[0x12 + 4 * 8];
            if (!Peek(h, dsmod_sdk::Le32(pointer) + w * WindowSize, r, sizeof(r)))
                return false;
            const u32 n = std::min<u32>(dsmod_sdk::Le16(r + 0x10), 4);
            for (u32 i = 0; i < n; ++i) {
                const u8* b = r + 0x12 + i * 8;
                const Box box{s16_at(r) + s16_at(b), s16_at(r + 2) + s16_at(b + 2), s16_at(b + 4), s16_at(b + 6)};
                if (box.w >= 8 && box.h >= 8 && box.w <= 640 && box.h <= 480 && box.x > -640 && box.x < 640 && box.y > -480 && box.y < 480)
                    boxes[w].push_back(box);
            }
            all.insert(all.end(), boxes[w].begin(), boxes[w].end());
        }
        if (all.empty())
            return false;
        std::string shape;
        for (const Box& b : all)
            shape += std::to_string(b.x) + ' ' + std::to_string(b.y) + ' ' + std::to_string(b.w) + ' ' + std::to_string(b.h) + ' ';
        if (shape != shape_) { // read while it changed? The next sample tells
            shape_ = std::move(shape);
            return !menu_.boxes.empty();
        }
        // What is open fills the page's place for it: the boxes and the gaps between things stretch each way as they need, letters and
        // icons grow evenly.
        int left = 640, right = 0, top = 480, bottom = 0;
        for (const Box& b : all) {
            left = std::min(left, std::max(0, b.x)), right = std::max(right, std::min(640, b.x + b.w));
            top = std::min(top, b.y), bottom = std::max(bottom, std::min(480, b.y + b.h));
        }
        top = std::max(top, bottom - MenuHeight);
        if (right - left < 8 || bottom - top < 8)
            return false;
        const double sx = double(MenuW) / (right - left), sy = double(MenuH) / (bottom - top);

        Menu m;
        m.size = std::clamp(int(std::min(sx, sy) / PerSize + 0.001), SizeLeast, SizeMost);
        const double zoom = m.size * PerSize;
        const auto px = [&](double x) { return int(MenuX + (x - left) * sx); };
        const auto py = [&](double y) { return int(MenuY + (y - top) * sy); };
        const auto line = [&](int y) { return int(py(y + LetterMiddle) - 2.5 * m.size); }; // the letters' top, 5 sizes tall
        struct Spot { int x, y, page_x; };
        std::vector<Spot> spots; // what the hand can point at
        const auto in = [](const std::vector<Box>& v, int x, int y) {
            return std::any_of(v.begin(), v.end(), [&](const Box& b) { return x >= b.x && x < b.x + b.w && y >= b.y && y < b.y + b.h; });
        };
        // Windows cover the ones before them, and a list that scrolls draws a row more than its window shows
        const auto seen = [&](u32 w, int x, int y) {
            if (w >= 32 || !in(boxes[w], x, y))
                return false;
            for (u32 over = w + 1; over < 32; ++over)
                if (in(boxes[over], x, y))
                    return false;
            return true;
        };
        for (u32 i = 0; i < count; ++i) {
            const u8* r = f.data() + 16 + i * MailRecord;
            const u32 w = r[1];
            const int x = s16_at(r + 4), y = s16_at(r + 6);
            const auto a = [&](int n) { return dsmod_sdk::Le32(r + 8 + n * 4); };
            const u8* data = r + 24;
            if (r[0] == KindScroll) {
                const int shown = s16_at(data), rows = s16_at(data + 2), first = s16_at(data + 4), bar_x = s16_at(data + 6), bar_y = s16_at(data + 8),
                          sh = s16_at(data + 12);
                if (rows > shown && shown > 0 && sh > 24 && seen(w, bar_x, bar_y + 12)) {
                    m.scroll = true;
                    m.scroll_x = px(bar_x);
m.scroll_y = py(bar_y) + int((sh * sy - ScrollThumb) * std::clamp(first, 0, rows - shown) / (rows - shown));
                }
                continue;
            }
            if (!seen(w, x + 4, y + (r[0] == KindIcon ? 4 : 10)))
                continue;
            if (r[0] == KindIcon && a(0) == 216 && a(1) == (4 | 8 << 16)) { // the stroke of "4 / 50": in the letters of the numbers
                if (m.texts.size() < MenuTexts)
                    m.texts.push_back({px(x) + 4, line(y - 3), 7, "/"});
                continue;
            }
            if (r[0] == KindIcon && a(0) == 16 << 16 && a(1) == (40 | 16 << 16)) { // "MP needed" is a picture whose colours not every game has
                if (m.texts.size() < MenuTexts)
                    m.texts.push_back({px(x), line(y), 1, "MP needed"});
                continue;
            }
            if (r[0] == KindIcon) {
                char key[48];
                std::snprintf(key, sizeof(key), "module:icon/%u_%u_%u_%u_%u_%d", (a(0) & 0xFFFF) * 2, (a(0) >> 16) * 2, (a(1) & 0xFFFF) * 2,
                              (a(1) >> 16) * 2, a(2) & 15, int(zoom * 100));
                const int half = int(a(1) >> 16); // of its height: the sheets are twice as fine as the screen
                if (m.icons.size() < MenuIcons) {
                    m.icons.push_back({px(x), int(py(y + half) - half * zoom), key});
                    spots.push_back({x, y, px(x)});
                }
                continue;
            }
            // The game's digits are lower than its letters, and are drawn that much further down
            const int up = r[0] == KindNumber || r[0] == KindGlyph ? 3 : 0;
            Menu::Text t{px(x), line(y - up), int(a(0) & 7), {}};
            switch (r[0]) {
            case KindText:
                t.text = Text(data, 40);
                break;
            case KindLetter: { // one by one, in colours that run through the word: Limit
                const u8 c = u8(a(1));
                t.text = c ? Text(&c, 1) : " ";
                t.colour = 6;
                if (i && r[0] == r[-int(MailRecord)] && r[1] == r[1 - int(MailRecord)] && s16_at(r + 6 - MailRecord) == y && !m.texts.empty() &&
                    m.texts.back().y == t.y) {
                    m.texts.back().text += t.text;
                    continue;
                }
                break;
            }
            case KindNumber: { // to the right of its place, which has 14 for each of so many digits; the page's digits are DigitWidth
                const std::string n = std::to_string(a(0));
                t.x = px(x + 14 * std::max(int(a(1) & 15), int(n.size()))) - int(DigitWidth * m.size * double(n.size()));
                t.text = n;
                t.colour = int(a(2) & 7);
                break;
            }
            case KindGlyph:
                t.text = a(1) == 0xD5 ? ":" : "";
                break;
            default:
                break;
            }
            if (!t.text.empty() && m.texts.size() < MenuTexts) {
                if (r[0] == KindText)
                    spots.push_back({x, y, t.x});
                m.texts.push_back(std::move(t));
            }
        }
        if (dsmod_sdk::Le32(f.data() + 4)) {
            // It points at the first thing to its right in the nearest line: right before it, in the middle of the letters. Its own place is
            // for the game's letters and picture, which are not as large as these.
            const int hx = s16_at(f.data() + 8), hy = s16_at(f.data() + 10);
            const double grip = zoom * 0.7;
            const Spot* to = nullptr;
            for (const Spot& p : spots)
                if (p.x > hx + 8 && std::abs(p.y - hy) <= 24 && (!to || std::abs(p.y - hy) < std::abs(to->y - hy)))
                    to = &p;
            const Spot* first = to;
            for (const Spot& p : spots)
                if (to && p.x > hx + 8 && std::abs(p.y - to->y) <= 8 && p.x < first->x)
                    first = &p;
            m.hand = true;
            m.hand_x = std::max(4, first ? int(first->page_x - 48 * grip - m.size) : px(hx));
            m.hand_y = int((to ? py(to->y + LetterMiddle) : py(hy + 13)) - 13 * grip);
            m.hand_key = "module:icon/448_16_48_26_1_" + std::to_string(int(grip * 100));
        }
        std::string key = "module:menu/";
        for (const Box& b : all) {
            const int x0 = px(b.x) - MenuX, y0 = py(b.y) - MenuY, x1 = px(b.x + b.w) - MenuX, y1 = py(b.y + b.h) - MenuY;
            char one[48];
            std::snprintf(one, sizeof(one), "%s%d_%d_%d_%d", key.back() == '/' ? "" : "_", x0, y0, x1 - x0, y1 - y0);
            key += one;
        }
        m.boxes = std::move(key);
        menu_ = std::move(m);
        return true;
    }

    static bool ReadParty(const EdenDsmodHostApi& h, u16 mode, Member (&out)[3], int& count) {
        u8 ids[3];
        if (!Peek(h, Party, ids, 3))
            return false;
        for (int i = 0; i < 3; ++i) {
            u8 id = ids[i];
            const int face = id;
            if (id == 9 || id == 10)
                id -= 3; // young Cloud and Sephiroth use Cait Sith's and Vincent's records
            if (id > 8)
                continue;
            u8 r[CharSize];
            if (!Peek(h, Chars + id * CharSize, r, sizeof(r)))
                return false;
            Member m;
            m.on = true;
            m.face = face;
            m.level = r[1];
            m.name = Text(r + 0x10, 12);
            m.hp = dsmod_sdk::Le16(r + 0x2C);
            m.mp = dsmod_sdk::Le16(r + 0x30);
            m.hp_max = dsmod_sdk::Le16(r + 0x38);
            m.mp_max = dsmod_sdk::Le16(r + 0x3A);
            if (m.level < 1 || m.level > 99 || m.hp_max < 1 || m.hp_max > 9999 || m.mp_max > 999)
                continue; // no game loaded yet, or the record is being filled
            if (mode == ModeBattle)
                ReadFighter(h, i, m); // the save data only gets a battle's HP and MP when it ends
            m.hp = std::min(m.hp, m.hp_max);
            m.mp = std::min(m.mp, m.mp_max);
            out[i] = m;
            ++count;
        }
        return true;
    }

    static void ReadFighter(const EdenDsmodHostApi& h, int place, Member& m) {
        u8 a[ActorSize];
        if (!Peek(h, Actors + u32(place) * ActorSize, a, sizeof(a)))
            return;
        const int mp = dsmod_sdk::Le16(a + 0x28), mp_max = dsmod_sdk::Le16(a + 0x2A);
        const u32 hp = dsmod_sdk::Le32(a + 0x2C), hp_max = dsmod_sdk::Le32(a + 0x30);
        if (hp_max < 1 || hp_max > 9999 || hp > hp_max || mp_max > 999 || mp > mp_max)
            return; // the battle is not set up yet
        m.hp = int(hp);
        m.hp_max = int(hp_max);
        m.mp = mp;
        m.mp_max = mp_max;
        u8 g[8], open = 0, whose = 0xFF;
        u16 ready = 0;
        if (!Peek(h, Gauges + u32(place) * GaugeSize + 0x18, g, sizeof(g)) || !Peek(h, LimitReady, &ready, 2) || !Peek(h, CommandOpen, &open, 1) ||
            !Peek(h, CommandOf, &whose, 1))
            return;
        m.fighting = true;
        m.time = dsmod_sdk::Le16(g);
        m.limit = dsmod_sdk::Le16(g + 2);
        m.barrier = std::min<int>(dsmod_sdk::Le16(g + 4), 256);
        m.magic_barrier = std::min<int>(dsmod_sdk::Le16(g + 6), 256);
        m.limit_ready = ready >> place & 1;
        m.turn = open == 2 && whose == place;
        const u32 states = dsmod_sdk::Le32(a);
        m.has_barrier = states >> 16 & 1;
        m.has_magic_barrier = states >> 17 & 1;
        m.states = States(states);
    }

    void Publish(const EdenDsmodHostApi& h) const {
        const auto num = [&](const char* k, s64 v) { h.publish_i64(h.userdata, k, v); };
        // 0 the logo, 1 the party, 2 a battle. The page follows its changes, so the first samples say 0 even when a game is on already
        num("view", !loaded_ || samples_ < 3 ? 0 : battle_ ? 2 : 1);
        num("loaded", loaded_);
        num("battle", loaded_ && battle_);
        if (!loaded_)
            return;
        num("gil", gil_);
        char time[24];
        std::snprintf(time, sizeof(time), "%u:%02u", seconds_ / 3600, seconds_ / 60 % 60);
        h.publish_text(h.userdata, "time", time);
        h.publish_text(h.userdata, "place", place_.empty() ? "-" : place_.c_str());
        num("field", !battle_);
        PublishMenu(h);
        // Twice a second between the two looks of a full LIMIT
        const bool blink = std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count() / 250 % 2;
        for (int i = 0; i < 3; ++i) {
            const Member& m = party_[i];
            char k[16];
            const auto key = [&](const char* f) { std::snprintf(k, sizeof(k), "p%d.%s", i, f); return k; };
            num(key("on"), m.on);
            num(key("c.empty"), !m.on && !battle_);
            num(key("f.empty"), !m.on && battle_);
            h.publish_text(h.userdata, key("name"), m.name.c_str());
            char face[24];
            std::snprintf(face, sizeof(face), "module:face/%d", m.face);
            h.publish_text(h.userdata, key("face"), m.on ? face : "");
            num(key("lv"), m.level);
            num(key("hp"), m.hp);
            num(key("hpmax"), m.hp_max);
            num(key("mp"), m.mp);
            num(key("mpmax"), m.mp_max);
            // The game's own rule: HP and MP turn yellow at a quarter or less, red at 0 HP
            const bool ko = m.on && !m.hp, low = m.on && m.hp && m.hp * 4 <= m.hp_max;
            // The card has two layouts, c: calm, f: in a battle, and g: what the battle has set up of it
            num(key("g"), m.fighting);
            for (const bool f : {false, true}) {
                const bool on = m.on && battle_ == f;
                num(key(f ? "f" : "c"), on);
                num(key(f ? "f.ko" : "c.ko"), on && ko);
                num(key(f ? "f.low" : "c.low"), on && low);
                num(key(f ? "f.ok" : "c.ok"), on && !ko && !low);
            }
            num(key("turn"), m.on && m.turn);
            num(key("time"), m.time);
            num(key("charging"), m.fighting && m.time < 0xFFFF);
            num(key("charged"), m.fighting && m.time == 0xFFFF);
            num(key("limit"), m.limit_ready ? 0xFFFF : m.limit);
            num(key("filling"), m.fighting && !m.limit_ready);
            num(key("ready"), m.fighting && m.limit_ready && !blink);
            num(key("ready2"), m.fighting && m.limit_ready && blink);
            num(key("bar"), m.barrier);
            num(key("mbar"), m.magic_barrier);
            num(key("has"), m.fighting && m.has_barrier);
            num(key("mhas"), m.fighting && m.has_magic_barrier);
            h.publish_text(h.userdata, key("states"), m.states.c_str());
        }
    }

    void PublishMenu(const EdenDsmodHostApi& h) const {
        const auto num = [&](const char* k, s64 v) { h.publish_i64(h.userdata, k, v); };
        char k[16];
        const auto key = [&](char kind, std::size_t i, const char* f) { std::snprintf(k, sizeof(k), "%c%u.%s", kind, unsigned(i), f); return k; };
        num("menu.on", !menu_.boxes.empty());
        h.publish_text(h.userdata, "menu", menu_.boxes.c_str());
        for (std::size_t i = 0; i < menu_.texts.size(); ++i) {
            const auto& t = menu_.texts[i];
            // The game's text colours: grey, blue, red, purple, green, cyan, yellow, white. As a tag, the widgets being one a size
            static constexpr const char* Colours[] = {"8088A0", "60E8F0", "FF6060", "FF6060", "60E8F0", "60E8F0", "FFE040", "FFFFFF"};
            char size[4];
            std::snprintf(size, sizeof(size), "z%d", menu_.size);
            num(key('t', i, size), 1);
            num(key('t', i, "x"), t.x);
            num(key('t', i, "y"), t.y);
            h.publish_text(h.userdata, key('t', i, "s"), (std::string("{c:#FF") + Colours[t.colour] + "}" + t.text + "{/c}").c_str());
        }
        for (std::size_t i = 0; i < menu_.icons.size(); ++i) {
            num(key('i', i, "on"), 1);
            num(key('i', i, "x"), menu_.icons[i].x);
            num(key('i', i, "y"), menu_.icons[i].y);
            h.publish_text(h.userdata, key('i', i, "src"), menu_.icons[i].key.c_str());
        }
        num("hand", menu_.hand);
        h.publish_text(h.userdata, "hand.src", menu_.hand_key.c_str());
        num("hand.x", menu_.hand_x);
        num("hand.y", menu_.hand_y);
        num("scroll", menu_.scroll);
        num("scroll.x", menu_.scroll_x);
        num("scroll.y", menu_.scroll_y);
    }

    bool loaded_ = false, battle_ = false;
    Menu menu_;
    std::string shape_;
    int samples_ = 0;
    int missing_ = 0;
    Member party_[3];
    u32 gil_ = 0, seconds_ = 0;
    std::string place_;
    EdenDsmodHostExtensions mailbox_{};
};
void Configure(void* p, const EdenDsmodHostExtensions* e) {
    if (p)
        static_cast<Reader*>(p)->SetMailbox(e);
}

EdenDsmodBool SupportsBuild(const char* id) {
    if (!id)
        return EDEN_DSMOD_FALSE;
    for (int i = 0; i < 16; ++i)
        if ((id[i] >= 'a' && id[i] <= 'f' ? id[i] - 32 : id[i]) != Build[i])
            return EDEN_DSMOD_FALSE;
    return EDEN_DSMOD_TRUE;
}
void* Create(const EdenDsmodHostApi* h, const char*) {
    if (!dsmod_sdk::HostAbiMatches(h) || h->title_id != TitleId || !h->is_mapped || !h->read_memory || !h->publish_i64 ||
        !h->publish_text)
        return nullptr;
    return new (std::nothrow) Reader;
}
void Destroy(void* p) {
    if (p)
        static_cast<Reader*>(p)->HidePanel(false);
    delete static_cast<Reader*>(p);
}
void Sample(void* p, const EdenDsmodHostApi* h) {
    try {
        if (p && h)
            static_cast<Reader*>(p)->Sample(*h);
    } catch (...) { // out of memory: this sample is skipped
    }
}
void Tick(void*, const EdenDsmodHostApi*) {}

const EdenDsmodModuleApi Api{EDEN_DSMOD_MODULE_ABI_VERSION, sizeof(EdenDsmodModuleApi), 0, EDEN_DSMOD_MODULE_ABI_HASH, TitleId,
                             "FINAL FANTASY VII", EDEN_DSMOD_CAP_EXTENSIONS, &SupportsBuild, &Create, &Destroy, &Sample, &Tick};
const EdenDsmodModuleExtensions Extensions{EDEN_DSMOD_EXT_VERSION, sizeof(EdenDsmodModuleExtensions), EDEN_DSMOD_EXT_HASH,
                                           &Configure, &OnAction, &LoadImage};
} // namespace
DSMOD_SDK_EXPORT_MODULE(Api)
DSMOD_SDK_EXPORT_EXTENSIONS(Extensions)
