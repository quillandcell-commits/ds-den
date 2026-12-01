#!/bin/sh
# Builds a DS Den demo game from source (needs clang, ld.lld, llvm-objcopy, python3 + Pillow).
# Example: ./build.sh berry "Berry Basket" DBBQ "Berry Basket" "Quill and Cell"
#          ./build.sh firefly "Firefly Gdn" DFGQ "Firefly Garden" "Quill and Cell"
# Then copy <game>/out/<game>.nds to app/src/main/assets/demos/.
# build.sh <gamedir> <title> <GAMECODE> <line1> <line2>
set -e
D=$(cd "$(dirname "$0")" && pwd); G=$D/$1; O=$G/out; mkdir -p $O
C9="clang-18 --target=armv5te-none-eabi -mcpu=arm946e-s -marm -O2 -ffreestanding -fno-builtin -Wall -Wno-unused-function"
C7="clang-18 --target=armv4t-none-eabi -mcpu=arm7tdmi -marm -O2 -ffreestanding -fno-builtin -Wall"
$C9 -c $D/common/crt0_9.s -o $O/crt0_9.o
$C9 -c $D/common/ds.c -o $O/ds.o; $C9 -c $D/common/div.c -o $O/div9.o
$C9 -c $G/main.c -o $O/main.o
ld.lld -T $D/common/link9.ld $O/crt0_9.o $O/main.o $O/ds.o $O/div9.o -o $O/arm9.elf
$C7 -c $D/common/crt0_7.s -o $O/crt0_7.o
$C7 -c $D/common/arm7.c -o $O/arm7.o; $C7 -c $D/common/div.c -o $O/div7.o
ld.lld -T $D/common/link7.ld $O/crt0_7.o $O/arm7.o $O/div7.o -o $O/arm7.elf
llvm-objcopy-18 -O binary $O/arm9.elf $O/arm9.bin 2>/dev/null || llvm-objcopy -O binary $O/arm9.elf $O/arm9.bin
llvm-objcopy-18 -O binary $O/arm7.elf $O/arm7.bin 2>/dev/null || llvm-objcopy -O binary $O/arm7.elf $O/arm7.bin
python3 $D/common/pack.py $O/arm9.bin $O/arm7.bin $G/icon.png "$2" "$3" "$4" "$5" $O/$1.nds
