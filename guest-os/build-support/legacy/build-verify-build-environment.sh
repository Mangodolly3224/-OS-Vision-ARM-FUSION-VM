#!/usr/bin/env bash
java -version
ls "$ANDROID_HOME/ndk"
test -f qemu/configure
echo "Build environment ready"
