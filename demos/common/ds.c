// Tiny bare-metal DS library for the DS Den demo games. Original code, (c) 2026 Quill and Cell LLC, GPLv3.
#include "ds.h"

u16 canvas[W * H] __attribute__((aligned(32)));
u16* ds_bg;
s16 dirtyMin[H], dirtyMax[H];
static s16 prevMin[H], prevMax[H];
static u32 rngState = 0x1234567u;

#define REG_DISPCNT_A 0x04000000
#define REG_DISPCNT_B 0x04001000
#define REG_VCOUNT 0x04000006
#define REG_KEYINPUT 0x04000130
#define REG_POWCNT1 0x04000304
#define REG_VRAMCNT_A 0x04000240
#define REG_VRAMCNT_C 0x04000242
#define REG_BG3CNT_B 0x0400100E
#define REG_BG3PA_B 0x04001030
#define REG_BG3PB_B 0x04001032
#define REG_BG3PC_B 0x04001034
#define REG_BG3PD_B 0x04001036
#define REG_BG3X_B 0x04001038
#define REG_BG3Y_B 0x0400103C
#define REG_DMA3SAD 0x040000D4
#define REG_DMA3DAD 0x040000D8
#define REG_DMA3CNT 0x040000DC

#define VRAM_TOP ((u16*)0x06800000)     // bank A as a plain framebuffer
#define VRAM_BOTTOM ((u16*)0x06200000)  // bank C as the sub engine's bitmap background

void ds_init(void) {
    REG16(REG_POWCNT1) = 0x820F;      // both 2D engines on, engine A on the top screen
    REG8(REG_VRAMCNT_A) = 0x80;       // bank A: LCDC (framebuffer)
    REG8(REG_VRAMCNT_C) = 0x84;       // bank C: sub engine BG
    REG32(REG_DISPCNT_A) = 0x00020000;  // display mode 2: show VRAM bank A directly
    REG32(REG_DISPCNT_B) = 0x00010000 | 5 | (1 << 11);  // graphics on, mode 5, BG3 on
    REG16(REG_BG3CNT_B) = (1 << 14) | (1 << 7) | (1 << 2);  // 256x256 direct-color bitmap
    REG16(REG_BG3PA_B) = 256;
    REG16(REG_BG3PB_B) = 0;
    REG16(REG_BG3PC_B) = 0;
    REG16(REG_BG3PD_B) = 256;
    REG32(REG_BG3X_B) = 0;
    REG32(REG_BG3Y_B) = 0;
    rngState ^= SHARED->frame * 2654435761u;
    for (int y = 0; y < H; y++) { dirtyMin[y] = W; dirtyMax[y] = -1; }
}

// The data cache is write-through, so after a DMA write the stale cached copy can just be dropped.
static inline void dcache_invalidate(void) {
    __asm__ volatile("mcr p15, 0, %0, c7, c6, 0" :: "r"(0) : "memory");
}

void dma_copy(void* dst, const void* src, u32 bytes) {
    REG32(REG_DMA3SAD) = (u32)src;
    REG32(REG_DMA3DAD) = (u32)dst;
    REG32(REG_DMA3CNT) = 0x84000000u | (bytes >> 2);  // enable, 32-bit, immediate
    while (REG32(REG_DMA3CNT) & 0x80000000u) {}
    dcache_invalidate();
}

void dma_fill(void* dst, u32 value32, u32 bytes) {
    static volatile u32 src;
    src = value32;
    REG32(REG_DMA3SAD) = (u32)&src;
    REG32(REG_DMA3DAD) = (u32)dst;
    REG32(REG_DMA3CNT) = 0x85000000u | (bytes >> 2);  // fixed source
    while (REG32(REG_DMA3CNT) & 0x80000000u) {}
    dcache_invalidate();
}

static void dma_raw(void* dst, const void* src, u32 words) {
    REG32(REG_DMA3SAD) = (u32)src;
    REG32(REG_DMA3DAD) = (u32)dst;
    REG32(REG_DMA3CNT) = 0x84000000u | words;
    while (REG32(REG_DMA3CNT) & 0x80000000u) {}
}

static void reset_dirty(void) {
    for (int y = 0; y < H; y++) { dirtyMin[y] = W; dirtyMax[y] = -1; prevMin[y] = W; prevMax[y] = -1; }
}

static void wait_vblank(void) {
    while (REG16(REG_VCOUNT) == SCREEN_H) {}
    while (REG16(REG_VCOUNT) != SCREEN_H) {}
}

void ds_set_background(u16* bg) {
    ds_bg = bg;
    dma_copy(bg, canvas, W * H * 2);
    wait_vblank();
    dma_raw(VRAM_TOP, canvas, W * SCREEN_H / 2);
    dma_raw(VRAM_BOTTOM, canvas + W * SCREEN_H, W * SCREEN_H / 2);
    reset_dirty();
}

// Only rows/spans drawn this frame or last frame are sent, so a mostly-still scene is cheap.
void ds_present(void) {
    wait_vblank();
    for (int y = 0; y < H; y++) {
        int a = dirtyMin[y] < prevMin[y] ? dirtyMin[y] : prevMin[y];
        int b = dirtyMax[y] > prevMax[y] ? dirtyMax[y] : prevMax[y];
        if (b < a) continue;
        a &= ~1;
        b |= 1;
        u16* dst = (y < SCREEN_H ? VRAM_TOP + y * W : VRAM_BOTTOM + (y - SCREEN_H) * W) + a;
        dma_raw(dst, canvas + y * W + a, (u32)(b - a + 1) >> 1);
    }
    // restore what was drawn this frame so the next frame starts from the clean background
    for (int y = 0; y < H; y++) {
        int a = dirtyMin[y], b = dirtyMax[y];
        prevMin[y] = (s16)a;
        prevMax[y] = (s16)b;
        dirtyMin[y] = W;
        dirtyMax[y] = -1;
        if (b < a || !ds_bg) continue;
        a &= ~1;
        b |= 1;
        u32* d = (u32*)(canvas + y * W + a);
        const u32* s = (const u32*)(ds_bg + y * W + a);
        for (int n = (b - a + 1) >> 1; n > 0; n--) *d++ = *s++;
    }
}

u32 ds_keys(void) {
    u32 k = (~REG16(REG_KEYINPUT)) & 0x3FF;
    u16 ext = SHARED->extKeys;
    if (!(ext & 1)) k |= K_X;
    if (!(ext & 2)) k |= K_Y;
    return k;
}

int ds_touch(int* x, int* y) {
    if (!SHARED->touching) return 0;
    *x = SHARED->touchX;
    *y = SHARED->touchY;
    return 1;
}

u32 ds_rand(void) {
    u32 x = rngState;
    x ^= x << 13; x ^= x >> 17; x ^= x << 5;
    rngState = x;
    return x;
}

void rect(int x, int y, int w, int h, u16 c) {
    if (x < 0) { w += x; x = 0; }
    if (y < 0) { h += y; y = 0; }
    if (x + w > W) w = W - x;
    if (y + h > H) h = H - y;
    if (w <= 0 || h <= 0) return;
    for (int j = 0; j < h; j++) {
        u16* row = canvas + (y + j) * W + x;
        for (int i = 0; i < w; i++) row[i] = c;
        mark(x, x + w - 1, y + j);
    }
}

void circle(int cx, int cy, int r, u16 c) {
    for (int dy = -r; dy <= r; dy++) {
        int span = 0;
        while ((span + 1) * (span + 1) + dy * dy <= r * r + r) span++;
        rect(cx - span, cy + dy, span * 2 + 1, 1, c);
    }
}

void ring(int cx, int cy, int r, u16 c) {
    for (int dy = -r; dy <= r; dy++) {
        for (int dx = -r; dx <= r; dx++) {
            int d = dx * dx + dy * dy;
            if (d <= r * r + r && d >= (r - 1) * (r - 1)) px(cx + dx, cy + dy, c);
        }
    }
}

void tri_down(int cx, int top, int halfw, int h, u16 c) {
    for (int j = 0; j < h; j++) {
        int hw = halfw - (halfw * j) / h;
        rect(cx - hw, top + j, hw * 2 + 1, 1, c);
    }
}

void tri_up(int cx, int bottom, int halfw, int h, u16 c) {
    for (int j = 0; j < h; j++) {
        int hw = halfw - (halfw * j) / h;
        rect(cx - hw, bottom - j, hw * 2 + 1, 1, c);
    }
}

// Packs the three 5-bit channels apart so one multiply blends all of them.
static inline u32 spread(u16 c) { return ((u32)c | ((u32)c << 16)) & 0x03E07C1Fu; }
static inline u16 blend5(u16 a, u32 cs, int t32) {  // t32: 0..32
    u32 r = ((spread(a) * (u32)(32 - t32) + cs * (u32)t32) >> 5) & 0x03E07C1Fu;
    return (u16)(r | (r >> 16) | 0x8000);
}

u16 blend(u16 a, u16 b, int t) {
    return blend5(a, spread(b), t >> 3);
}

void vgrad(int y0, int y1, u8 r0, u8 g0, u8 b0, u8 r1, u8 g1, u8 b1) {
    int n = y1 - y0;
    if (n <= 0) return;
    for (int y = y0; y < y1; y++) {
        int t = ((y - y0) * 256) / n;
        u16 c = RGB(r0 + (((r1 - r0) * t) >> 8), g0 + (((g1 - g0) * t) >> 8), b0 + (((b1 - b0) * t) >> 8));
        rect(0, y, W, 1, c);
    }
}

void glow(int cx, int cy, int r, u16 c) {
    u32 cs = spread(c);
    u32 inv = (256u << 12) / (u32)(r * r + 1);       // one divide per glow, not per pixel
    for (int dy = -r; dy <= r; dy++) {
        int y = cy + dy;
        if ((unsigned)y >= H) continue;
        int x0 = W, x1 = -1;
        u16* row = canvas + y * W;
        for (int dx = -r; dx <= r; dx++) {
            int d2 = dx * dx + dy * dy;
            if (d2 > r * r) continue;
            int x = cx + dx;
            if ((unsigned)x >= W) continue;
            int t = 256 - (int)(((u32)d2 * inv) >> 12);
            t = (t * t) >> 12;                       // soft falloff, 0..16 (max half strength)
            if (t <= 0) continue;
            row[x] = blend5(row[x], cs, t);
            if (x < x0) x0 = x;
            x1 = x;
        }
        if (x1 >= x0) mark(x0, x1, y);
    }
}

// ---- 5x7 font: each glyph is 7 rows of 5 bits (bit 4 = leftmost) ----
static const u8 FONT[][7] = {
    {0,0,0,0,0,0,0},                                     // space
    {0x0E,0x11,0x11,0x1F,0x11,0x11,0x11},                // A
    {0x1E,0x11,0x11,0x1E,0x11,0x11,0x1E},                // B
    {0x0E,0x11,0x10,0x10,0x10,0x11,0x0E},                // C
    {0x1E,0x11,0x11,0x11,0x11,0x11,0x1E},                // D
    {0x1F,0x10,0x10,0x1E,0x10,0x10,0x1F},                // E
    {0x1F,0x10,0x10,0x1E,0x10,0x10,0x10},                // F
    {0x0E,0x11,0x10,0x17,0x11,0x11,0x0F},                // G
    {0x11,0x11,0x11,0x1F,0x11,0x11,0x11},                // H
    {0x0E,0x04,0x04,0x04,0x04,0x04,0x0E},                // I
    {0x07,0x02,0x02,0x02,0x02,0x12,0x0C},                // J
    {0x11,0x12,0x14,0x18,0x14,0x12,0x11},                // K
    {0x10,0x10,0x10,0x10,0x10,0x10,0x1F},                // L
    {0x11,0x1B,0x15,0x15,0x11,0x11,0x11},                // M
    {0x11,0x11,0x19,0x15,0x13,0x11,0x11},                // N
    {0x0E,0x11,0x11,0x11,0x11,0x11,0x0E},                // O
    {0x1E,0x11,0x11,0x1E,0x10,0x10,0x10},                // P
    {0x0E,0x11,0x11,0x11,0x15,0x12,0x0D},                // Q
    {0x1E,0x11,0x11,0x1E,0x14,0x12,0x11},                // R
    {0x0F,0x10,0x10,0x0E,0x01,0x01,0x1E},                // S
    {0x1F,0x04,0x04,0x04,0x04,0x04,0x04},                // T
    {0x11,0x11,0x11,0x11,0x11,0x11,0x0E},                // U
    {0x11,0x11,0x11,0x11,0x11,0x0A,0x04},                // V
    {0x11,0x11,0x11,0x15,0x15,0x15,0x0A},                // W
    {0x11,0x11,0x0A,0x04,0x0A,0x11,0x11},                // X
    {0x11,0x11,0x0A,0x04,0x04,0x04,0x04},                // Y
    {0x1F,0x01,0x02,0x04,0x08,0x10,0x1F},                // Z
    {0x0E,0x11,0x13,0x15,0x19,0x11,0x0E},                // 0
    {0x04,0x0C,0x04,0x04,0x04,0x04,0x0E},                // 1
    {0x0E,0x11,0x01,0x02,0x04,0x08,0x1F},                // 2
    {0x1F,0x02,0x04,0x02,0x01,0x11,0x0E},                // 3
    {0x02,0x06,0x0A,0x12,0x1F,0x02,0x02},                // 4
    {0x1F,0x10,0x1E,0x01,0x01,0x11,0x0E},                // 5
    {0x06,0x08,0x10,0x1E,0x11,0x11,0x0E},                // 6
    {0x1F,0x01,0x02,0x04,0x08,0x08,0x08},                // 7
    {0x0E,0x11,0x11,0x0E,0x11,0x11,0x0E},                // 8
    {0x0E,0x11,0x11,0x0F,0x01,0x02,0x0C},                // 9
    {0x00,0x00,0x00,0x00,0x00,0x0C,0x0C},                // .
    {0x04,0x04,0x04,0x04,0x04,0x00,0x04},                // !
    {0x00,0x0C,0x0C,0x00,0x0C,0x0C,0x00},                // :
    {0x00,0x00,0x00,0x1F,0x00,0x00,0x00},                // -
    {0x0E,0x11,0x01,0x02,0x04,0x00,0x04},                // ?
    {0x00,0x0A,0x1F,0x1F,0x0E,0x04,0x00},                // heart (~)
    {0x04,0x04,0x08,0x00,0x00,0x00,0x00},                // '
    {0x00,0x00,0x00,0x00,0x0C,0x04,0x08},                // ,
    {0x0A,0x0A,0x1F,0x0A,0x1F,0x0A,0x0A},                // #
    {0x00,0x04,0x04,0x1F,0x04,0x04,0x00},                // +
    {0x01,0x02,0x02,0x04,0x08,0x08,0x10},                // /
};

static int glyph(char ch) {
    if (ch >= 'a' && ch <= 'z') ch -= 32;
    if (ch >= 'A' && ch <= 'Z') return 1 + (ch - 'A');
    if (ch >= '0' && ch <= '9') return 27 + (ch - '0');
    switch (ch) {
        case '.': return 37;
        case '!': return 38;
        case ':': return 39;
        case '-': return 40;
        case '?': return 41;
        case '~': return 42;
        case '\'': return 43;
        case ',': return 44;
        case '#': return 45;
        case '+': return 46;
        case '/': return 47;
        default: return 0;
    }
}

int text(int x, int y, const char* s, int scale, u16 c) {
    int x0 = x;
    for (; *s; s++) {
        const u8* g = FONT[glyph(*s)];
        for (int row = 0; row < 7; row++)
            for (int col = 0; col < 5; col++)
                if (g[row] & (0x10 >> col)) rect(x + col * scale, y + row * scale, scale, scale, c);
        x += 6 * scale;
    }
    return x - x0;
}

int text_width(const char* s, int scale) {
    int n = 0;
    while (s[n]) n++;
    return n ? n * 6 * scale - scale : 0;
}

void text_center(int y, const char* s, int scale, u16 c, u16 shadow) {
    int x = (W - text_width(s, scale)) / 2;
    if (shadow) text(x + scale / 2 + 1, y + scale / 2 + 1, s, scale, shadow);
    text(x, y, s, scale, c);
}

void number(char* out, int v) {
    char tmp[12];
    int n = 0;
    if (v == 0) tmp[n++] = '0';
    while (v > 0) { tmp[n++] = (char)('0' + v % 10); v /= 10; }
    for (int i = 0; i < n; i++) out[i] = tmp[n - 1 - i];
    out[n] = 0;
}

// Compiler helpers for a freestanding build.
void* memcpy(void* d, const void* s, unsigned n) {
    u8* dd = d; const u8* ss = s;
    while (n--) *dd++ = *ss++;
    return d;
}
void* memset(void* d, int v, unsigned n) {
    u8* dd = d;
    while (n--) *dd++ = (u8)v;
    return d;
}
