// Tiny bare-metal DS library for the DS Den demo games. Original code, (c) 2026 Quill and Cell LLC, GPLv3.
// Both screens are drawn as one 256x384 canvas (top screen = rows 0-191, bottom = 192-383) in main
// RAM, then copied to the screens by DMA each frame. Colors are 15-bit BGR with bit 15 set.
#pragma once
typedef unsigned char u8;
typedef unsigned short u16;
typedef unsigned int u32;
typedef signed char s8;
typedef short s16;
typedef int s32;

#define REG16(a) (*(volatile u16*)(a))
#define REG32(a) (*(volatile u32*)(a))
#define REG8(a) (*(volatile u8*)(a))

#define RGB(r, g, b) ((u16)(((r) >> 3) | (((g) >> 3) << 5) | (((b) >> 3) << 10) | 0x8000))
#define W 256
#define H 384
#define SCREEN_H 192

// Shared between the two CPUs (end of main RAM, uncached since the MPU is off).
typedef struct {
    volatile u32 frame;     // ARM7 heartbeat
    volatile u16 extKeys;   // ARM7-only keys: bit0 X, bit1 Y, bit6 pen (0 = pressed)
    volatile u16 touchX;    // 0-255
    volatile u16 touchY;    // 0-191
    volatile u16 touching;  // 1 while the stylus is down
} Shared;
#define SHARED ((Shared*)0x023FE000)

// Keys (1 = held)
#define K_A 0x001
#define K_B 0x002
#define K_SELECT 0x004
#define K_START 0x008
#define K_RIGHT 0x010
#define K_LEFT 0x020
#define K_UP 0x040
#define K_DOWN 0x080
#define K_R 0x100
#define K_L 0x200
#define K_X 0x400
#define K_Y 0x800

extern u16 canvas[W * H];
extern u16* ds_bg;               // the clean background the canvas is restored to
extern s16 dirtyMin[H], dirtyMax[H];
static inline void mark(int x0, int x1, int y) {   // x0..x1 inclusive, already clipped
    if (x0 < dirtyMin[y]) dirtyMin[y] = (s16)x0;
    if (x1 > dirtyMax[y]) dirtyMax[y] = (s16)x1;
}

void ds_init(void);
void ds_set_background(u16* bg);  // copies the canvas into bg and shows it on both screens
void ds_present(void);       // wait for vblank, send changed pixels to the screens, then restore the canvas
u32 ds_keys(void);           // held keys
u32 ds_rand(void);
static inline int rnd(int n) { return (int)(ds_rand() % (u32)n); }
int ds_touch(int* x, int* y);  // 1 if the stylus is down; coords on the bottom screen (0-255, 0-191)

void dma_copy(void* dst, const void* src, u32 bytes);  // bytes must be a multiple of 4
void dma_fill(void* dst, u32 value32, u32 bytes);

// Drawing (y is on the 384-tall canvas)
static inline void px(int x, int y, u16 c) {
    if ((unsigned)x < W && (unsigned)y < H) { canvas[y * W + x] = c; mark(x, x, y); }
}
void rect(int x, int y, int w, int h, u16 c);
void circle(int cx, int cy, int r, u16 c);
void ring(int cx, int cy, int r, u16 c);
void tri_down(int cx, int top, int halfw, int h, u16 c);   // point at the bottom
void tri_up(int cx, int bottom, int halfw, int h, u16 c);  // point at the top
void vgrad(int y0, int y1, u8 r0, u8 g0, u8 b0, u8 r1, u8 g1, u8 b1);
u16 blend(u16 a, u16 b, int t256);  // t256: 0 = a, 256 = b
void glow(int cx, int cy, int r, u16 c);  // soft additive-looking glow

// Text: 5x7 font. scale 1..4. Returns width in pixels.
int text(int x, int y, const char* s, int scale, u16 c);
int text_width(const char* s, int scale);
void text_center(int y, const char* s, int scale, u16 c, u16 shadow);
void number(char* out, int v);
