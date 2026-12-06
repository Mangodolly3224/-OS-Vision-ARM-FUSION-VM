#!/usr/bin/env bash
mkdir -p app/src/main/java/com/osvision/arm app/src/main/jniLibs/arm64-v8a app/src/main/assets
cp native-bundle/libs/*.so app/src/main/jniLibs/arm64-v8a/
test -s native-bundle/qemu/keymaps/en-us
cp /usr/share/qemu-efi-aarch64/QEMU_EFI.fd app/src/main/assets/uefi.fd
python3 <<'PY'
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED
root=Path('native-bundle/qemu')
with ZipFile('app/src/main/assets/qemu-data.zip','w',ZIP_DEFLATED) as z:
    for p in sorted(root.rglob('*')):
        if p.is_file(): z.write(p,p.relative_to(root))
PY
cat > settings.gradle <<'EOF'
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = 'OSVisionARM'
include ':app'
EOF
cat > app/build.gradle <<'EOF'
plugins { id 'com.android.application' version '8.8.2' }
android {
    namespace 'com.osvision.arm'
    compileSdk 35
    defaultConfig {
        applicationId 'com.osvision.arm.v11'
        minSdk 26
        targetSdk 35
        versionCode 2
        versionName '1.1-alpha'
        ndk { abiFilters 'arm64-v8a' }
    }
    packaging { jniLibs { useLegacyPackaging = true } }
}
EOF
cat > app/src/main/AndroidManifest.xml <<'EOF'
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:label="OS Vision ARM 1.1"
        android:extractNativeLibs="true"
        android:allowBackup="false"
        android:theme="@android:style/Theme.Material.NoActionBar">
        <activity android:name=".MainActivity" android:exported="true"
            android:configChanges="orientation|screenSize|keyboardHidden"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN"/>
                <category android:name="android.intent.category.LAUNCHER"/>
            </intent-filter>
        </activity>
    </application>
</manifest>
EOF
