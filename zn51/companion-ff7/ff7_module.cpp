// SPDX-License-Identifier: GPL-3.0-or-later
// FINAL FANTASY VII (0100A5B00BDC6000, update 1.0.3): the companion's reader. It only reads the game's data. While its page is
// up it asks for the game's own battle panel to be left out, through the package's load plan (guest/panel.s); nothing else is written.
//
// The Switch game is the PC game recompiled, and it still names its data by the PC's 32-bit addresses. main turns one into a
// real pointer with a table of 4 KiB pages (its function at main+0x10FC3A0): host = table[pc >> 12] + (pc & 0xFFF), the table
// at main+0x12EACE8 (.bss). Peek() does the same, so every address below is the PC game's own.
#include <algorithm>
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
constexpr u32 PanelHidden = 120;      // the countdown of guest/panel.s, in frames: two seconds at 60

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

// Keys: "module:face/<character id>" and "module:title"
EdenDsmodBool LoadImage(void*, const EdenDsmodHostApi* h, const char* key, void* to, EdenDsmodImageSink sink) {
    try {
        if (!h || !key || !sink || !h->read_romfs)
            return EDEN_DSMOD_FALSE;
        const std::string_view k{key};
        constexpr std::string_view Face = "module:face/";
        const bool title = k == "module:title";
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
    std::string states;
};

class Reader {
public:
    void SetMailbox(const EdenDsmodHostExtensions* e) {
        if (e && e->store_u32 && e->mailbox_size >= 4)
            mailbox_ = *e;
    }
    void HidePanel(bool hide) {
        if (mailbox_.store_u32)
            mailbox_.store_u32(mailbox_.userdata, 0, hide ? PanelHidden : 0);
    }
    void Sample(const EdenDsmodHostApi& h) {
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
        Publish(h);
        // Only when everything the panel shows was read for every member
        HidePanel(battle_ && std::all_of(party_, party_ + 3, [](const Member& m) { return !m.on || m.fighting; }));
    }

private:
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
        m.states = States(dsmod_sdk::Le32(a));
    }

    void Publish(const EdenDsmodHostApi& h) const {
        const auto num = [&](const char* k, s64 v) { h.publish_i64(h.userdata, k, v); };
        num("loaded", loaded_);
        num("battle", loaded_ && battle_);
        if (!loaded_)
            return;
        num("gil", gil_);
        char time[24];
        std::snprintf(time, sizeof(time), "%u:%02u", seconds_ / 3600, seconds_ / 60 % 60);
        h.publish_text(h.userdata, "time", time);
        h.publish_text(h.userdata, "place", place_.empty() ? "-" : place_.c_str());
        for (int i = 0; i < 3; ++i) {
            const Member& m = party_[i];
            char k[16];
            const auto key = [&](const char* f) { std::snprintf(k, sizeof(k), "p%d.%s", i, f); return k; };
            num(key("on"), m.on);
            num(key("empty"), !m.on);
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
            // The card has two layouts, c: calm, f: fighting
            for (const bool f : {false, true}) {
                const bool on = m.on && m.fighting == f;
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
            num(key("ready"), m.fighting && m.limit_ready);
            num(key("bar"), m.barrier);
            num(key("mbar"), m.magic_barrier);
            h.publish_text(h.userdata, key("states"), m.states.c_str());
        }
    }

    bool loaded_ = false, battle_ = false;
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
