#!/usr/bin/env bash
sdkmanager "platforms;android-35" "build-tools;35.0.0"
sudo apt-get update
sudo apt-get install -y qemu-efi-aarch64 patchelf python3-yaml
