// ARM7 side of the DS Den demos: reads the X/Y buttons and the touchscreen and shares them
// with the ARM9 through main RAM. Original code, (c) 2026 Quill and Cell LLC, GPLv3.
typedef unsigned short u16;
typedef unsigned int u32;
#define REG16(a) (*(volatile u16*)(a))

#define REG_VCOUNT 0x04000006
#define REG_EXTKEYIN 0x04000136
#define REG_SPICNT 0x040001C0
#define REG_SPIDATA 0x040001C2

typedef struct {
    volatile u32 frame;
    volatile u16 extKeys;
    volatile u16 touchX;
    volatile u16 touchY;
    volatile u16 touching;
} Shared;
#define SHARED ((Shared*)0x023FE000)

static void spiWait(void) {
    while (REG16(REG_SPICNT) & 0x80) {}
}

// Reads one 12-bit touchscreen channel (0xD0 = X, 0x90 = Y).
static u32 tscRead(u16 cmd) {
    REG16(REG_SPICNT) = 0x8000 | 0x0800 | 0x0200 | 1;  // enable, hold chip select, touchscreen, 2 MHz
    REG16(REG_SPIDATA) = cmd;
    spiWait();
    REG16(REG_SPIDATA) = 0;
    spiWait();
    u32 hi = REG16(REG_SPIDATA);
    REG16(REG_SPICNT) = 0x8000 | 0x0200 | 1;           // last byte: release chip select
    REG16(REG_SPIDATA) = 0;
    spiWait();
    u32 lo = REG16(REG_SPIDATA);
    return ((hi & 0x7F) << 5) | ((lo & 0xFF) >> 3);
}

int main(void) {
    for (;;) {
        while (REG16(REG_VCOUNT) != 180) {}
        u16 ext = REG16(REG_EXTKEYIN);
        SHARED->extKeys = ext;
        if (!(ext & 0x40)) {
            u32 x = tscRead(0xD0) >> 4;
            u32 y = tscRead(0x90) >> 4;
            if (x > 255) x = 255;
            if (y > 191) y = 191;
            SHARED->touchX = (u16)x;
            SHARED->touchY = (u16)y;
            SHARED->touching = 1;
        } else {
            SHARED->touching = 0;
        }
        SHARED->frame++;
        while (REG16(REG_VCOUNT) == 180) {}
    }
}
