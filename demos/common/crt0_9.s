    .section .text.start
    .global _start
    .arm
_start:
    mov r0, #0xDF          @ system mode, IRQs off
    msr cpsr_c, r0
    ldr sp, =0x023F0000
    @ --- MPU + caches ---
    mov r0, #0
    mcr p15, 0, r0, c7, c5, 0      @ invalidate icache
    mcr p15, 0, r0, c7, c6, 0      @ invalidate dcache
    mcr p15, 0, r0, c7, c10, 4     @ drain write buffer
    ldr r0, =0x0000003F            @ region 0: whole 4 GB, uncached
    mcr p15, 0, r0, c6, c0, 0
    ldr r0, =0x0200002B            @ region 1: main RAM 4 MB, cached
    mcr p15, 0, r0, c6, c1, 0
    ldr r0, =0x023FC01B            @ region 2: 16 KB shared with ARM7, uncached
    mcr p15, 0, r0, c6, c2, 0
    mov r0, #0
    mcr p15, 0, r0, c6, c3, 0
    mcr p15, 0, r0, c6, c4, 0
    mcr p15, 0, r0, c6, c5, 0
    mcr p15, 0, r0, c6, c6, 0
    mcr p15, 0, r0, c6, c7, 0
    ldr r0, =0x33333333            @ full access everywhere
    mcr p15, 0, r0, c5, c0, 2
    mcr p15, 0, r0, c5, c0, 3
    mov r0, #0x02                  @ region 1 cacheable (data + instructions)
    mcr p15, 0, r0, c2, c0, 0
    mcr p15, 0, r0, c2, c0, 1
    mov r0, #0                     @ no write buffer -> data cache is write-through
    mcr p15, 0, r0, c3, c0, 0
    mrc p15, 0, r0, c1, c0, 0
    ldr r1, =0x1005                @ MPU, dcache, icache on
    orr r0, r0, r1
    mcr p15, 0, r0, c1, c0, 0
    @ --- clear .bss ---
    ldr r0, =__bss_start
    ldr r1, =__bss_end
    mov r2, #0
1:  cmp r0, r1
    strlo r2, [r0], #4
    blo 1b
    bl main
2:  b 2b
