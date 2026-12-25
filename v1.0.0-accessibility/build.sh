#!/usr/bin/env bash
set -euo pipefail

PROJECT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP_VERSION="${APP_VERSION:-1.0.0}"
APK_NAME="HzFlow-v${APP_VERSION}-Accessibility.apk"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/opt/android-sdk}}"
BUILD_TOOLS="${BUILD_TOOLS:-$(ls -d "${SDK}/build-tools/"* 2>/dev/null | sort -V | tail -n 1 || true)}"
PLATFORM="${PLATFORM:-$(ls "${SDK}/platforms/android-"*/android.jar 2>/dev/null | sort -V | tail -n 1 || true)}"

if [ -z "${BUILD_TOOLS}" ] || [ ! -d "${BUILD_TOOLS}" ]; then
  echo "ERROR: Android build-tools not found under ${SDK}/build-tools. Set ANDROID_HOME." >&2
  exit 1
fi
if [ -z "${PLATFORM}" ] || [ ! -f "${PLATFORM}" ]; then
  echo "ERROR: Android platform android.jar not found under ${SDK}/platforms. Set ANDROID_HOME." >&2
  exit 1
fi

OUT_DIR="${PROJECT_DIR}/build"
GEN_DIR="${OUT_DIR}/gen"
RES_DIR="${OUT_DIR}/res"
CLASSES_DIR="${OUT_DIR}/classes"
DEX_DIR="${OUT_DIR}/dex"

KEYSTORE="${KEYSTORE:-${PROJECT_DIR}/hzflow.keystore}"
KEY_ALIAS="${KEY_ALIAS:-hzflow}"
KEYSTORE_PASS="${KEYSTORE_PASS:-hzflow123}"
KEY_PASS="${KEY_PASS:-${KEYSTORE_PASS}}"

echo "==> Using SDK: ${SDK}"
echo "==> Using build-tools: ${BUILD_TOOLS}"
echo "==> Using platform: ${PLATFORM}"

rm -rf "${OUT_DIR}"
mkdir -p "${GEN_DIR}" "${RES_DIR}" "${CLASSES_DIR}" "${DEX_DIR}"

echo "==> Compiling resources with aapt2"
"${BUILD_TOOLS}/aapt2" compile --dir "${PROJECT_DIR}/res" -o "${RES_DIR}/resources.zip"

echo "==> Linking resources & generating R.java"
"${BUILD_TOOLS}/aapt2" link \
  -o "${OUT_DIR}/unsigned.apk" \
  -I "${PLATFORM}" \
  --manifest "${PROJECT_DIR}/AndroidManifest.xml" \
  --java "${GEN_DIR}" \
  --auto-add-overlay \
  "${RES_DIR}/resources.zip"

echo "==> Compiling Java sources (Java 11 bytecode for Android D8)"
find "${PROJECT_DIR}/src" "${GEN_DIR}" -name '*.java' > "${OUT_DIR}/sources.txt"
javac \
  --release 11 \
  -encoding UTF-8 \
  -Xlint:all \
  -Xlint:-deprecation \
  -Xlint:-rawtypes \
  -cp "${PLATFORM}" \
  -d "${CLASSES_DIR}" \
  @"${OUT_DIR}/sources.txt"

echo "==> Dexing bytecode with d8"
find "${CLASSES_DIR}" -name '*.class' > "${OUT_DIR}/classes.txt"
"${BUILD_TOOLS}/d8" \
  --release \
  --min-api 28 \
  --lib "${PLATFORM}" \
  --output "${DEX_DIR}" \
  $(cat "${OUT_DIR}/classes.txt")

echo "==> Packaging classes.dex into APK"
(
  cd "${DEX_DIR}"
  zip -u -9 "${OUT_DIR}/unsigned.apk" classes.dex
)

echo "==> Aligning APK with zipalign"
"${BUILD_TOOLS}/zipalign" -f -p 4 "${OUT_DIR}/unsigned.apk" "${OUT_DIR}/aligned.apk"

if [ ! -f "${KEYSTORE}" ]; then
  echo "==> Generating local signing keystore at ${KEYSTORE}"
  keytool -genkeypair \
    -v \
    -keystore "${KEYSTORE}" \
    -alias "${KEY_ALIAS}" \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -storepass "${KEYSTORE_PASS}" \
    -keypass "${KEY_PASS}" \
    -dname "CN=HzFlow, OU=Mobile, O=HzFlow, L=IN, S=IN, C=IN" >/dev/null 2>&1
fi

echo "==> Signing APK (v1 + v2 + v3)"
"${BUILD_TOOLS}/apksigner" sign \
  --ks "${KEYSTORE}" \
  --ks-key-alias "${KEY_ALIAS}" \
  --ks-pass "pass:${KEYSTORE_PASS}" \
  --key-pass "pass:${KEY_PASS}" \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "${OUT_DIR}/${APK_NAME}" \
  "${OUT_DIR}/aligned.apk"

echo "==> Verifying signature"
"${BUILD_TOOLS}/apksigner" verify --verbose "${OUT_DIR}/${APK_NAME}"

echo "==> Running unit tests"
mkdir -p "${OUT_DIR}/testclasses"
javac -cp "${PLATFORM}:${CLASSES_DIR}" -d "${OUT_DIR}/testclasses" "${PROJECT_DIR}/tests/RateCatalogTest.java"
java -cp "${OUT_DIR}/testclasses:${CLASSES_DIR}:${PLATFORM}" RateCatalogTest

echo "==> Done!"
ls -lh "${OUT_DIR}/${APK_NAME}"
sha256sum "${OUT_DIR}/${APK_NAME}"
