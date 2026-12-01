// Firefly Garden - a free demo game for DS Den. Original code, (c) 2026 Quill and Cell LLC, GPLv3.
// Tap the meadow on the bottom screen to plant glowing flowers. Each flower releases fireflies
// that drift up into the night sky on the top screen. Press A for a shooting star.
#include "../common/ds.h"

#define GROUND_Y 300           // canvas y where the meadow starts (bottom screen)
#define MAX_FLOWERS 28
#define MAX_FLIES 64

static u16 bg[W * H] __attribute__((aligned(32)));

typedef struct { int x, y, age, color, alive, timer; } Flower;
typedef struct { int x, y, vx, vy, phase, life, color, alive; } Fly;     // 8.8 fixed point

static Flower flowers[MAX_FLOWERS];
static Fly flies[MAX_FLIES];
static int nextFlower, count, frame, starT = -1, starX, starY, wish;
static const u16* PETALS;
static u16 petal[4], glowc[4];

static int tri(int t) {        // triangle wave, -64..64, period 256
    t &= 255;
    return t < 128 ? t - 64 : 191 - t;
}

static void build_background(void) {
    vgrad(0, 200, 10, 14, 44, 34, 30, 86);
    vgrad(200, GROUND_Y, 34, 30, 86, 60, 44, 104);
    // stars
    for (int i = 0; i < 120; i++) {
        int x = rnd(W), y = rnd(250);
        int b = 120 + rnd(136);
        px(x, y, RGB(b, b, b > 200 ? 255 : b + 40));
        if (i % 9 == 0) { px(x - 1, y, RGB(140, 140, 190)); px(x + 1, y, RGB(140, 140, 190)); px(x, y - 1, RGB(140, 140, 190)); px(x, y + 1, RGB(140, 140, 190)); }
    }
    // moon
    glow(196, 56, 52, RGB(200, 210, 255));
    circle(196, 56, 24, RGB(246, 240, 214));
    circle(188, 50, 5, RGB(226, 220, 196));
    circle(204, 64, 4, RGB(226, 220, 196));
    circle(200, 46, 3, RGB(232, 226, 202));
    // tree-line silhouettes at the top of the bottom screen
    for (int x = 0; x < W; x++) {
        int t = tri(x * 5) + 64, u = tri(x * 13 + 40) + 64;
        int h = 262 - t / 6 - u / 10;
        for (int y = h; y < GROUND_Y; y++) px(x, y, RGB(24, 24, 60));
        int h2 = 284 - (tri(x * 3 + 90) + 64) / 7;
        for (int y = h2; y < GROUND_Y; y++) px(x, y, RGB(20, 36, 52));
    }
    // meadow
    vgrad(GROUND_Y, H, 26, 62, 56, 14, 34, 32);
    for (int i = 0; i < 260; i++) {
        int x = rnd(W), y = GROUND_Y + 2 + rnd(H - GROUND_Y - 4);
        int h = 3 + rnd(5);
        u16 c = rnd(2) ? RGB(40, 92, 70) : RGB(32, 74, 58);
        rect(x, y - h, 1, h, c);
    }
    ds_set_background(bg);
}

static void draw_flower(Flower* f) {
    int grow = f->age < 40 ? f->age : 40;
    int stem = (grow * 22) / 40;
    int x = f->x, base = f->y;
    rect(x, base - stem, 2, stem, RGB(60, 150, 90));
    if (grow > 14) { rect(x - 5, base - stem / 2, 5, 2, RGB(60, 150, 90)); rect(x + 2, base - stem / 2 - 3, 5, 2, RGB(60, 150, 90)); }
    if (grow < 18) return;
    int r = 2 + (grow - 18) / 6;
    int top = base - stem;
    int pulse = f->age >= 40 ? 4 : (tri(frame * 3 + f->x * 4) + 64) / 16;  // 0..8
    glow(x + 1, top, 12 + r + pulse, glowc[f->color]);
    u16 c = petal[f->color];
    circle(x + 1 - r, top, r, c);
    circle(x + 1 + r, top, r, c);
    circle(x + 1, top - r, r, c);
    circle(x + 1, top + r, r, c);
    circle(x + 1, top, r - 1 > 1 ? r - 1 : 1, RGB(255, 246, 190));
}

static void release_fly(Flower* f) {
    for (int i = 0; i < MAX_FLIES; i++) {
        if (flies[i].alive) continue;
        Fly* q = &flies[i];
        q->alive = 1;
        q->x = (f->x + 1) << 8;
        q->y = (f->y - 26) << 8;
        q->vx = rnd(160) - 80;
        q->vy = -(110 + rnd(120));
        q->phase = rnd(256);
        q->life = 0;
        q->color = rnd(3) == 0 ? f->color : 4;
        count++;
        return;
    }
}

static void plant(int x, int y) {
    if (y < GROUND_Y + 14) y = GROUND_Y + 14;
    if (y > H - 4) y = H - 4;
    Flower* f = &flowers[nextFlower];
    nextFlower = (nextFlower + 1) % MAX_FLOWERS;
    *f = (Flower){x, y, 0, rnd(4), 1, 4 + rnd(20)};
}

static void draw_counter(void) {
    char n[12];
    number(n, count);
    rect(8, 8, 130, 22, RGB(30, 30, 70));
    rect(9, 9, 128, 20, RGB(44, 40, 96));
    glow(22, 19, 8, RGB(255, 250, 140));
    circle(22, 19, 3, RGB(255, 250, 170));
    text(34, 12, "FIREFLIES", 1, RGB(200, 200, 255));
    text(34 + 60, 12, n, 2, RGB(255, 240, 150));
}

int main(void) {
    ds_init();
    petal[0] = RGB(255, 140, 200); glowc[0] = RGB(255, 120, 210);
    petal[1] = RGB(120, 230, 255); glowc[1] = RGB(80, 220, 255);
    petal[2] = RGB(255, 220, 90);  glowc[2] = RGB(255, 210, 80);
    petal[3] = RGB(190, 150, 255); glowc[3] = RGB(170, 120, 255);
    (void)PETALS;
    build_background();
    int prevTouch = 0, dragTimer = 0;
    u32 prevKeys = 0;
    for (;;) {
        frame++;
        *(volatile u32*)0x023FE104 = frame;
        u32 keys = ds_keys();
        u32 pressed = keys & ~prevKeys;
        prevKeys = keys;
        int tx, ty, touching = ds_touch(&tx, &ty);
        if (touching) {
            if (!prevTouch || ++dragTimer >= 14) { plant(tx, ty + SCREEN_H); dragTimer = 0; }
        } else dragTimer = 0;
        prevTouch = touching;
        if ((pressed & (K_A | K_X)) && starT < 0) { starT = 0; starX = 40 + rnd(120); starY = 16 + rnd(50); }
        if (pressed & K_B) { for (int i = 0; i < MAX_FLOWERS; i++) if (flowers[i].alive) for (int k = 0; k < 3; k++) release_fly(&flowers[i]); }

            // Fully grown flowers are painted into the background once (the canvas is clean here),
        // so their big glow costs nothing on later frames.
        int baked = 0;
        for (int i = 0; i < MAX_FLOWERS; i++) {
            Flower* f = &flowers[i];
            if (f->alive && f->age == 40) { draw_flower(f); f->age = 41; baked = 1; }
        }
        if (baked) {
            for (int y = GROUND_Y - 40; y < H; y++) {
                int a = dirtyMin[y], b = dirtyMax[y];
                for (int x = a; x <= b; x++) bg[y * W + x] = canvas[y * W + x];
            }
        }
        // flowers
        for (int i = 0; i < MAX_FLOWERS; i++) {
            Flower* f = &flowers[i];
            if (!f->alive) continue;
            if (f->age < 40) { f->age++; draw_flower(f); continue; }
            if (--f->timer <= 0) { release_fly(f); f->timer = 24 + rnd(40); }
            int stem = 22, r = 5;
            int on = (tri(frame * 3 + f->x * 4) + 64);   // gentle twinkle in the middle
            circle(f->x + 1, f->y - stem, r - 2, on > 64 ? RGB(255, 255, 235) : RGB(255, 246, 190));
        }
        // fireflies
        for (int i = 0; i < MAX_FLIES; i++) {
            Fly* q = &flies[i];
            if (!q->alive) continue;
            q->life++;
            q->x += q->vx + tri(q->phase + q->life * 3) * 2;
            q->y += q->vy;
            int x = q->x >> 8, y = q->y >> 8;
            if (y < -8 || x < -8 || x > W + 8) { q->alive = 0; continue; }
            int blink = (tri(q->phase * 2 + q->life * 5) + 64);  // 0..128
            u16 c = q->color == 4 ? RGB(255, 250, 140) : glowc[q->color];
            glow(x, y, 5 + blink / 40, c);
            if (blink > 30) px(x, y, RGB(255, 255, 220));
            if (blink > 70) { px(x + 1, y, RGB(255, 255, 200)); px(x, y + 1, RGB(255, 255, 200)); }
        }
        // shooting star
        if (starT >= 0) {
            int sx = starX + starT * 4, sy = starY + starT * 2;
            for (int k = 0; k < 30; k++) {
                int t = 256 - k * 8;
                int x = sx - k * 2, y = sy - k;
                if ((unsigned)x >= W || (unsigned)y >= SCREEN_H) continue;
                px(x, y, blend(canvas[y * W + x], RGB(255, 255, 255), t));
                if (y + 1 < SCREEN_H) px(x, y + 1, blend(canvas[(y + 1) * W + x], RGB(190, 210, 255), t / 2));
            }
            glow(sx, sy, 9, RGB(255, 255, 255));
            circle(sx, sy, 2, RGB(255, 255, 255));
            if (++starT > 34) { starT = -1; wish = 90; }
        }
        if (count == 0) {
            text_center(118, "FIREFLY", 4, RGB(255, 240, 150), RGB(90, 60, 140));
            text_center(152, "GARDEN", 4, RGB(160, 230, 255), RGB(60, 60, 140));
            if ((frame / 30) % 2 == 0) text_center(SCREEN_H + 150, "TAP THE MEADOW TO PLANT", 1, RGB(230, 230, 255), RGB(20, 20, 50));
        } else {
            draw_counter();
            text(W - 66, 14, "A: STAR", 1, RGB(150, 150, 210));
        }
        if (wish > 0) { wish--; text_center(150, "MAKE A WISH!", 2, RGB(255, 255, 255), RGB(60, 50, 120)); }
        ds_present();
    }
}
