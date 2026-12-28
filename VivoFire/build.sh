#!/usr/bin/env bash
# VivoFire 2.0 参考构建脚本；依赖见注释
set -euo pipefail
JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-arm64}"
JAVA="$JAVA_HOME/bin/java"; JAVAC="$JAVA_HOME/bin/javac"
rm -rf build/obj2 build/dex2; mkdir -p build/obj2 build/dex2
"$JAVAC" -source 8 -target 8 -encoding UTF-8 -classpath build/tools/android.jar -d build/obj2 src/com/dsh/vivofire/MainActivity.java
"$JAVA" -cp build/tools/d8.jar com.android.tools.r8.D8 --lib build/tools/android.jar --min-api 29 --output build/dex2 $(find build/obj2 -name '*.class')
cp -f build/base.apk build/unsigned2.apk
(cd build/dex2 && zip -q -u ../unsigned2.apk classes.dex)
"$JAVA" -cp build/tools/apksigner.jar com.android.apksigner.ApkSignerTool sign --ks build/keystore.jks --ks-pass pass:android --key-pass pass:android --min-sdk-version 29 --out VivoFire-2.0.apk build/unsigned2.apk
"$JAVA" -cp build/tools/apksigner.jar com.android.apksigner.ApkSignerTool verify --print-certs VivoFire-2.0.apk
