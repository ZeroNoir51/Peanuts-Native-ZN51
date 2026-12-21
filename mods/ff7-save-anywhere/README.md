# FF7 Save Anywhere

FINAL FANTASY VII (Switch) `0100A5B00BDC6000`, update 1.0.3, main build ID `8CAAD5A4E142D2B8`.

A 4-byte IPS patch on `main` (+0xD000FC, in the translated main menu, x86 `0x6CA346`):

    and w19, w8, #0xfffffbff  ->  and w19, w8, #0xfffff9ff

The menu copies the savemap's menu lock mask (`0xDC08FA`) into its working copy and already cleared bit 10 there; the patch clears bit 9 (Save) as well. Save is then available wherever the menu opens. The savemap is not changed, so turning the mod off restores the stock behaviour. It does not touch any word 7th Heaven NX patches, and applies on top of a 7HNX `main` (same build ID).

Install in Peanuts: Game page › Mods & Cheats › Mods › Add › A folder › `FF7 Save Anywhere` (shown as Code), then Build with mods.

Saving in the middle of a scripted scene can leave that save stuck on load: use a separate slot.

Tested on the AYN Odin 3 with 7HNX.
