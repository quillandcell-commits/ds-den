    .section .text.start
    .global _start
    .arm
_start:
    mov r0, #0x1F          @ system mode, IRQs off
    orr r0, r0, #0xC0
    msr cpsr_c, r0
    ldr sp, =0x0380FD00
    ldr r0, =__bss_start
    ldr r1, =__bss_end
    mov r2, #0
1:  cmp r0, r1
    strlo r2, [r0], #4
    blo 1b
    bl main
2:  b 2b
