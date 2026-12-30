#!/usr/bin/env bash
# Signs a built APK, in place, with the app's private key:
#
#     tools/sign_apk.sh app/build/outputs/apk/release/app-release.apk
#
# Gradle signs every build with keystore/debug.keystore, which is public. Once keystore/lineage
# exists (tools/make_signing_key.sh), phones only take builds signed again here.
#
# The key: $SIGNING_KEYSTORE (base64) and $SIGNING_PASSWORD, as in CI, else ~/.config/butterfly.
# Without a key the APK stays as it is, unless $SIGNING_REQUIRED is "true".
set -euo pipefail
umask 077
apk=$(realpath "$1")
cd "$(dirname "$0")/.."
. tools/signing_common.sh

if [ ! -e keystore/lineage ]; then
    echo "No private key yet (tools/make_signing_key.sh): keeping the public one."
    exit 0
fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
if [ -n "${SIGNING_KEYSTORE:-}" ]; then
    base64 -d <<< "$SIGNING_KEYSTORE" > "$tmp/release.p12"
    printf '%s\n' "$SIGNING_PASSWORD" > "$tmp/password"
elif [ -e "$KEY_DIR/release.p12" ]; then
    cp "$KEY_DIR/release.p12" "$KEY_DIR/password" "$tmp"
elif [ "${SIGNING_REQUIRED:-}" = true ]; then
    echo "keystore/lineage names a private key, but the key isn't here: set the secrets SIGNING_KEYSTORE and SIGNING_PASSWORD." >&2
    exit 1
else
    echo "Warning: no private key here. This APK won't install over a released Butterfly." >&2
    exit 0
fi

# Phones with Android 12 or older only know the first key; 13 and later get the new one.
"$(apksigner_path)" sign --lineage keystore/lineage \
    --ks keystore/debug.keystore --ks-key-alias androiddebugkey --ks-pass pass:android \
    --next-signer --ks "$tmp/release.p12" --ks-key-alias "$KEY_ALIAS" --ks-pass "file:$tmp/password" \
    "$apk"
chmod 644 "$apk"
rm -f "$apk.idsig" # for adb's incremental installs only
"$(apksigner_path)" verify "$apk"
echo "Signed $apk with the private key."
