#!/usr/bin/env bash
echo "sha=$(git -C termux-packages rev-parse HEAD)" >> "$GITHUB_OUTPUT"
