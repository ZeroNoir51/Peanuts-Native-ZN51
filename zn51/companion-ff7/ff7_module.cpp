// SPDX-License-Identifier: GPL-3.0-or-later
// FINAL FANTASY VII (0100A5B00BDC6000, update 1.0.3): the companion's reader. Read only: it never writes to the game.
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

struct Member {
    bool on = false;
    std::string name;
    int level = 0, hp = 0, hp_max = 0, mp = 0, mp_max = 0;
};

class Reader {
public:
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
    }

private:
    static bool ReadParty(const EdenDsmodHostApi& h, u16 mode, Member (&out)[3], int& count) {
        u8 ids[3];
        if (!Peek(h, Party, ids, 3))
            return false;
        for (int i = 0; i < 3; ++i) {
            u8 id = ids[i];
            if (id == 9 || id == 10)
                id -= 3; // young Cloud and Sephiroth use Cait Sith's and Vincent's records
            if (id > 8)
                continue;
            u8 r[CharSize];
            if (!Peek(h, Chars + id * CharSize, r, sizeof(r)))
                return false;
            Member m;
            m.on = true;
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
            num(key("lv"), m.level);
            num(key("hp"), m.hp);
            num(key("hpmax"), m.hp_max);
            num(key("mp"), m.mp);
            num(key("mpmax"), m.mp_max);
            // The game's own rule: HP and MP turn yellow at a quarter or less, red at 0 HP
            const bool ko = m.on && !m.hp, low = m.on && m.hp && m.hp * 4 <= m.hp_max;
            num(key("ko"), ko);
            num(key("low"), low);
            num(key("ok"), m.on && !ko && !low);
        }
    }

    bool loaded_ = false, battle_ = false;
    int missing_ = 0;
    Member party_[3];
    u32 gil_ = 0, seconds_ = 0;
    std::string place_;
};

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
void Destroy(void* p) { delete static_cast<Reader*>(p); }
void Sample(void* p, const EdenDsmodHostApi* h) {
    try {
        if (p && h)
            static_cast<Reader*>(p)->Sample(*h);
    } catch (...) { // out of memory: this sample is skipped
    }
}
void Tick(void*, const EdenDsmodHostApi*) {}

const EdenDsmodModuleApi Api{EDEN_DSMOD_MODULE_ABI_VERSION, sizeof(EdenDsmodModuleApi), 0, EDEN_DSMOD_MODULE_ABI_HASH, TitleId,
                             "FINAL FANTASY VII", 0, &SupportsBuild, &Create, &Destroy, &Sample, &Tick};
} // namespace
DSMOD_SDK_EXPORT_MODULE(Api)
