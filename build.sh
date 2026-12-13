#!/data/data/com.termux/files/usr/bin/bash
# 桌宠樊醺儿 —— Termux 本地打包（不依赖 Android Studio / gradle）
#   aapt2 编资源 → javac 编 Java → d8 生成 classes.dex → 塞进 APK → apksigner 签名
set -e
cd "$(dirname "$0")"

JAR=lib/android.jar
OUT=build
APK=桌宠樊醺儿.apk
API=26

rm -rf $OUT && mkdir -p $OUT/res $OUT/classes $OUT/dex

echo "[1/6] 编译资源"
aapt2 compile --dir res -o $OUT/res.zip

echo "[2/6] 链接资源 + 清单（生成基础 APK，含 assets）"
aapt2 link -o $OUT/base.apk \
  -I "$JAR" \
  --manifest AndroidManifest.xml \
  -A assets \
  --java $OUT/gen \
  --min-sdk-version $API --target-sdk-version 34 \
  $OUT/res.zip

echo "[3/6] 编译 Java"
javac -source 8 -target 8 -nowarn -Xlint:-options \
  -classpath "$JAR" -d $OUT/classes \
  src/com/dsh/pet/*.java

echo "[4/6] 打包 class + d8 生成 dex"
jar cf $OUT/app.jar -C $OUT/classes .
d8 --lib "$JAR" --min-api $API --output $OUT/dex $OUT/app.jar

echo "[5/6] 合成 APK"
cp $OUT/base.apk $OUT/unsigned.apk
cd $OUT && zip -q -j unsigned.apk dex/classes.dex && cd ..
# classes.dex 必须在根目录，zip -j 已处理；再补一次保险
unzip -l $OUT/unsigned.apk | grep -q 'classes.dex' || { echo "✗ classes.dex 没进去"; exit 1; }

echo "[6/6] 签名"
apksigner sign --ks keystore.jks --ks-pass pass:android --key-pass pass:android \
  --min-sdk-version $API --out "$APK" $OUT/unsigned.apk
apksigner verify "$APK" && echo "   签名校验通过 ✓"

echo
echo "✅ $APK  ($(stat -c %s "$APK") bytes)"
