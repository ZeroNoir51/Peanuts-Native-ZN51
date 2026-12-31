// The companion on a made-up game in memory (no game data): the module in the real runtime, each page as a PNG.
//   ff7_test <package dir> <out dir> [romfs dir]     exit 0 when every check passed; with the player's own romfs the pages have their art
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <iterator>
#include <map>
#include <string>
#include <thread>
#include <vector>

#include <stb_image_write.h>
#include <sys/mman.h>

#include "peanuts_rt.h"

namespace {
constexpr uint64_t Main = 0x8000000000, Table = Main + 0x12EACE8;
constexpr uint32_t Save = 0xDBFD38;
constexpr size_t MainSize = 0x4000000, TextEnd = 0x1152660, BlockAt = 0x5000000; // main is at its real address here: the load plan is written into it
// every place the load plan patches (gen_plan.py), and what is there in the game
constexpr struct { uint64_t at; uint32_t was; } Sites[] = {
    {0xD148A8, 0x94012536}, {0xD15048, 0x940123E6}, {0xD14948, 0x9400179E}, {0xD150E8, 0x940020AE},
    {0xD1BA34, 0x97F68607}, {0xD1C65C, 0x97F682FD}, {0xABD250, 0xA9BE4FF4}, {0x10E3E30, 0xF81B0FF9},
    {0x10E4110, 0xF81C0FF7}, {0x10E3C90, 0xF0000F68}, {0xCE3E20, 0xFC190FE8}, {0xCB0D60, 0xFC1B0FE8},
    {0xCC6270, 0xFC1A0FE8}, {0x10E5CA0, 0xB0000F68}, {0xD74780, 0xA9BE4FF4},
    {0xF2AAF4, 0x940046C3},
};

struct Game {
    std::map<uint64_t, std::vector<uint8_t>> mem; // base -> bytes
    std::map<uint32_t, uint64_t> pages;
    uint64_t next = 0x7100000000;
    static uint8_t* Ptr(uint64_t a) { return reinterpret_cast<uint8_t*>(a); }
    Game() {
        if (mmap(Ptr(Main), BlockAt + 0x100000, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0) != Ptr(Main)) std::abort();
        for (const auto& s : Sites) std::memcpy(Ptr(Main + s.at), &s.was, 4);
    }
    static int Read(void* u, uint64_t a, void* out, size_t n) {
        if (a >= Main && a + n <= Main + BlockAt + 0x100000) { std::memcpy(out, Ptr(a), n); return 1; }
        auto& m = static_cast<Game*>(u)->mem;
        auto it = m.upper_bound(a);
        if (it == m.begin()) return 0;
        --it;
        if (a + n > it->first + it->second.size()) return 0;
        std::memcpy(out, it->second.data() + (a - it->first), n);
        return 1;
    }
    static int Write(void* u, uint64_t a, const void* in, size_t n) {
        if (a == Main + 0x12E60BA && n == 1) { std::memcpy(Ptr(a), in, 1); return 1; } // the booster, given back
        auto* g = static_cast<Game*>(u); // the star: HP, MP and LIMIT of the nine characters
        for (uint32_t c = Save + 0x54; c < Save + 0x54 + 9 * 0x84; c += 0x84)
            for (const auto& [o, z] : {std::pair{0x0Fu, 1u}, {0x2Cu, 2u}, {0x30u, 2u}})
                if (n == z && a == g->Where(c + o)) { std::memcpy(g->Pc(c + o), in, n); return 1; }
        if (n == 4 && a == g->Where(0xE2A120)) { std::memcpy(g->Pc(0xE2A120), in, 4); return 1; } // the world's fade, let go
        std::fprintf(stderr, "ff7_test: the companion wrote to the game\n"); std::abort();
    }
    static uint8_t* At(void*, uint64_t a, size_t n) { return a >= Main && a + n <= Main + BlockAt + 0x100000 ? Ptr(a) : nullptr; }
    // every page in a place of its own, apart from its neighbours: a read across two pages has to go through the table twice
    uint8_t* Pc(uint32_t pc) {
        uint64_t& p = pages[pc >> 12];
        if (!p) {
            p = next;
            next += 0x3000;
            mem[p].resize(0x1000);
            std::memcpy(Ptr(Table) + (pc >> 12) * 8, &p, 8);
        }
        return mem[p].data() + (pc & 0xFFF);
    }
    uint64_t Where(uint32_t pc) { Pc(pc); return pages[pc >> 12] + (pc & 0xFFF); }
    template <class T> void Set(uint32_t pc, T v) { for (size_t i = 0; i < sizeof(T); ++i) *Pc(pc + uint32_t(i)) = uint8_t(uint64_t(v) >> (8 * i)); }
    void Text(uint32_t pc, const char* s) { for (; *s; ++s) *Pc(pc++) = uint8_t(*s - 0x20); *Pc(pc) = 0xFF; }
    /// A window that says something: '\n' a line, '"' the marks of speech
    void Say(int w, int state, const std::string& s) {
        const uint32_t r = 0xCFF5B8 + w * 0x30, b = 0xCC0428 + w * 0x100;
        Set<uint32_t>(r, b); Set<uint16_t>(r + 0x2C, state);
        uint32_t at = b; bool open = true;
        for (char c : s) { *Pc(at++) = c == '\n' ? 0xE7 : c == '"' ? (open ? 0xB2 : 0xB3) : c == '\'' ? 0xB5 : uint8_t(c) >= 0x80 ? uint8_t(c) : uint8_t(c - 0x20); if (c == '"') open = !open; }
        *Pc(at) = 0xFF;
    }
    void Mode(uint16_t m) { Set<uint16_t>(0xCBF9DC, m); }
    void Char(int id, const char* name, int lv, int hp, int hpm, int mp, int mpm) {
        const uint32_t r = Save + 0x54 + id * 0x84;
        Set<uint8_t>(r, id); Set<uint8_t>(r + 1, lv); Text(r + 0x10, name);
        Set<uint16_t>(r + 0x2C, hp); Set<uint16_t>(r + 0x30, mp); Set<uint16_t>(r + 0x38, hpm); Set<uint16_t>(r + 0x3A, mpm);
    }
    void Party(int a, int b, int c) { Set<uint8_t>(Save + 0x4F8, a); Set<uint8_t>(Save + 0x4F9, b); Set<uint8_t>(Save + 0x4FA, c); }
    void Fighter(int i, int hp, int hpm, int mp, int mpm) {
        const uint32_t a = 0x9AB0DC + i * 0x68;
        Set<uint16_t>(a + 0x28, mp); Set<uint16_t>(a + 0x2A, mpm); Set<uint32_t>(a + 0x2C, hp); Set<uint32_t>(a + 0x30, hpm);
    }
    void Gauges(int i, int time, int limit, int barrier, int magic, uint32_t states) {
        const uint32_t g = 0xDBA498 + i * 0x440 + 0x18;
        Set<uint16_t>(g, time); Set<uint16_t>(g + 2, limit); Set<uint16_t>(g + 4, barrier); Set<uint16_t>(g + 6, magic);
        Set<uint32_t>(0x9AB0DC + i * 0x68, states);
    }
};

int failed = 0;
uint64_t block = 0; size_t block_size = 0;
void Check(bool ok, const char* what) { std::printf("%s: %s\n", ok ? "ok" : "FAILED", what); failed += !ok; }
/// The word the module keeps for guest/panel.c: above 0 the game leaves its battle panel out
uint32_t Hidden() { uint32_t v; std::memcpy(&v, Game::Ptr(block + block_size - 0x4000), 4); return v; }
uint8_t* Mail(uint32_t at) { return Game::Ptr(block + block_size - 0x4000 + at); }
uint32_t MapHidden() { uint32_t v; std::memcpy(&v, Game::Ptr(block + block_size - 0x4000 + 0x10), 4); return v; }
uint32_t Mail32(uint32_t at) { uint32_t v; std::memcpy(&v, Mail(at), 4); return v; }

// What guest/panel.c would write for one frame
struct Frame {
    std::vector<uint8_t> b = std::vector<uint8_t>(16);
    uint8_t* New(int kind, int window, int x, int y) {
        b.resize(b.size() + 64);
        uint8_t* r = b.data() + b.size() - 64;
        const int16_t at[2] = {int16_t(x), int16_t(y)};
        r[0] = uint8_t(kind); r[1] = uint8_t(window);
        std::memcpy(r + 4, at, 4);
        return r;
    }
    static void Args(uint8_t* r, uint32_t a, uint32_t b = 0, uint32_t c = 0, uint32_t d = 0) { const uint32_t v[] = {a, b, c, d}; std::memcpy(r + 8, v, 16); }
    void Text(int w, int x, int y, const char* s, int colour = 7) {
        uint8_t* r = New(1, w, x, y); Args(r, colour); r += 24;
        for (; *s; ++s) {
            if (uint8_t(*s) == 0xF8) { *r++ = 0xF8; *r++ = uint8_t(*++s); continue; } // a colour
            *r++ = uint8_t(*s - 0x20);
        }
        *r = 0xFF;
    }
    void Letters(int w, int x, int y, const char* s) { for (int i = 0; s[i]; ++i) Args(New(2, w, x + i * 14, y), uint32_t(i % 8), uint32_t(s[i] - 0x20)); }
    void Number(int w, int x, int y, int v, int digits, int colour = 7) { Args(New(3, w, x, y), v, digits, colour); }
    void Icon(int w, int x, int y, int u, int v, int iw, int ih, int palette = 1) { Args(New(4, w, x, y), u | v << 16, iw | ih << 16, palette); }
    void Scroll(int w, int shown, int rows, int first, int x, int y, int sw, int sh) {
        const int16_t v[] = {int16_t(shown), int16_t(rows), int16_t(first), int16_t(x), int16_t(y), int16_t(sw), int16_t(sh)};
        std::memcpy(New(5, w, 0, 0) + 24, v, 14);
    }
    void Glyph(int w, int x, int y) { Args(New(6, w, x, y), 7, 0xD5); }
    void Send(int hx = 0, int hy = 0) {
        const uint32_t head[2] = {uint32_t(b.size() / 64), hx || hy};
        const int16_t at[2] = {int16_t(hx), int16_t(hy)};
        std::memcpy(b.data(), head, 8); std::memcpy(b.data() + 8, at, 4);
        const uint32_t n = Mail32(8) + 1;
        std::memcpy(Mail(0x1000 + ((n - 1) & 1) * 0x1800), b.data(), b.size());
        std::memcpy(Mail(8), &n, 4);
    }
};
std::vector<uint32_t> last;

void Shot(PnRt* rt, const std::filesystem::path& out, int ticks = 90) {
    uint32_t w = 0, h = 0;
    for (int i = 0; i < ticks; ++i) {
        pn_rt_tick(rt);
        std::this_thread::sleep_for(std::chrono::milliseconds(16));
        uint32_t fw, fh;
        if (pn_rt_frame(rt, &fw, &fh, nullptr, 0)) {
            last.resize(size_t(fw) * fh);
            pn_rt_frame(rt, &w, &h, last.data(), last.size());
        }
    }
    w = 1240; h = 1080;
    if (last.size() != size_t(w) * h) { std::fprintf(stderr, "FAILED %s: no page\n", out.c_str()); ++failed; return; }
    std::vector<uint8_t> px;
    for (uint32_t p : last) px.insert(px.end(), {uint8_t(p >> 16), uint8_t(p >> 8), uint8_t(p), 255});
    stbi_write_png(out.c_str(), int(w), int(h), 4, px.data(), int(w) * 4);
}
void Page(PnRt* rt, const char* want, const char* when) {
    char s[256];
    pn_rt_status(rt, s, sizeof(s));
    const bool ok = std::strstr(s, (std::string("page=") + want).c_str()) != nullptr;
    std::printf("%s: %s [%s]\n", ok ? "ok" : "FAILED", when, s);
    failed += !ok;
}
struct Rect { int x, y, w, h; };
void Window(Game& g, int id, bool open, std::vector<Rect> boxes) {
    const uint32_t r = 0x91C340 + id * 0x98;
    g.Set<uint8_t>(0xDC2068 + id, open ? 2 : 0);
    if (!open) return;
    g.Set<int16_t>(r, 0); g.Set<int16_t>(r + 2, 344); g.Set<uint16_t>(r + 0x10, uint16_t(boxes.size()));
    uint32_t at = r + 0x12;
    for (const Rect& b : boxes) for (int v : {b.x, b.y - 344, b.w, b.h}) { g.Set<int16_t>(at, int16_t(v)); at += 2; }
}
int Pixels(uint32_t colour, int x0, int y0, int x1, int y1) {
    int n = 0;
    for (int y = y0; y < y1; ++y) for (int x = x0; x < x1; ++x) n += (last[size_t(y) * 1240 + x] & 0xFFFFFF) == colour;
    return n;
}
void Menus(Game& g, PnRt* rt, const std::filesystem::path& out) {
    // How x86 0x6D797C finds what a window shows
    const uint32_t cases[] = {0x6D79A5, 0x6D79AF, 0x6D79CF, 0x6D79D9, 0x6D7B1B, 0x6D7B45, 0x6D7B29};
    for (uint32_t i = 0; i < 7; ++i) g.Set<uint32_t>(0x6D7B5A + i * 4, cases[i]);
    for (uint32_t w = 0; w < 29; ++w) g.Set<uint8_t>(0x6D7B9E + w, 0);
    for (uint8_t i = 1; i < 7; ++i) g.Set<uint8_t>(0x6D7B9E + (i == 1 ? 1 : i + 3), i);
    g.Set<uint32_t>(0xDC3630, 0x91C340);
    Window(g, 0, true, {{0, 344, 640, 136}});
    Window(g, 1, true, {{120, 344, 190, 120}});
    const auto commands = [](Frame& f) {
        const char* names[] = {"Attack", "Magic", "Summon", "Item", "Steal", "Sense"};
        for (int i = 0; i < 6; ++i) f.Text(1, 156 + (i / 4) * 104 - (i / 4) * 16, 350 + (i % 4) * 24, names[i], i == 4 ? 0 : 7);
    };
    for (int i = 0; i < 8; ++i) pn_rt_tick(rt);
    Check(Mail32(4) == (1u << 1 | 1u << 5 | 1u << 6 | 1u << 7 | 1u << 9), "the menus are asked for, the arena is not");
    { Frame f; commands(f); f.Send(106, 350); }
    Shot(rt, out / "7-commands.png");
    Check(Pixels(0xFFFFFF, 20, 48, 1220, 364) > 500, "the commands are on the page");
    { // Limit instead of Attack, in letters of their own: the hand has to find it too
        const auto limit = [&](int hand) { Frame f; f.Letters(1, 156, 350, "Limit"); f.Text(1, 156, 374, "Magic"); f.Text(1, 156, 398, "Mug"); f.Text(1, 156, 422, "Item"); f.Send(106, hand); };
        limit(374); Shot(rt, out / "7-limit-magic.png"); const auto magic = last;
        limit(350); Shot(rt, out / "7-limit.png"); Check(last != magic, "the hand is at Limit, not at Magic");
    }
    Window(g, 5, true, {{70, 344, 470, 136}});
    { Frame f; commands(f); f.Scroll(5, 4, 320, 40, 515, 354, 20, 116);
      const char* names[] = {"Potion", "Hi-Potion", "Phoenix Down", "Grenade", "Ether"};
      for (int i = 0; i < 5; ++i) { f.Icon(5, 94, 356 + i * 32, 96, 112, 16, 16); f.Glyph(5, 366, 364 + i * 32); f.Number(5, 378, 364 + i * 32, i == 1 ? 5 : 12 + i, 2); f.Text(5, 130, 360 + i * 32, names[i], i == 3 ? 0 : 7); }
      f.Send(46, 360); }
    Shot(rt, out / "8-items.png");
    Window(g, 5, false, {});
    Window(g, 6, true, {{0, 344, 500, 136}, {500, 344, 140, 136}});
    { Frame f; commands(f); f.Scroll(6, 3, 18, 6, 476, 354, 20, 116);
      const char* names[] = {"Cure", "Fire", "Ice", "Lightning", "Restore", "Quake", "Bio", "Barrier", "Comet"};
      for (int i = 0; i < 9; ++i) f.Text(6, 42 + (i % 3) * 156, 368 + (i / 3) * 32, names[i], i > 6 ? 0 : 7);
      f.Icon(6, 534, 352, 0, 16, 40, 16); f.Number(6, 528, 388, 4, 3); f.Number(6, 578, 388, 50, 3); f.Icon(6, 570, 388, 216, 0, 4, 8); f.Send(2, 368); }
    Shot(rt, out / "9-magic.png");
    Window(g, 6, false, {});
    Window(g, 7, true, {{150, 344, 260, 100}});
    { Frame f; commands(f); f.Letters(7, 172, 352, "Limit"); f.Icon(7, 280, 352, 72, 16, 8, 8); f.Text(7, 180, 380, "Braver"); f.Text(7, 180, 410, "Cross-slash"); f.Send(136, 380); }
    Shot(rt, out / "10-limit.png");
    { Frame f; f.Icon(7, 170, 356, 56, 0, 24, 6); f.Icon(7, 228, 356, 200, 24, 26, 6); f.Icon(7, 280, 352, 64, 16, 8, 8); // as on a Thor
      f.Text(7, 180, 380, "\xF8\x02""Braver"); f.Text(7, 180, 410, "\xF8\x02""Cross-slash"); f.Send(136, 410); }
    Shot(rt, out / "10-limit-level.png");
    { Frame f; f.Send(); }
    Shot(rt, out / "11-nothing-written.png");
    Check(Pixels(0xFFFFFF, 20, 48, 1220, 364) == 0 && Pixels(0xB8C0D8, 20, 48, 1220, 364) == 0, "windows the game drew itself show no empty boxes");
    Window(g, 7, false, {});
    { Frame f; commands(f); f.Send(120, 350); }
    Shot(rt, out / "11-commands-again.png");
    const auto before = last;
    const auto same = [&] { int n = 0; for (int y = 48; y < 364; ++y) for (int x = 20; x < 1220; ++x) n += last[size_t(y) * 1240 + x] != before[size_t(y) * 1240 + x]; return n == 0; };
    Window(g, 6, true, {{0, 400, 100, 30}});
    g.Set<uint8_t>(0xDC2068 + 6, 1);
    Shot(rt, out / "11-opening.png");
    Check(same(), "a window that opens changes nothing until it has its size");
    g.Set<uint8_t>(0xDC2068 + 6, 3);
    Shot(rt, out / "11-closing.png");
    Check(same(), "nor does one that closes");
    Window(g, 6, false, {}); Window(g, 1, false, {});
    { Frame f; f.Send(); }
    Shot(rt, out / "12-closed.png");
    Check(Pixels(0xFFFFFF, 20, 48, 1220, 364) == 0, "closed menus leave nothing behind");
}
} // namespace

void Ticks(PnRt* rt, int n) { for (int i = 0; i < n; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); } }
/// The controller, for the runtime and as the game has it; the game turns its help when R3 is let go
void Pad(PnRt* rt, uint64_t b) {
    static uint64_t was = 0;
    const int32_t a[4] = {};
    pn_rt_pad_state(rt, 0, b, a);
    constexpr uint64_t At = Main + 0x4800000;
    const auto put = [](uint64_t at, uint64_t v) { std::memcpy(Game::Ptr(at), &v, 8); };
    put(Main + 0x1BEADB0, At); put(At + 8, At + 0x100); put(At + 0x100, At + 0x200); put(At + 0x288, At + 0x300);
    put(At + 0x300, Main + 0x12CBA60); put(At + 0x320, b);
    std::memset(Game::Ptr(At + 0x330), 0, 0x28);
    if (was & ~b & 1 << 5) *Game::Ptr(Main + 0x12E60BA) ^= 1;
    was = b;
}
bool Gated() { uint64_t b = 1; int32_t a[4] = {}; pn_rt_pad_gate(0, &b, a); return b == 0; }
void Tap(PnRt* rt, uint32_t x, uint32_t y) { for (int i = 0; i < 4; ++i) { pn_rt_touch(rt, 1, x, y, 1); Ticks(rt, 1); } pn_rt_touch(rt, 1, x, y, 0); Ticks(rt, 2); }
void Talks(Game& g, PnRt* rt, const std::filesystem::path& out) {
    constexpr uint64_t R3 = 1 << 5, Down = 1 << 15;
    uint8_t* boost = Game::Ptr(Main + 0x12E60BA);
    bool free = true; // the game has the controller all along
    const auto Press = [&](uint64_t b) { Pad(rt, b); Ticks(rt, 3); free &= !Gated(); };
    const auto Both = [&] { Press(Down); Press(R3 | Down); free &= !Gated(); Press(Down); Press(0); };
    g.Mode(1); g.Text(Save + 0xF0C, "Sector 7 Station");
    *boost = 0; Pad(rt, 0); Ticks(rt, 60);
    Both(); Shot(rt, out / "20-nothing-said.png"); Page(rt, "talk", "R3 + down opens the dialogue");
    Check(*boost == 0, "the game's own help stays off");
    Press(Down); Press(0); Press(1 << 1); Press(0); Ticks(rt, 30); Page(rt, "talk", "walking and B leave it open");
    Both(); Ticks(rt, 60); Page(rt, "field", "R3 + down closes it");
    // As the game types: a page grows, the next one starts over
    const std::string first = "Barret\n\"C'mon, newcomer.\nFollow me.\"", second = "Barret\n\"Second page!\"";
    for (size_t n = 1; n <= first.size(); n += 3) { g.Say(0, 2, first.substr(0, n)); Ticks(rt, 1); }
    g.Say(0, 14, first); Ticks(rt, 3);
    for (size_t n = 1; n <= second.size(); n += 2) { g.Say(0, 2, second.substr(0, n)); Ticks(rt, 1); }
    g.Say(0, 7, second); Ticks(rt, 2); g.Say(0, 0, ""); Ticks(rt, 2);
    for (int i = 0; i < 2; ++i) { g.Say(1, 2, "The same twice."); Ticks(rt, 2); g.Say(1, 0, ""); Ticks(rt, 2); }
    pn_rt_set_present(rt, 0); // nobody looks: it is kept all the same
    g.Say(2, 2, "Cloud\n\"Said while the page\nwas hidden\xA9\x02"); Ticks(rt, 3); g.Say(2, 0, ""); Ticks(rt, 2);
    pn_rt_set_present(rt, 1);
    g.Say(0, 2, "Which one?\n    \xFE\xD4""Red\xFE\xD9\n    Blue\xFE\x7F\xFF\x7F, please"); Ticks(rt, 3); g.Say(0, 0, ""); Ticks(rt, 30);
    *boost = 1; Both();
    Shot(rt, out / "21-said.png"); Page(rt, "talk", "what was said");
    Check(*boost == 1, "the game's own help stays on");
    Press(R3); Press(0); Ticks(rt, 20); Check(*boost == 0, "R3 alone turns it off"); Page(rt, "talk", "and leaves the page");
    Both(); Press(R3); Press(0); Ticks(rt, 20); Check(*boost == 1, "R3 right after the two still turns it on"); *boost = 0;
    Ticks(rt, 60); Page(rt, "field", "closed");
    g.Text(Save + 0xF0C, "Mako Reactor");
    for (int i = 0; i < 40; ++i) { g.Say(0, 2, "Jessie\n\"This is line number " + std::to_string(i) + " and it goes on for so long that the page has to break it in two.\""); Ticks(rt, 2); g.Say(0, 0, ""); Ticks(rt, 1); }
    Shot(rt, out / "22-field-button.png", 20);
    Both(); Shot(rt, out / "23-many.png");
    const auto bottom = last;
    for (uint32_t y = 400; y < 1000; y += 60) { pn_rt_touch(rt, 1, 600, y, 1); Ticks(rt, 1); }
    pn_rt_touch(rt, 1, 600, 1000, 0); Shot(rt, out / "24-up.png", 60);
    { size_t n = 0; for (size_t i = 0; i < last.size(); ++i) n += last[i] != bottom[i]; Check(n > 20000, "a finger scrolls to the lines before"); }
    Both(); Ticks(rt, 60); Both(); Ticks(rt, 60);
    g.Mode(2); Ticks(rt, 60); Page(rt, "battle", "a battle shows its page");
    Press(R3 | Down); Press(0); Check(*boost == 1, "in a battle R3 is the game's"); *boost = 0; Page(rt, "battle", "and the page stays");
    g.Mode(1); Ticks(rt, 60); Page(rt, "talk", "after it the dialogue is back");
    Both(); Ticks(rt, 60); Page(rt, "field", "closed again");
    Tap(rt, 620, 158); Ticks(rt, 60); Page(rt, "talk", "the button opens it by touch");
    Shot(rt, out / "26-touch.png", 5);
    // It follows what is being said
    const auto before = last;
    g.Say(0, 2, "Tifa\n\"Said while"); Ticks(rt, 3); Shot(rt, out / "27-live.png", 5);
    const auto half = last;
    Check(half != before, "what is said appears on the open page");
    g.Say(0, 2, "Tifa\n\"Said while the page is open.\""); Ticks(rt, 3); Shot(rt, out / "28-live.png", 5);
    Check(last != half, "letter by letter");
    for (int i = 0; i < 12; ++i) { g.Say(0, 2, "Tifa\n\"Another one, number " + std::to_string(i) + "\""); Ticks(rt, 2); g.Say(0, 0, ""); Ticks(rt, 1); }
    Shot(rt, out / "29-live-end.png", 5);
    Tap(rt, 1090, 70); Ticks(rt, 60); Page(rt, "field", "and closes it");
    Tap(rt, 620, 158); Ticks(rt, 60); Page(rt, "talk", "open by touch again");
    Both(); Page(rt, "field", "R3 + down closes it at once");
    g.Set<uint32_t>(0xE3A7D0, 0xE39A10); g.Mode(3); Ticks(rt, 60); Page(rt, "world", "on the world map"); Check(MapHidden() > 0, "the game's small map is out");
    Both(); Ticks(rt, 60); Page(rt, "talk", "the dialogue over the world map"); Check(MapHidden() == 0, "the game's small map is back meanwhile");
    Both(); Ticks(rt, 60); Page(rt, "world", "and the map again"); Check(MapHidden() > 0, "the small map is out again");
    g.Mode(1); Ticks(rt, 60);
    Check(free, "the game had the controller all along");
    // The star
    const auto word = [&](uint32_t pc) { return *g.Pc(pc) | *g.Pc(pc + 1) << 8; };
    const auto full = [&] {
        int n = 0;
        for (uint32_t c = Save + 0x54; c < Save + 0x54 + 9 * 0x84; c += 0x84)
            if (word(c + 0x38)) n += word(c + 0x2C) == word(c + 0x38) && word(c + 0x30) == word(c + 0x3A) && *g.Pc(c + 0x0F) == 0xFF ? 1 : -100;
        return n;
    };
    Check(full() < 0, "someone is hurt"); *boost = 0;
    Shot(rt, out / "32-star.png", 20);
    Tap(rt, 1155, 110); Check(full() > 0, "outside a battle the star fills everyone"); Check(*boost == 0, "without the game's help");
    Shot(rt, out / "33-star-on.png", 3); Ticks(rt, 40); Shot(rt, out / "34-star-after.png", 5);
    g.Set<uint32_t>(0xE3A7D0, 0xE39A10); g.Mode(3); Ticks(rt, 60); Shot(rt, out / "35-star-world.png", 5);
    g.Set<uint16_t>(Save + 0x54 + 0x2C, 1); Tap(rt, 1180, 60); Check(full() > 0, "on the world map too");
    Tap(rt, 1010, 60); Ticks(rt, 60); Page(rt, "talk", "the other button is next to it"); Both(); Ticks(rt, 60);
    // The world's fade left black
    const auto step = [&] { int32_t v; std::memcpy(&v, g.Pc(0xE2A120), 4); return v; };
    const auto dark = [&](int mode, int black, int by) { g.Set<uint32_t>(0xE045E4, mode); g.Set<int32_t>(0xE2BBB0, black); g.Set<int32_t>(0xE2A120, by); };
    dark(1, 0, 0); Ticks(rt, 200); Check(step() == 0, "a light world map is left alone");
    dark(1, 200, 16); Ticks(rt, 200); Check(step() == 16, "and a fade that moves");
    dark(2, 255, 0); Ticks(rt, 200); Check(step() == 0, "and the black on the way to the menu");
    dark(1, 255, 0); Ticks(rt, 60); Check(step() == 0, "and a short black"); Ticks(rt, 90); Check(step() == -16, "a black that stays is faded in");
    dark(1, 0, 0); Shot(rt, out / "37-fixed.png", 5);
    g.Set<uint16_t>(Save + 0x54 + 0x2C, 1);
    g.Mode(2); Ticks(rt, 60); Shot(rt, out / "36-star-battle.png", 5);
    Tap(rt, 1190, 30); Check(*boost == 1, "in a battle the game's help does it"); Ticks(rt, 40); Check(*boost == 0, "for a moment");
    Check(word(Save + 0x54 + 0x2C) == 1, "and nothing else is written there");
    *boost = 1; Tap(rt, 1190, 30); Ticks(rt, 40); Check(*boost == 1, "help that was on stays on"); *boost = 0;
    Tap(rt, 1190, 30); pn_rt_set_present(rt, 0); Ticks(rt, 40); Check(*boost == 0, "also when the page goes away meanwhile"); pn_rt_set_present(rt, 1);
    g.Mode(1); Ticks(rt, 60);
}

/// As many ticks as a wait takes on the device, without the wait
void Skip(PnRt* rt, int n) { while (n--) pn_rt_tick(rt); }
double Light() { double n = 0; for (uint32_t p : last) n += (p >> 16 & 255) + (p >> 8 & 255) + (p & 255); return n / double(last.size()) / 3; }
bool On(PnRt* rt, const char* page) { char s[256]; pn_rt_status(rt, s, sizeof(s)); return std::strstr(s, (std::string("page=") + page).c_str()); }
void Panel(Game& g, PnRt* rt, const std::filesystem::path& out) {
    constexpr int Minute = 3600;
    const auto stick = [](int i, float v) { std::memcpy(Game::Ptr(Main + 0x4800330 + i * 4), &v, 4); };
    const auto press = [&] { Pad(rt, 2); Ticks(rt, 2); Pad(rt, 0); };
    // The logo comes by itself: how many ticks until it does, and how long it stays
    const auto wait = [&](int most) { int n = 0; while (n < most && !On(rt, "waiting")) { pn_rt_tick(rt); ++n; } return n; };
    g.Mode(1); press(); Shot(rt, out / "40-light.png", 70); const double full = Light();
    // Dim: nothing pressed for two minutes
    Skip(rt, 2 * Minute - 200); Shot(rt, out / "41-almost.png", 70); Check(Light() > full * .98, "not dim before two minutes");
    Skip(rt, 200); Shot(rt, out / "42-dim.png", 80); const double dim = Light();
    std::printf("light %.1f, dim %.1f\n", full, dim); Check(dim < full * .4 && dim > full * .15, "dim after two minutes without a button");
    press(); Shot(rt, out / "43-button.png", 80); Check(Light() > full * .98, "a button brings the light back");
    Skip(rt, 2 * Minute); Ticks(rt, 70); stick(3, .2f); Shot(rt, out / "44-drift.png", 70); Check(Light() < full * .4, "a stick at rest does not");
    stick(3, .9f); Shot(rt, out / "44-stick.png", 80); Check(Light() > full * .98, "a stick does"); stick(3, 0);
    wait(6 * Minute); Skip(rt, 200); // the rest may be due by now
    press(); Skip(rt, 2 * Minute + 10); Ticks(rt, 70); Tap(rt, 300, 950); Shot(rt, out / "45-touch.png", 80); Check(Light() > full * .98, "a touch does, anywhere");
    for (int i = 0; i < 3; ++i) { stick(0, -1); Skip(rt, Minute); } Shot(rt, out / "46-held.png", 80); Check(Light() > full * .98, "a stick held for long is somebody playing"); stick(0, 0);
    // The rest: every five minutes
    wait(6 * Minute); Skip(rt, 200); Page(rt, "field", "after the rest the party is back");
    press(); int n = wait(6 * Minute); std::printf("the next rest after %d ticks\n", n + 200);
    Check(n + 200 > 5 * Minute - 60 && n + 200 < 5 * Minute + 200, "the next one five minutes later");
    Skip(rt, 200); press(); Skip(rt, 3 * Minute); press(); Skip(rt, 2 * Minute - 260); press();
    while (!On(rt, "waiting")) Ticks(rt, 1);
    Shot(rt, out / "47-logo.png", 45); Page(rt, "waiting", "the logo"); Check(Light() > 3, "it can be seen");
    Shot(rt, out / "48-back.png", 90); Page(rt, "field", "half a second later it is back"); Check(Light() > full * .98, "as light as before");
    { // as it is seen, tick by tick: dark, the logo whole for half a second, back
        press(); while (!On(rt, "waiting")) { pn_rt_tick(rt); }
        int whole = 0, ticks = 0; double most = 0; std::vector<double> seen;
        for (; ticks < 100; ++ticks) { Ticks(rt, 1); uint32_t w, h; if (pn_rt_frame(rt, &w, &h, nullptr, 0)) pn_rt_frame(rt, &w, &h, last.data(), last.size()); seen.push_back(Light()); if (On(rt, "waiting")) most = std::max(most, seen.back()); }
        for (double v : seen) whole += std::abs(v - most) < .05;
        std::printf("the logo whole for %d ticks\n", whole); Check(whole >= 30 && whole <= 50, "half a second of logo, and the ends of the two fades"); Skip(rt, 60); press();
    }
    // Never in a battle
    g.Mode(2); int seen = 0;
    for (int i = 0; i < 7 * Minute; ++i) { pn_rt_tick(rt); seen += !(i % 10) && !On(rt, "battle"); }
    Check(seen <= 2, "never in a battle, even when it is due"); Page(rt, "battle", "seven minutes of battle");
    press(); g.Mode(1); Ticks(rt, 60); Page(rt, "field", "not right after it"); n = wait(Minute); Check(n < 120, "but two seconds later"); std::printf("%d ticks\n", n);
    Skip(rt, 200);
    wait(6 * Minute); g.Mode(2); Ticks(rt, 40); Page(rt, "battle", "a battle that begins in the middle has its page at once"); Shot(rt, out / "49-battle.png", 60); Check(Light() > 20, "and its light");
    g.Mode(1); n = wait(4 * Minute); Check(n == 4 * Minute, "that one is not made up for");
    // With the dialogue open, and on the world map
    press(); Pad(rt, 1 << 15); Ticks(rt, 3); Pad(rt, 1 << 5 | 1 << 15); Ticks(rt, 3); Pad(rt, 0); Ticks(rt, 60); Page(rt, "talk", "the dialogue is open");
    wait(6 * Minute); Page(rt, "waiting", "it rests too"); Ticks(rt, 160); Page(rt, "talk", "and is open again");
    Pad(rt, 1 << 15); Ticks(rt, 3); Pad(rt, 1 << 5 | 1 << 15); Ticks(rt, 3); Pad(rt, 0); Ticks(rt, 60);
    g.Set<uint32_t>(0xE3A7D0, 0xE39A10); g.Mode(3); Ticks(rt, 60); wait(6 * Minute); Page(rt, "waiting", "and the world map");
    int shown = 0; for (int i = 0; i < 160; ++i) { Ticks(rt, 1); shown += MapHidden() == 0; } Page(rt, "world", "the map again"); Check(!shown, "the game's small map did not come up meanwhile");
    g.Mode(20); Ticks(rt, 60); Page(rt, "waiting", "the title"); Pad(rt, 0); Skip(rt, 2 * Minute + 60); Shot(rt, out / "50-title-dim.png", 80); const double logo = Light();
    press(); Shot(rt, out / "51-title.png", 80); Check(logo < Light() * .5, "the title goes dim too");
    g.Mode(1); g.Set<uint32_t>(0xE3A7D0, 0); press(); Ticks(rt, 60);
}

int main(int argc, char** argv) {
    if (argc != 3 && argc != 4) return 2;
    const std::filesystem::path out = argv[2];
    std::filesystem::create_directories(out);
    Game g;
    PnRtConfig c{};
    c.package_dir = argv[1];
    c.title_id = 0x0100A5B00BDC6000;
    c.build_id_hex = "8CAAD5A4E142D2B8EBC1811B5AF05125594B6839";
    c.main_base = Main; c.main_size = MainSize; c.panel_w = 1240; c.panel_h = 1080;
    c.memory.user = &g; c.memory.read = &Game::Read; c.memory.write = &Game::Write; c.memory.pointer_at = &Game::At;
    c.romfs_dir = argc == 4 ? argv[3] : nullptr;
    c.log_level = 2;
    c.helper.text_end = TextEnd;
    c.helper.code_rewritten = [](void*, uint64_t, size_t) { return 0; };
    c.helper.code_block = [](void*, size_t n) -> uint64_t { block = Main + BlockAt; block_size = n; return block; };
    c.guest.stop = [](void*, uint32_t) { return 1; };
    c.guest.resume = [](void*) {};
    c.guest.stopped_in = [](void*, uint64_t, uint64_t) { return 0; };
    PnRt* rt = pn_rt_create(&c);
    if (!rt) { std::fprintf(stderr, "FAILED: the package did not load\n"); return 1; }

    int patched = 0;
    for (const auto& s : Sites) {
        uint32_t w;
        std::memcpy(&w, Game::Ptr(Main + s.at), 4);
        const int64_t to = int64_t(Main + s.at) + (int64_t(int32_t(w << 6)) >> 6) * 4;
        patched += w != s.was && uint64_t(to) >= block && uint64_t(to) < block + 0x4000;
    }
    Check(block && patched == int(std::size(Sites)), "every patched place goes to guest/panel.c");
    if (!block) return 1;

    Shot(rt, out / "1-nothing-yet.png"); Page(rt, "waiting", "before the game sets its memory up");
    g.Mode(20);
    g.Party(0, 1, 0xFF);
    Shot(rt, out / "2-title.png"); Page(rt, "waiting", "the title screen");

    g.Char(0, "Cloud", 7, 302, 336, 54, 58); g.Char(1, "Barret", 6, 71, 334, 12, 34); g.Char(3, "Aeris", 8, 0, 277, 61, 75);
    g.Set<uint32_t>(Save + 0xB7C, 1234567); g.Set<uint32_t>(Save + 0xB80, 3 * 3600 + 7 * 60 + 9);
    g.Text(Save + 0xF0C, "Sector 7 Station"); g.Party(0, 1, 3); g.Mode(1);
    Shot(rt, out / "3-field.png"); Page(rt, "field", "a field with three members");
    Check(Hidden() == 0, "outside a battle the panel is left alone");

    g.Party(0, 0xFF, 0xFF);
    Shot(rt, out / "4-alone.png"); Page(rt, "field", "one member");

    g.Party(0, 1, 3); g.Mode(2); g.Set<uint8_t>(0xDC2069, 2); g.Set<uint8_t>(0xDC3C7C, 0); g.Set<uint16_t>(0x9A889E, 2);
    Shot(rt, out / "4-fade.png", 14);
    g.Fighter(0, 120, 336, 50, 58); g.Fighter(1, 80, 334, 30, 34);
    g.Gauges(0, 0xFFFF, 0x4000, 256, 100, 1 << 16 | 1 << 17 | 1 << 8); g.Gauges(1, 0x9000, 0xFF00, 0, 0, 1 << 3 | 1 << 5 | 1 << 13);
    Shot(rt, out / "5-battle-setting-up.png"); Page(rt, "battle", "a battle whose third member is not set up yet");
    Check(Hidden() == 0, "the panel stays until every member was read");
    g.Fighter(2, 277, 277, 61, 75); g.Gauges(2, 0x2000, 0, 0, 40, 0);
    Shot(rt, out / "5-battle.png"); Page(rt, "battle", "a battle");
    Check(Hidden() == 120, "in a battle the panel is left out");
    Check(Mail32(4) == 0, "tables that are not as known: the menus stay in the game");
    Menus(g, rt, out);
    pn_rt_set_present(rt, 0);
    { const uint32_t one = 1; std::memcpy(Game::Ptr(block + block_size - 0x4000), &one, 4); }
    for (int i = 0; i < 10; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Check(Hidden() == 1, "with the page hidden nothing keeps the panel out");
    pn_rt_set_present(rt, 1);
    for (int i = 0; i < 10; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Check(Hidden() == 120, "with the page back it is out again");

    // The world map: the player at Midgar's gate, walks north-east, a vehicle in the sea, and what is no vehicle
    const auto thing = [&](uint32_t at, uint32_t next, int kind, int x, int y, int area) {
        g.Set<uint32_t>(at, next); g.Set<uint32_t>(at + 0xC, uint32_t(x)); g.Set<uint32_t>(at + 0x14, uint32_t(y));
        g.Set<uint16_t>(at + 0x4A, uint16_t(area << 9 | 1 << 14 | 9)); g.Set<uint8_t>(at + 0x50, uint8_t(kind));
    };
    const uint8_t kinds[] = {0, 3, 5, 6, 13, 19};
    for (uint32_t i = 0; i < 6; ++i) g.Set<uint8_t>(0x96DF08 + i, kinds[i]);
    g.Set<uint32_t>(0xE045E8, 0); g.Set<uint32_t>(0xE3A7D0, 0);
    g.Mode(3);
    Shot(rt, out / "13-world-setting-up.png"); Page(rt, "field", "the world map is being set up");
    Check(MapHidden() == 0, "until it is read the small map stays");
    thing(0xE39A10, 0xE39AF0, 0, 184000, 124000, 0); thing(0xE39AF0, 0xE39BD0, 5, 160000, 90000, 17); thing(0xE39BD0, 0, 24, 100000, 100000, 3);
    g.Set<uint32_t>(0xE39A00, 0xE39A10); g.Set<uint32_t>(0xE3A7D0, 0xE39A10);
    Shot(rt, out / "14-world.png", 200); Page(rt, "world", "the world map");
    Check(MapHidden() == 120 && Hidden() == 0, "the small map is left out, the battle panel is not");
    Check(Pixels(0x5AF0FF, 640, 480, 710, 510) > 60 && Pixels(0x5AF0FF, 0, 116, 1240, 1080) < 600, "one vehicle, at its place");
    Check(Pixels(0xFF3C3C, 750, 615, 800, 660) > 100, "the player before the first step");
    thing(0xE39A10, 0xE39AF0, 0, 200000, 108000, 1);
    Shot(rt, out / "15-world-moved.png"); Page(rt, "world", "after some steps");
    Check(Pixels(0xFF3C3C, 0, 116, 1240, 1080) == 0 && Pixels(0xFFFFFF, 803, 530, 880, 610) > 100, "an arrow now");
    g.Set<uint32_t>(0xE045E8, 2);
    Shot(rt, out / "16-under-water.png"); Page(rt, "field", "under water");
    Check(MapHidden() == 0, "there the game's map stays");
    g.Set<uint32_t>(0xE045E8, 0);
    for (int i = 0; i < 10; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Check(MapHidden() == 120, "up again");
    g.Mode(2);
    Shot(rt, out / "17-battle-from-the-map.png"); Page(rt, "battle", "a battle on the way");
    Check(MapHidden() == 0 && Hidden() == 120, "the panel's turn");
    g.Mode(0);
    for (int i = 0; i < 10; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Page(rt, "battle", "a moment between two modules");
    Check(Hidden() == 0, "the battle is over: the panel is left alone");
    g.Mode(20);
    Shot(rt, out / "6-title-again.png"); Page(rt, "waiting", "back at the title screen");
    g.Mode(2);
    for (int i = 0; i < 40; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Check(Hidden() == 120, "another battle");
    g.Mode(1); g.Set<uint32_t>(0xE3A7D0, 0);
    const char* part = std::getenv("FF7_PART"); // "talks" or "panel": the two take a while, and need nothing of each other
    if (!part || !std::strcmp(part, "talks")) Talks(g, rt, out);
    if (!part || !std::strcmp(part, "panel")) Panel(g, rt, out);
    g.Mode(2); Ticks(rt, 40);
    pn_rt_destroy(rt);
    Check(Hidden() == 0, "the companion ends: the panel is left alone");
    std::printf("%s\n", failed ? "FAILED" : "all ok");
    return failed != 0;
}
