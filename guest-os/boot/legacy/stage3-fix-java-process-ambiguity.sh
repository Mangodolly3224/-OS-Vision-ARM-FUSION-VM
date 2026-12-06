#!/usr/bin/env bash
sed -i '/^import android.os.\*;/a import java.lang.Process;' app/src/main/java/com/osvision/arm/MainActivity.java
