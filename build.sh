#!/bin/bash
# Builds Wiggle3D.apk with Debian/Ubuntu packages:
#   apt install aapt dalvik-exchange zipalign apksigner android-sdk-platform-23 openjdk-17-jdk
set -e
cd "$(dirname "$0")"
ANDROID_JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
rm -rf build/gen build/classes build/stubs build/apk && mkdir -p build/gen build/classes build/stubs build/apk

echo "== resources"
aapt package -f -m -J build/gen -M AndroidManifest.xml -S res -I "$ANDROID_JAR" -F build/apk/unsigned.apk

echo "== Sony stubs (compile only, not packaged)"
javac -nowarn -source 8 -target 8 -bootclasspath "$ANDROID_JAR" -d build/stubs $(find stubs -name '*.java') 2>&1 | grep -v "^warning\|Picked up" || true

echo "== app"
javac -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$ANDROID_JAR" -cp build/stubs -d build/classes \
  $(find src build/gen -name '*.java') 2>&1 | grep -v "Picked up" || true
test -f build/classes/com/wiggle3d/app/WiggleActivity.class

echo "== dex"
dalvik-exchange --dex --min-sdk-version=10 --output=build/apk/classes.dex build/classes
(cd build/apk && aapt add unsigned.apk classes.dex >/dev/null)

echo "== align + sign"
zipalign -f 4 build/apk/unsigned.apk build/apk/aligned.apk
if [ ! -f wiggle.keystore ]; then
  keytool -genkeypair -keystore wiggle.keystore -storepass wiggle123 -keypass wiggle123 -alias wiggle \
    -keyalg RSA -keysize 2048 -sigalg SHA1withRSA -validity 10000 -dname "CN=Wiggle3D" 2>&1 | grep -v "Picked up" || true
fi
apksigner sign --ks wiggle.keystore --ks-pass pass:wiggle123 --key-pass pass:wiggle123 --ks-key-alias wiggle \
  --min-sdk-version 10 --out Wiggle3D.apk build/apk/aligned.apk
apksigner verify --min-sdk-version 10 -v Wiggle3D.apk | head -4
ls -la Wiggle3D.apk
