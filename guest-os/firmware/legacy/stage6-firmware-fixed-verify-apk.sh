#!/usr/bin/env bash
mkdir -p output
cp app/build/outputs/apk/debug/app-debug.apk output/OS-Vision-ARM-2.3.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose output/OS-Vision-ARM-2.3.apk
unzip -l output/OS-Vision-ARM-2.3.apk | grep libqemuengine.so
