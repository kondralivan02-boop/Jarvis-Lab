#!/usr/bin/env bash
set -euo pipefail

SDK_ROOT="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/workspaces/.android-sdk}}"
TOOLS_VERSION="15859902"
TOOLS_ZIP="commandlinetools-linux-${TOOLS_VERSION}_latest.zip"
TOOLS_URL="https://dl.google.com/android/repository/${TOOLS_ZIP}"
TOOLS_SHA256="4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583"

missing_tools=()
for tool in curl unzip sha256sum; do
  command -v "$tool" >/dev/null 2>&1 || missing_tools+=("$tool")
done

if (("${#missing_tools[@]}" > 0)); then
  echo "Missing required setup tools: ${missing_tools[*]}" >&2
  exit 1
fi

mkdir -p "$SDK_ROOT/cmdline-tools"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

curl --fail --location \
  --retry 8 \
  --retry-delay 2 \
  --retry-all-errors \
  --connect-timeout 20 \
  --output "$TMP_DIR/$TOOLS_ZIP" \
  "$TOOLS_URL"

echo "$TOOLS_SHA256  $TMP_DIR/$TOOLS_ZIP" | sha256sum -c -

unzip -q "$TMP_DIR/$TOOLS_ZIP" -d "$TMP_DIR/tools"
rm -rf "$SDK_ROOT/cmdline-tools/latest"
mv "$TMP_DIR/tools/cmdline-tools" "$SDK_ROOT/cmdline-tools/latest"

export PATH="$SDK_ROOT/cmdline-tools/latest/bin:$SDK_ROOT/platform-tools:$PATH"

yes | sdkmanager --licenses >/dev/null || true
sdkmanager   "platforms;android-37.0"   "build-tools;36.0.0"   "platform-tools"

# sdkmanager may finish without installing every requested package.
# Validate the files Gradle, signing verification and device tools need.
if [[ ! -f "$SDK_ROOT/platforms/android-37.0/android.jar" ]]; then
  echo "Android SDK incomplete: platforms;android-37.0 (android.jar missing)" >&2
  exit 1
fi
if [[ ! -x "$SDK_ROOT/build-tools/36.0.0/apksigner" ]]; then
  echo "Android SDK incomplete: build-tools;36.0.0 (apksigner missing)" >&2
  exit 1
fi
if [[ ! -x "$SDK_ROOT/platform-tools/adb" ]]; then
  echo "Android SDK incomplete: platform-tools (adb missing)" >&2
  exit 1
fi

echo
echo "Android SDK ready: $SDK_ROOT"
echo "Bootstrap build:"
echo "  ./gradlew --no-daemon :bootstrap:assembleDebug"
echo "Full app compile:"
echo "  ./gradlew --no-daemon :app:assembleDebug"
