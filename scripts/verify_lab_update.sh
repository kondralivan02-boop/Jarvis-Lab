#!/usr/bin/env bash
set -euo pipefail

if (( $# != 2 )); then
    echo "Usage: bash scripts/verify_lab_update.sh OLD_LAB.apk NEW_LAB.apk" >&2
    exit 2
fi
old_apk="$1"
new_apk="$2"
test -f "$old_apk" && test -f "$new_apk" || {
    echo "Both Lab APK files must exist" >&2
    exit 2
}

sdk_root="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/workspaces/.android-sdk}}"
apksigner="$(find "$sdk_root/build-tools" -type f -name apksigner 2>/dev/null | sort -V | tail -n 1)"
apanalyzer="$(find "$sdk_root" -type f -name apkanalyzer 2>/dev/null | sort -V | tail -n 1)"
[[ -n "$apksigner" && -n "$apanalyzer" ]] || {
    echo "Android apksigner and apkanalyzer are required" >&2
    exit 2
}

certificate_digest() {
    local output
    output="$("$apksigner" verify --verbose --print-certs "$1")"
    printf '%s\n' "$output" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p' | head -n 1 | tr -d '\r\n[:space:]'
}
application_id() {
    "$apanalyzer" manifest application-id "$1" | tr -d '\r\n[:space:]'
}

old_id="$(application_id "$old_apk")"
new_id="$(application_id "$new_apk")"
if [[ "$old_id" != "io.jarvis.mobile.lab" || "$new_id" != "io.jarvis.mobile.lab" ]]; then
    echo "BLOCKED: both APKs must use io.jarvis.mobile.lab (old=$old_id, new=$new_id)" >&2
    exit 3
fi

old_cert="$(certificate_digest "$old_apk")"
new_cert="$(certificate_digest "$new_apk")"
if [[ -z "$old_cert" || -z "$new_cert" ]]; then
    echo "BLOCKED: signer certificate SHA-256 could not be determined" >&2
    exit 3
fi
if [[ "$old_cert" != "$new_cert" ]]; then
    echo "BLOCKED: Lab signature changed; cannot upgrade an existing Lab install without data loss" >&2
    exit 3
fi

old_version="$("$apanalyzer" manifest version-code "$old_apk" | tr -d '\r\n[:space:]')"
new_version="$("$apanalyzer" manifest version-code "$new_apk" | tr -d '\r\n[:space:]')"
if [[ ! "$old_version" =~ ^[0-9]+$ || ! "$new_version" =~ ^[0-9]+$ ]] || (( new_version <= old_version )); then
    echo "BLOCKED: versionCode must increase (old=$old_version new=$new_version)" >&2
    exit 3
fi

echo "LAB UPDATE COMPATIBILITY: PASS"
echo "PACKAGE: io.jarvis.mobile.lab"
echo "SIGNER_SHA256: $new_cert"
