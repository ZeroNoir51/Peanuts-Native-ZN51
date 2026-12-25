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

#include "peanuts_rt.h"

namespace {
constexpr uint64_t Main = 0x8000000000, Table = Main + 0x12EACE8;
constexpr uint32_t Save = 0xDBFD38;

struct Game {
    std::map<uint64_t, std::vector<uint8_t>> mem; // base -> bytes
    std::map<uint32_t, uint64_t> pages;
    uint64_t next = 0x7100000000;
    Game() { mem[Main].resize(0x3000000); }
    static int Read(void* u, uint64_t a, void* out, size_t n) {
        auto& m = static_cast<Game*>(u)->mem;
        auto it = m.upper_bound(a);
        if (it == m.begin()) return 0;
        --it;
        if (a + n > it->first + it->second.size()) return 0;
        std::memcpy(out, it->second.data() + (a - it->first), n);
        return 1;
    }
    static int Write(void*, uint64_t, const void*, size_t) { std::fprintf(stderr, "ff7_test: the companion wrote to the game\n"); std::abort(); }
    static uint8_t* At(void*, uint64_t, size_t) { return nullptr; }
    // every page in a place of its own, apart from its neighbours: a read across two pages has to go through the table twice
    uint8_t* Pc(uint32_t pc) {
        uint64_t& p = pages[pc >> 12];
        if (!p) {
            p = next;
            next += 0x3000;
            mem[p].resize(0x1000);
            std::memcpy(mem[Main].data() + (Table - Main) + (pc >> 12) * 8, &p, 8);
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
};

int failed = 0;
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
    c.main_base = Main; c.main_size = 0x3000000; c.panel_w = 1240; c.panel_h = 1080;
    c.memory.user = &g; c.memory.read = &Game::Read; c.memory.write = &Game::Write; c.memory.pointer_at = &Game::At;
    c.romfs_dir = argc == 4 ? argv[3] : nullptr;
    c.log_level = 2;
    PnRt* rt = pn_rt_create(&c);
    if (!rt) { std::fprintf(stderr, "FAILED: the package did not load\n"); return 1; }

    Shot(rt, out / "1-nothing-yet.png"); Page(rt, "waiting", "before the game sets its memory up");
    g.Mode(20);
    g.Party(0, 1, 0xFF);
    Shot(rt, out / "2-title.png"); Page(rt, "waiting", "the title screen");

    g.Char(0, "Cloud", 7, 302, 336, 54, 58); g.Char(1, "Barret", 6, 71, 334, 12, 34); g.Char(3, "Aeris", 8, 0, 277, 61, 75);
    g.Set<uint32_t>(Save + 0xB7C, 1234567); g.Set<uint32_t>(Save + 0xB80, 3 * 3600 + 7 * 60 + 9);
    g.Text(Save + 0xF0C, "Sector 7 Station"); g.Party(0, 1, 3); g.Mode(1);
    Shot(rt, out / "3-field.png"); Page(rt, "party", "a field with three members");

    g.Party(0, 0xFF, 0xFF);
    Shot(rt, out / "4-alone.png"); Page(rt, "party", "one member");

    g.Party(0, 1, 0xFF); g.Mode(2); g.Fighter(0, 120, 336, 50, 58); g.Fighter(1, 334, 334, 30, 34);
    Shot(rt, out / "5-battle.png"); Page(rt, "party", "a battle");

    g.Mode(0);
    for (int i = 0; i < 10; ++i) { pn_rt_tick(rt); std::this_thread::sleep_for(std::chrono::milliseconds(16)); }
    Page(rt, "party", "a moment between two modules");
    g.Mode(20);
    Shot(rt, out / "6-title-again.png"); Page(rt, "waiting", "back at the title screen");
    pn_rt_destroy(rt);
    std::printf("%s\n", failed ? "FAILED" : "all ok");
    return failed != 0;
}
