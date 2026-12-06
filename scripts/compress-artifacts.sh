#!/bin/sh
set -eu
input=$1
output=$2
temporary=$(mktemp "${output}.XXXXXX")
trap 'rm -f "$temporary"' EXIT HUP INT TERM
xz -T1 -3 --stdout -- "$input" > "$temporary"
mv -f -- "$temporary" "$output"
