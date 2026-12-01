// Integer division helpers for a freestanding ARM build. Original code, (c) 2026 Quill and Cell LLC, GPLv3.
typedef unsigned int u32;
typedef unsigned long long u64;
static u32 udiv(u32 n, u32 d, u32* rem) {
    if (d == 0) { *rem = n; return 0xFFFFFFFFu; }
    u32 q = 0, r = 0;
    for (int i = 31; i >= 0; i--) {
        r = (r << 1) | ((n >> i) & 1);
        if (r >= d) { r -= d; q |= 1u << i; }
    }
    *rem = r;
    return q;
}
u32 __aeabi_uidiv(u32 n, u32 d) { u32 r; return udiv(n, d, &r); }
int __aeabi_idiv(int n, int d) {
    int neg = (n < 0) ^ (d < 0);
    u32 r, q = udiv(n < 0 ? -(u32)n : (u32)n, d < 0 ? -(u32)d : (u32)d, &r);
    return neg ? -(int)q : (int)q;
}
u64 __aeabi_uidivmod(u32 n, u32 d) { u32 r, q = udiv(n, d, &r); return ((u64)r << 32) | q; }
u64 __aeabi_idivmod(int n, int d) {
    u32 r, q = udiv(n < 0 ? -(u32)n : (u32)n, d < 0 ? -(u32)d : (u32)d, &r);
    int qq = ((n < 0) ^ (d < 0)) ? -(int)q : (int)q;
    int rr = n < 0 ? -(int)r : (int)r;
    return ((u64)(u32)rr << 32) | (u32)qq;
}
