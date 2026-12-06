.text
.global efi_main
efi_main:
    mov x0, #0x09000000
    adr x1, message
1:
    ldrb w2, [x1], #1
    cbz w2, 2f
    str w2, [x0]
    b 1b
2:
    wfe
    b 2b
message:
    .asciz "OS Vision UEFI media probe reached entry\n"
