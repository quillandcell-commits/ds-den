// Berry Basket - a free demo game for DS Den. Original code, (c) 2026 Quill and Cell LLC, GPLv3.
// Berries fall from the sky on the top screen down to your basket on the bottom screen.
// Move the basket with the stylus or the D-pad. Golden berries are worth 5. Miss three and it's over.
#include "../common/ds.h"

#define GROUND_Y 352          // canvas y of the grass line (bottom screen)
#define BASKET_Y 326
#define MAX_BERRIES 12
#define MAX_POPS 8
#define DEBUG_SLOT ((volatile u16*)0x023FE100)

static u16 bg[W * H] __attribute__((aligned(32)));

typedef struct { int x, y, vy, kind, alive; } Berry;   // 8.8 fixed point positions
typedef struct { int x, y, life, value; } Pop;
typedef struct { int x, y, speed, w; } Cloud;

static Berry berries[MAX_BERRIES];
static Pop pops[MAX_POPS];
static Cloud clouds[5];
static int basketX = 128 << 8;
static int score, best, hearts, frame, spawnTimer, level, state, overTimer, lastTouch;

enum { TITLE, PLAY, OVER };

static void build_background(void) {
    // sky, continuous across both screens
    vgrad(0, 260, 92, 170, 245, 196, 232, 255);
    vgrad(260, GROUND_Y, 196, 232, 255, 236, 246, 232);
    // sun with glow (top screen)
    glow(206, 52, 46, RGB(255, 236, 150));
    circle(206, 52, 22, RGB(255, 214, 92));
    circle(203, 48, 16, RGB(255, 230, 130));
    // distant hills on the bottom screen
    for (int x = 0; x < W; x++) {
        int h1 = 300 + ((x * 7 % 50) - 25) / 6;
        int t = (x * 3) % 512;
        int s = t < 256 ? t : 511 - t;
        h1 = 296 + (s * s) / 2600;
        for (int y = h1; y < GROUND_Y; y++) px(x, y, RGB(150, 205, 140));
        int t2 = (x * 2 + 140) % 512;
        int s2 = t2 < 256 ? t2 : 511 - t2;
        int h2 = 318 + (s2 * s2) / 3600;
        for (int y = h2; y < GROUND_Y; y++) px(x, y, RGB(112, 186, 104));
    }
    // ground
    rect(0, GROUND_Y, W, H - GROUND_Y, RGB(96, 168, 76));
    rect(0, GROUND_Y, W, 3, RGB(140, 206, 96));
    for (int i = 0; i < 70; i++) {
        int x = (i * 37 + 11) % W, y = GROUND_Y + 6 + (i * 13) % 24;
        rect(x, y, 1, 3, RGB(74, 140, 60));
        rect(x + 2, y + 1, 1, 2, RGB(74, 140, 60));
    }
    // a few flowers in the grass
    for (int i = 0; i < 9; i++) {
        int x = 14 + i * 29, y = GROUND_Y + 10 + (i * 7) % 16;
        u16 c = (i % 3 == 0) ? RGB(255, 255, 255) : (i % 3 == 1) ? RGB(255, 170, 200) : RGB(255, 220, 90);
        circle(x - 2, y, 2, c); circle(x + 2, y, 2, c); circle(x, y - 2, 2, c); circle(x, y + 2, 2, c);
        px(x, y, RGB(250, 190, 60));
    }
    // copy into bg
    ds_set_background(bg);
}

static void draw_cloud(int x, int y, int w) {
    u16 c = RGB(255, 255, 255), sh = RGB(226, 238, 252);
    circle(x + w / 4, y + 4, w / 5 + 1, sh);
    circle(x + w / 2, y + 2, w / 4 + 1, sh);
    rect(x, y + 2, w, w / 6 + 3, sh);
    circle(x + w / 4, y, w / 5, c);
    circle(x + w / 2, y - 3, w / 4, c);
    circle(x + (3 * w) / 4, y + 1, w / 6, c);
    rect(x, y, w, w / 6, c);
}

static void draw_berry(int x, int y, int kind) {
    if (kind == 0) {        // strawberry
        tri_down(x, y - 4, 7, 13, RGB(232, 52, 70));
        circle(x, y - 2, 6, RGB(232, 52, 70));
        px(x - 3, y, RGB(255, 220, 120)); px(x + 2, y + 1, RGB(255, 220, 120));
        px(x, y + 4, RGB(255, 220, 120)); px(x - 1, y - 3, RGB(255, 220, 120)); px(x + 3, y - 3, RGB(255, 220, 120));
        rect(x - 5, y - 9, 11, 3, RGB(70, 170, 70));
        rect(x - 1, y - 12, 2, 4, RGB(70, 150, 60));
        rect(x - 4, y - 4, 2, 2, RGB(255, 140, 150));
    } else if (kind == 1) { // blueberry
        circle(x, y, 7, RGB(70, 90, 200));
        circle(x - 2, y - 2, 3, RGB(120, 140, 235));
        rect(x - 2, y - 7, 5, 2, RGB(40, 50, 120));
    } else {                // golden berry
        glow(x, y, 14, RGB(255, 240, 140));
        circle(x, y, 8, RGB(255, 196, 40));
        circle(x - 2, y - 3, 3, RGB(255, 240, 160));
        rect(x - 4, y - 11, 9, 3, RGB(90, 180, 70));
        px(x + 9, y - 9, RGB(255, 255, 255)); px(x - 10, y + 5, RGB(255, 255, 255));
    }
}

static void basket(int cx) {
    // draw handle first, then body over it
    int y = BASKET_Y;
    for (int dy = -20; dy <= 0; dy++)
        for (int dx = -20; dx <= 20; dx++) {
            int d = dx * dx + dy * dy;
            if (d <= 400 && d >= 324) px(cx + dx, y - 2 + dy, RGB(150, 92, 40));
        }
    rect(cx - 26, y + 22, 52, 4, RGB(70, 140, 58));
    for (int j = 0; j < 22; j++) {
        int hw = 26 - j / 4;
        u16 c = (j / 4) % 2 ? RGB(196, 128, 62) : RGB(170, 104, 48);
        rect(cx - hw, y + j, hw * 2, 1, c);
    }
    for (int i = -20; i <= 20; i += 8) rect(cx + i, y + 3, 2, 17, RGB(140, 84, 36));
    rect(cx - 28, y - 2, 56, 5, RGB(214, 150, 80));
    rect(cx - 28, y - 2, 56, 1, RGB(240, 190, 120));
}

static void heart(int x, int y, u16 c) {
    circle(x - 4, y, 4, c);
    circle(x + 4, y, 4, c);
    tri_down(x, y + 1, 8, 9, c);
}

static void spawn_berry(void) {
    for (int i = 0; i < MAX_BERRIES; i++) {
        if (berries[i].alive) continue;
        Berry* b = &berries[i];
        b->alive = 1;
        b->x = (16 + rnd(W - 32)) << 8;
        b->y = -12 * 256;
        b->vy = 256 + level * 28 + rnd(120);
        int r = rnd(100);
        b->kind = r < 8 ? 2 : (r < 50 ? 1 : 0);
        return;
    }
}

static void add_pop(int x, int y, int value) {
    for (int i = 0; i < MAX_POPS; i++)
        if (pops[i].life <= 0) { pops[i] = (Pop){x, y, 40, value}; return; }
}

static void reset_game(void) {
    for (int i = 0; i < MAX_BERRIES; i++) berries[i].alive = 0;
    for (int i = 0; i < MAX_POPS; i++) pops[i].life = 0;
    score = 0; hearts = 3; level = 0; spawnTimer = 30;
    basketX = 128 << 8;
}

static void draw_hud(void) {
    char num[12];
    rect(6, 6, 108, 24, RGB(255, 255, 255));
    rect(7, 7, 106, 22, RGB(255, 244, 228));
    text(12, 11, "SCORE", 2, RGB(200, 90, 60));
    number(num, score);
    text(74, 11, num, 2, RGB(90, 50, 40));
    for (int i = 0; i < 3; i++) heart(W - 66 + i * 22, 16, i < hearts ? RGB(236, 64, 86) : RGB(200, 210, 230));
}

static void draw_world(void) {
    for (int i = 0; i < 5; i++) draw_cloud(clouds[i].x >> 8, clouds[i].y, clouds[i].w);
}

static void update_clouds(void) {
    for (int i = 0; i < 5; i++) {
        clouds[i].x += clouds[i].speed;
        if ((clouds[i].x >> 8) > W + 10) clouds[i].x = -(clouds[i].w + 10) << 8;
    }
}

static int input_x(void) {
    int tx, ty;
    if (ds_touch(&tx, &ty)) { lastTouch = 1; return tx; }
    lastTouch = 0;
    return -1;
}

int main(void) {
    ds_init();
    build_background();
    static const int cy[5] = {30, 92, 150, 214, 250};
    for (int i = 0; i < 5; i++) clouds[i] = (Cloud){(i * 61 + 20) << 8, cy[i], 40 + 24 + (i * 40) % 70 - 24, 44 + (i * 17) % 36};
    for (int i = 0; i < 5; i++) clouds[i].speed = 40 + i * 18;
    state = TITLE;
    reset_game();
    u32 prevKeys = 0;
    int prevTouch = 0;
    for (;;) {
        frame++;
        *(volatile u32*)0x023FE104 = frame;
        u32 keys = ds_keys();
        u32 pressed = keys & ~prevKeys;
        prevKeys = keys;
        int tx = input_x();
        int tapped = lastTouch && !prevTouch;
        prevTouch = lastTouch;
        update_clouds();
        DEBUG_SLOT[0] = 0xFFFF;

        if (state == TITLE) {
            draw_world();
            // berries tumbling on the title
            for (int i = 0; i < 3; i++) {
                int t = (frame * 2 + i * 120) % 420;
                draw_berry(60 + i * 68, t - 20, i);
            }
            rect(20, 44, 216, 120, RGB(255, 255, 255));
            rect(23, 47, 210, 114, RGB(255, 240, 230));
            text_center(58, "BERRY", 5, RGB(226, 56, 76), RGB(150, 30, 50));
            text_center(104, "BASKET", 4, RGB(176, 106, 46), RGB(120, 70, 30));
            text_center(144, "CATCH THE FALLING BERRIES!", 1, RGB(60, 80, 120), 0);
            basket(128);
            if ((frame / 30) % 2 == 0) text_center(232, "TAP TO PLAY", 2, RGB(255, 255, 255), RGB(70, 110, 150));
            if (best) {
                char b[20] = "BEST ", n[12];
                number(n, best);
                int k = 5; for (int j = 0; n[j]; j++) b[k++] = n[j]; b[k] = 0;
                text_center(262, b, 1, RGB(70, 90, 120), 0);
            }
            if (tapped || (pressed & (K_START | K_A))) { reset_game(); state = PLAY; }
        } else if (state == PLAY) {
            // move the basket
            if (tx >= 0) basketX += ((tx << 8) - basketX) / 3;
            if (keys & K_LEFT) basketX -= 3 << 8;
            if (keys & K_RIGHT) basketX += 3 << 8;
            if (basketX < 28 << 8) basketX = 28 << 8;
            if (basketX > (W - 28) << 8) basketX = (W - 28) << 8;
            // spawn & difficulty
            level = score / 15;
            if (--spawnTimer <= 0) { spawn_berry(); spawnTimer = 52 - (level * 4 > 34 ? 34 : level * 4) + rnd(18); }
            int bx = basketX >> 8;
            int lowest = -1, lowY = -9999;
            for (int i = 0; i < MAX_BERRIES; i++) {
                Berry* b = &berries[i];
                if (!b->alive) continue;
                b->y += b->vy;
                int x = b->x >> 8, y = b->y >> 8;
                if (y >= BASKET_Y - 6 && y <= BASKET_Y + 8 && x > bx - 30 && x < bx + 30) {
                    int v = b->kind == 2 ? 5 : 1;
                    score += v;
                    add_pop(x, BASKET_Y - 16, v);
                    b->alive = 0;
                } else if (y > GROUND_Y + 4) {
                    b->alive = 0;
                    if (b->kind != 2) hearts--;
                } else if (y > lowY && y < BASKET_Y) { lowY = y; lowest = i; }
            }
            if (lowest >= 0) { DEBUG_SLOT[0] = (u16)(berries[lowest].x >> 8); DEBUG_SLOT[1] = 170; }
            draw_world();
            for (int i = 0; i < MAX_BERRIES; i++)
                if (berries[i].alive) draw_berry(berries[i].x >> 8, berries[i].y >> 8, berries[i].kind);
            basket(bx);
            for (int i = 0; i < MAX_POPS; i++) {
                if (pops[i].life <= 0) continue;
                pops[i].life--;
                pops[i].y--;
                const char* label = pops[i].value == 5 ? "+5" : "+1";
                text(pops[i].x - 10, pops[i].y + 1, label, 2, RGB(90, 50, 40));
                text(pops[i].x - 11, pops[i].y, label, 2, pops[i].value == 5 ? RGB(255, 190, 20) : RGB(255, 255, 255));
            }
            draw_hud();
            if (hearts <= 0) { state = OVER; overTimer = 0; if (score > best) best = score; }
        } else {
            overTimer++;
            draw_world();
            basket(basketX >> 8);
            draw_hud();
            rect(28, 60, 200, 92, RGB(255, 255, 255));
            rect(31, 63, 194, 86, RGB(255, 240, 230));
            text_center(74, "GAME OVER", 3, RGB(226, 56, 76), 0);
            char line[24] = "YOU CAUGHT ", n[12];
            number(n, score);
            int k = 11; for (int j = 0; n[j]; j++) line[k++] = n[j];
            const char* tail = " BERRIES";
            for (int j = 0; tail[j]; j++) line[k++] = tail[j];
            line[k] = 0;
            text_center(108, line, 1, RGB(90, 60, 50), 0);
            text_center(126, score >= best ? "NEW BEST!" : "SO CLOSE!", 2, RGB(255, 150, 30), 0);
            if (overTimer > 40 && (frame / 30) % 2 == 0) text_center(232, "TAP TO PLAY AGAIN", 2, RGB(255, 255, 255), RGB(70, 110, 150));
            if (overTimer > 40 && (tapped || (pressed & (K_START | K_A)))) { reset_game(); state = PLAY; }
        }
        ds_present();
    }
}
