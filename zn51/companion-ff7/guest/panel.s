// The battle panel (names, HP, MP, BARRIER, LIMIT, TIME) is the game's window 0. Each frame the game goes through its 32 windows and draws
// the open ones; the two calls that draw one come here instead. While the companion's page is up its module keeps a countdown running in the
// mailbox, and window 0 is left out as if it were closed; every other window, and all of them at 0, goes on to the game's own function.
// So the panel comes back by itself when the page is hidden or the module stops.
.text
.macro window                       // x86 stack: return address, list, window
        adrp x8, #0                 // mailbox
        add  x8, x8, #0
        ldr  w9, [x8]
        cbz  w9, 1f
        stp  x29, x30, [sp, #-32]!
        str  x19, [sp, #16]
        adrp x19, #0                // the game's x86 registers: pointer at main+0x12CE2B0
        ldr  x19, [x19]
        ldr  w0, [x19, #0x10]       // esp
        add  w0, w0, #8
        bl   .                      // x86 address -> pointer
        ldrh w9, [x0]
        cbnz w9, 2f
        adrp x8, #0
        add  x8, x8, #0
        ldr  w9, [x8]
        cbz  w9, 2f
        sub  w9, w9, #1
        str  w9, [x8]
        ldr  w9, [x19, #0x10]       // ret
        add  w9, w9, #4
        str  w9, [x19, #0x10]
        ldr  x19, [sp, #16]
        ldp  x29, x30, [sp], #32
        ret
2:      ldr  x19, [sp, #16]
        ldp  x29, x30, [sp], #32
1:      b    .                      // the game's own function
.endm
        window                      // for x86 0x6D82EA
        window                      // for x86 0x6D8359
