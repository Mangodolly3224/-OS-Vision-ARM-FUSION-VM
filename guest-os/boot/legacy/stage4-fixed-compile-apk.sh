#!/usr/bin/env bash
gradle --no-daemon -Dorg.gradle.jvmargs="-Xmx4g -XX:MaxMetaspaceSize=1g" --max-workers=2 assembleDebug
