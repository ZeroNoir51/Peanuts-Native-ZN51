// The companion on a made-up game in memory (no game data): the module in the real runtime, each page as a PNG.
//   ff7_test <package dir> <out dir> [romfs dir]     exit 0 when every check passed; with the player's own romfs the pages have their art
#include <chrono>
#include <cstdio>
#include <cstring>
#include <filesystem>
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
constexpr uint64_t Calls[] = {0xD148A8, 0xD15048};
constexpr uint32_t Were[] = {0x94012536, 0x940123E6};

struct Game {
    std::map<uint64_t, std::vector<uint8_t>> mem; // base -> bytes
    std::map<uint32_t, uint64_t> pages;
    uint64_t next = 0x7100000000;
    static uint8_t* Ptr(uint64_t a) { return reinterpret_cast<uint8_t*>(a); }
    Game() {
        if (mmap(Ptr(Main), BlockAt + 0x100000, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0) != Ptr(Main)) std::abort();
        for (int i = 0; i < 2; ++i) std::memcpy(Ptr(Main + Calls[i]), &Were[i], 4);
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
    static int Write(void*, uint64_t, const void*, size_t) { std::fprintf(stderr, "ff7_test: the companion wrote to the game\n"); std::abort(); }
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
    template <class T> void Set(uint32_t pc, T v) { for (size_t i = 0; i < sizeof(T); ++i) *Pc(pc + uint32_t(i)) = uint8_t(uint64_t(v) >> (8 * i)); }
    void Text(uint32_t pc, const char* s) { for (; *s; ++s) *Pc(pc++) = uint8_t(*s - 0x20); *Pc(pc) = 0xFF; }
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
/// The word the module keeps for guest/panel.s: above 0 the game leaves its battle panel out
uint32_t Hidden() { uint32_t v; std::memcpy(&v, Game::Ptr(block + block_size - 0x4000), 4); return v; }
std::vector<uint32_t> last;

void Shot(PnRt* rt, const std::filesystem::path& out) {
    uint32_t w = 0, h = 0;
    for (int i = 0; i < 90; ++i) {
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
} // namespace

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

    for (const uint64_t at : Calls) {
        uint32_t w;
        std::memcpy(&w, Game::Ptr(Main + at), 4);
        Check(block && w == (0x94000000 | uint32_t((block + (at == Calls[1]) * 28 * 4 - (Main + at)) / 4)), "drawing a window goes to guest/panel.s");
    }
    if (!block) return 1;

    Shot(rt, out / "1-nothing-yet.png"); Page(rt, "waiting", "before the game sets its memory up");
    g.Mode(20);
    g.Party(0, 1, 0xFF);
    Shot(rt, out / "2-title.png"); Page(rt, "waiting", "the title screen");

    g.Char(0, "Cloud", 7, 302, 336, 54, 58); g.Char(1, "Barret", 6, 71, 334, 12, 34); g.Char(3, "Aeris", 8, 0, 277, 61, 75);
    g.Set<uint32_t>(Save + 0xB7C, 1234567); g.Set<uint32_t>(Save + 0xB80, 3 * 3600 + 7 * 60 + 9);
    g.Text(Save + 0xF0C, "Sector 7 Station"); g.Party(0, 1, 3); g.Mode(1);
    Shot(rt, out / "3-field.png"); Page(rt, "party", "a field with three members");
    Check(Hidden() == 0, "outside a battle the panel is left alone");

    g.Party(0, 0xFF, 0xFF);
    Shot(rt, out / "4-alone.png"); Page(rt, "party", "one member");

    g.Party(0, 1, 3); g.Mode(2); g.Set<uint8_t>(0xDC2069, 2); g.Set<uint8_t>(0xDC3C7C, 0); g.Set<uint16_t>(0x9A889E, 2);
    g.Fighter(0, 120, 336, 50, 58); g.Fighter(1, 80, 334, 30, 34);
    g.Gauges(0, 0xFFFF, 0x4000, 256, 100, 1 << 16 | 1 << 17 | 1 << 8); g.Gauges(1, 0x9000, 0xFF00, 0, 0, 1 << 3 | 1 << 5 | 1 << 13);
    Shot(rt, out / "5-battle-setting-up.png"); Page(rt, "party", "a battle whose third member is not set up yet");
    Check(Hidden() == 0, "the panel stays until every member was read");
    g.Fighter(2, 277, 277, 61, 75); g.Gauges(2, 0x2000, 0, 0, 40, 0);
    Shot(rt, out / "5-battle.png"); Page(rt, "party", "a battle");
    Check(Hidden() == 120, "in a battle the panel is left out");
    pn_rt_set_present(rt, 0);
    { const uint32_t one = 1; std::memcpy(Game::Ptr(block + block_size - 0x4000), &one, 4); }
    for (int i = 0; i < 10; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Check(Hidden() == 1, "with the page hidden nothing keeps the panel out");
    pn_rt_set_present(rt, 1);
    for (int i = 0; i < 10; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Check(Hidden() == 120, "with the page back it is out again");

    g.Mode(0);
    for (int i = 0; i < 10; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Page(rt, "party", "a moment between two modules");
    Check(Hidden() == 0, "the battle is over: the panel is left alone");
    g.Mode(20);
    Shot(rt, out / "6-title-again.png"); Page(rt, "waiting", "back at the title screen");
    g.Mode(2);
    for (int i = 0; i < 40; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Check(Hidden() == 120, "another battle");
    pn_rt_destroy(rt);
    Check(Hidden() == 0, "the companion ends: the panel is left alone");
    std::printf("%s\n", failed ? "FAILED" : "all ok");
    return failed != 0;
}
