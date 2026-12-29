#!/bin/bash
set -eu
cd "$(dirname "$0")"
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
bt=${BT:-$sdk/build-tools/35.0.0}
jar=${ANDROID_JAR:-$sdk/platforms/android-35/android.jar}
out=$(mktemp -d)
mkdir "$out/classes"
"$bt/aapt2" compile --dir res -o "$out/res.zip"
"$bt/aapt2" link -I "$jar" --manifest AndroidManifest.xml -o "$out/base.apk" "$out/res.zip"
javac --release 8 -classpath "$jar" -d "$out/classes" src/*.java
"$bt/d8" --min-api 23 --lib "$jar" --output "$out" "$out"/classes/local/pocketcam/*.class
(cd "$out" && zip -q base.apk classes.dex)
"$bt/zipalign" -f -p 4 "$out/base.apk" "$out/aligned.apk"
mkdir -p build
if [ ! -f build/local.jks ]; then
  keytool -genkeypair -keystore build/local.jks -storepass android -keypass android -alias local -keyalg RSA -keysize 2048 -validity 10000 -dname CN=PocketCam
fi
"$bt/apksigner" sign --ks build/local.jks --ks-pass pass:android --out build/PocketCam.apk "$out/aligned.apk"
"$bt/apksigner" verify --verbose build/PocketCam.apk
