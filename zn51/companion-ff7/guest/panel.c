// The part of the companion that runs in the game (linked by gen_plan.py, installed by the package's load plan).
//
// Each frame of a battle the game goes through its 32 windows and draws the open ones. While the companion's page is up its module keeps a
// countdown running in the mailbox, and then
//   - window 0, the panel with names, HP, MP and gauges, is left out as if it were closed;
//   - the windows of the module's mask, the menus, run as always but draw nothing: every text, number, icon and scroll bar they would have
//     drawn is written down in the mailbox instead, with its place on the game's 640x480 screen, and so is the hand. The module shows them.
// On the world map a second countdown leaves out the small map in the corner, which the page shows large. The large one that the player asks
// for (Select) stays.
//
// Every other window goes on to the game's own function, and so does everything once the countdown is over: the panel and the menus come
// back by themselves when the page is hidden or the module stops.
//
// The game is a recompiled x86 program: a function finds its arguments on the x86 stack (return address first) and pops that address.
typedef unsigned char u8;
typedef unsigned short u16;
typedef unsigned int u32;
typedef short s16;

struct Regs { u32 eax, ecx, edx, pad, esp; };
enum { Most = 95 }; // records of a frame
struct Record {
    u8 kind, window;
    u16 pad;
    s16 x, y;
    u32 a[4];
    u8 text[40];
};
struct Frame {
    u32 count, hand; // hand: 1 when x, y is where it points
    s16 x, y;
    u32 pad;
    struct Record records[Most];
    u8 rest[0x30]; // the module finds the second frame 0x1800 after the first
};
_Static_assert(sizeof(struct Frame) == 0x1800, "MailFrameSize in ff7_module.cpp");
struct Mailbox {
    u32 countdown, mask; // the module's
    u32 frames;          // finished ones; the last is in frame[(frames - 1) & 1]
    u32 window;          // 1 + the window whose drawing is being written down, 0 = none
    u32 map;             // the module's: the countdown that leaves the small world map out
    u8 pad[0x1000 - 20];
    struct Frame frame[2];
};
_Static_assert(sizeof(struct Mailbox) == 0x4000, "the plan's mailbox");
enum { Text = 1, Letter, Number, Icon, Scroll, Glyph };

extern void* main_10fc3a0(u32 x86);  // x86 address -> pointer
extern void main_d5dd80(void);       // x86 0x6D82EA (list, window): draws a window
extern void main_d5dfe0(void);       // x86 0x6D8359: the same for the low resolution
extern void main_d3e340(void);       // x86 0x6D797C (list, window): only what is in it
extern void main_d1a7c0(void);       // x86 0x6CF5C5: after the windows, the hand
extern void main_d1d3a0(void);       // x86 0x6D0022: the same for the low resolution
extern void main_f3c600(void);       // x86 0x767D68: builds the world's map and its points for this frame
extern void main_abd250(void);       // x86 0x66E272: room for a drawing, eax = 0 when there is none

static inline struct Mailbox* Box(void) {
    struct Mailbox* p;
    __asm__("adrp %0, mailbox\n add %0, %0, :lo12:mailbox" : "=r"(p));
    return p;
}
static inline struct Regs* X86(void) {
    struct Regs* p;
    __asm__("adrp %0, main_12ce2b0\n ldr %0, [%0, :lo12:main_12ce2b0]" : "=r"(p));
    return p;
}
static inline u32 Arg(struct Regs* r, u32 i) { return *(u32*)main_10fc3a0(r->esp + 4 + i * 4); }
static inline void Return(struct Regs* r) { r->esp += 4; }

// 0xE3A898: which map is up: 0 the small one, 1 the large one, 2 none (the game then leaves this function at once too)
void world_map(void) {
    struct Mailbox* m = Box();
    if (m->map) {
        --m->map;
        if (*(u32*)main_10fc3a0(0xE3A898) == 0)
            return Return(X86());
    }
    main_f3c600();
}

static int Menu(struct Mailbox* m, u32 window) { return m->countdown && window && window < 32 && (m->mask >> window & 1); }
static struct Frame* Current(struct Mailbox* m) { return &m->frame[m->frames & 1]; }

void draw_window(void) {
    struct Mailbox* m = Box();
    if (m->countdown) {
        struct Regs* r = X86();
        const u32 w = Arg(r, 1) & 0xFFFF;
        if (!w)
            return Return(r);
        if (Menu(m, w)) {
            m->window = w + 1;
            main_d3e340(); // the same two arguments, and it returns for us
            m->window = 0;
            return;
        }
    }
    main_d5dd80();
}
void draw_window_low(void) {
    if (Box()->countdown) {
        struct Regs* r = X86();
        if (!(Arg(r, 1) & 0xFFFF))
            return Return(r);
    }
    main_d5dfe0();
}

static void Done(void) {
    struct Mailbox* m = Box();
    if (!m->countdown) {
        Current(m)->count = Current(m)->hand = 0;
        return;
    }
    --m->countdown;
    // The frame is there before its number, and the number before the next one starts. As stlr + ldar: the runtime takes no barriers (dmb).
    __atomic_store_n(&m->frames, m->frames + 1, __ATOMIC_SEQ_CST);
    (void)__atomic_load_n(&m->frames, __ATOMIC_SEQ_CST);
    Current(m)->count = Current(m)->hand = 0;
}
void after_windows(void) { main_d1a7c0(); Done(); }
void after_windows_low(void) { main_d1d3a0(); Done(); }

// Where the game asks for room to draw the hand (twice: its shadow, then itself). 0x91EF9C: the window that has the player's attention
void draw_hand(void) {
    struct Mailbox* m = Box();
    if (m->countdown && Menu(m, *(u16*)main_10fc3a0(0x91EF9C))) {
        struct Regs* r = X86();
        struct Frame* f = Current(m);
        f->x = *(s16*)main_10fc3a0(0xDC3C68);
        f->y = *(s16*)main_10fc3a0(0xDC3C6C);
        f->hand = 1;
        r->eax = 0;
        return Return(r);
    }
    main_abd250();
}

// The functions below stand in for the game's drawing functions while a menu is being written down
static struct Record* Add(struct Mailbox* m, struct Regs* r, u32 kind) {
    struct Frame* f = Current(m);
    if (f->count >= Most)
        return 0;
    struct Record* o = &f->records[f->count++];
    o->kind = (u8)kind;
    o->window = (u8)(m->window - 1);
    if (kind != Scroll) {
        o->x = (s16)Arg(r, 0);
        o->y = (s16)Arg(r, 1);
    }
    return o;
}
static void Copy(volatile u8* to, u32 from, u32 n, int text) {
    const u8* p = main_10fc3a0(from);
    for (u32 i = 0; i < n; ++i, ++from, ++p) {
        if (i && !(from & 0xFFF))
            p = main_10fc3a0(from);
        to[i] = *p;
        if (text && *p == 0xFF)
            return;
    }
    if (text)
        to[n - 1] = 0xFF;
}
void write_room(void) { // no room: whatever asked draws nothing
    struct Regs* r = X86();
    r->eax = 0;
    Return(r);
}
void write_text(void) { // x, y, text, colour, depth
    struct Regs* r = X86();
    struct Record* o = Add(Box(), r, Text);
    if (o) {
        o->a[0] = Arg(r, 3);
        Copy(o->text, Arg(r, 2), sizeof(o->text), 1);
    }
    Return(r);
}
void write_letter(void) { // x, y, colour, letter, depth; gives the x after it
    struct Regs* r = X86();
    struct Record* o = Add(Box(), r, Letter);
    if (o) {
        o->a[0] = Arg(r, 2);
        o->a[1] = Arg(r, 3);
    }
    r->eax = (Arg(r, 0) + 12) & 0xFFFF;
    Return(r);
}
void write_glyph(void) { // x, y, place in the font, colour, depth
    struct Regs* r = X86();
    struct Record* o = Add(Box(), r, Glyph);
    if (o) {
        o->a[0] = Arg(r, 3);
        o->a[1] = Arg(r, 2);
    }
    Return(r);
}
void write_number(void) { // x, y, value, digits, colour, depth
    struct Regs* r = X86();
    struct Record* o = Add(Box(), r, Number);
    if (o)
        for (u32 i = 0; i < 3; ++i)
            o->a[i] = Arg(r, 2 + i);
    Return(r);
}
void write_icon(void) { // x, y, u, v, width, height, palette, ...
    struct Regs* r = X86();
    struct Record* o = Add(Box(), r, Icon);
    if (o) {
        o->a[0] = Arg(r, 2) | Arg(r, 3) << 16;
        o->a[1] = Arg(r, 4) | Arg(r, 5) << 16;
        o->a[2] = Arg(r, 6);
        o->a[3] = Arg(r, 7);
    }
    Return(r);
}
void write_scroll(void) { // pointer to s16 rows shown, rows, first, x, y, width, height
    struct Regs* r = X86();
    struct Record* o = Add(Box(), r, Scroll);
    if (o)
        Copy(o->text, Arg(r, 0), 14, 0);
    Return(r);
}

// The first instruction of a drawing function comes here: x8, x9 are free at that point. `first` is the instruction that was there
// (.inst: a store of d8, which this file may not name).
#define ENTRY(name, instead, first, next)                                                                                                  \
    __asm__(".text\n.p2align 2\n.type " #name ", %function\n" #name ":\n adrp x8, mailbox\n add x8, x8, :lo12:mailbox\n ldr w9, [x8, #12]\n"    \
            " cbnz w9, 1f\n " first "\n b " #next "\n1: b " #instead "\n");
ENTRY(enter_room, write_room, "stp x20, x19, [sp, #-0x20]!", main_abd254)
ENTRY(enter_text, write_text, "str x25, [sp, #-0x50]!", main_10e3e34)
ENTRY(enter_text_2, write_text, "str x23, [sp, #-0x40]!", main_10e4114)
ENTRY(enter_letter, write_letter, "adrp x8, main_12d2000", main_10e3c94)
ENTRY(enter_glyph, write_glyph, ".inst 0xfc1a0fe8", main_cc6274)
ENTRY(enter_number, write_number, ".inst 0xfc190fe8", main_ce3e24)
ENTRY(enter_icon, write_icon, ".inst 0xfc1b0fe8", main_cb0d64)
ENTRY(enter_needed, write_icon, "adrp x8, main_12d2000", main_10e5ca4)
ENTRY(enter_scroll, write_scroll, "stp x20, x19, [sp, #-0x20]!", main_d74784)
