#!/usr/bin/env bash
bash step2.sh
bash step3.sh
bash step4.sh
code=$(find /usr/share -name AAVMF_CODE.fd -print -quit)
vars=$(find /usr/share -name AAVMF_VARS.fd -print -quit)
test -n "$code" && test -n "$vars"
cp "$code" app/src/main/assets/uefi-code.fd
cp "$vars" app/src/main/assets/uefi-vars.fd
