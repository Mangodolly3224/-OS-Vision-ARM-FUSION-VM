#!/usr/bin/env bash
# Use the Android NDK toolchain already installed for the Android build.
NDK_ROOT="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ ! -d "$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin" ]; then
  NDK_ROOT=$(find "$ANDROID_HOME/ndk" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -1)
fi
LLVM="$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin"
test -x "$LLVM/clang"
test -x "$LLVM/ld.lld"
test -x "$LLVM/llvm-objcopy"
cat > frame.S <<'EOF'
 .text
.global _start
_start:
 ldr x0, =0x09000000
 adr x1, msg
1: ldrb w2,[x1],#1
 cbz w2,2f
 str w2,[x0]
 b 1b
2: ldr x0,=0x09020000
 mov w1,#0x19
 rev16 w1,w1
 strh w1,[x0,#8]
 // fw_cfg file directory: count then 64-byte records
 mov w3,#4
 mov w4,#0
3: ldrb w5,[x0]
 lsl w4,w4,#8
 orr w4,w4,w5
 subs w3,w3,#1
 b.ne 3b
 mov w9,#0
4: cbz w4,9f
 mov w3,#64
 adr x6,record
5: ldrb w5,[x0]
 strb w5,[x6],#1
 subs w3,w3,#1
 b.ne 5b
 adr x6,record
 add x6,x6,#8
 adr x7,name
6: ldrb w5,[x6],#1
 ldrb w8,[x7],#1
 cmp w5,w8
 b.ne 7f
 cbnz w8,6b
 adr x6,record
 ldrh w9,[x6,#4]
 rev16 w9,w9
 b 8f
7: sub w4,w4,#1
 b 4b
8: ldr x10,=0x42000000
 ldr w11,=0x0020c0a0
 ldr w12,=76800
10: str w11,[x10],#4
 subs w12,w12,#1
 b.ne 10b
 adr x6,config
 ldr x10,=0x42000000
 rev x10,x10
 str x10,[x6]
 ldr w10,=0x34325258
 rev w10,w10
 str w10,[x6,#8]
 mov w10,#320
 rev w10,w10
 str w10,[x6,#16]
 mov w10,#240
 rev w10,w10
 str w10,[x6,#20]
 mov w10,#1280
 rev w10,w10
 str w10,[x6,#24]
 adr x7,dma
 lsl w9,w9,#16
 orr w9,w9,#0x18
 rev w9,w9
 str w9,[x7]
 mov w10,#28
 rev w10,w10
 str w10,[x7,#4]
 rev x6,x6
 str x6,[x7,#8]
 dsb sy
 rev x7,x7
 str x7,[x0,#16]
9: wfe
 b 9b
msg: .asciz "Bare metal ARM64 CPU test reached UART\n"
name: .asciz "etc/ramfb"
.balign 8
record: .space 64
config: .space 28
.balign 8
dma: .space 16
EOF
"$LLVM/clang" --target=aarch64-none-elf -c frame.S -o frame.o
"$LLVM/ld.lld" -Ttext=0x40080000 -e _start -o frame.elf frame.o
"$LLVM/llvm-objcopy" -O binary frame.elf app/src/main/assets/frame-test.bin
