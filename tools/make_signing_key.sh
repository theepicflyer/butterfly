#!/usr/bin/env bash
# Makes the app's private signing key. Run once, on your own computer:
#
#     tools/make_signing_key.sh
#
# 1. Creates the key in ~/.config/butterfly (release.p12 and its password). Never in the repository.
# 2. Writes keystore/lineage: the old, public key's statement that the new one takes over, which
#    lets phones update without losing anything. It is public; commit it.
# 3. Gives GitHub Actions the key as two encrypted secrets, so CI can sign (tools/sign_apk.sh).
#
# Safe to run again: it keeps what is already there. Needs keytool (JDK), the Android SDK's
# build tools, and gh, logged in to the repository's owner.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
. tools/signing_common.sh

mkdir -p "$KEY_DIR"
if [ -e "$KEY_DIR/release.p12" ]; then
    echo "Using the key in $KEY_DIR."
elif [ -e keystore/lineage ]; then
    echo "keystore/lineage already names a key, but $KEY_DIR/release.p12 isn't here." >&2
    echo "Put release.p12 and password back from your password manager." >&2
    exit 1
else
    openssl rand -hex 24 > "$KEY_DIR/password"
    keytool -genkeypair -storetype PKCS12 -keystore "$KEY_DIR/release.p12" -storepass:file "$KEY_DIR/password" \
        -alias "$KEY_ALIAS" -keyalg RSA -keysize 4096 -validity 18250 -dname "CN=Butterfly" 2> /dev/null
    echo "Made a new key in $KEY_DIR."
fi

if [ ! -e keystore/lineage ]; then
    # The old key's updates keep their data, and that is all it may still do: no going back to it.
    "$(apksigner_path)" rotate --out keystore/lineage \
        --old-signer --ks keystore/debug.keystore --ks-key-alias androiddebugkey --ks-pass pass:android \
        --set-installed-data true --set-shared-uid false --set-permission false --set-rollback false --set-auth false \
        --new-signer --ks "$KEY_DIR/release.p12" --ks-key-alias "$KEY_ALIAS" --ks-pass "file:$KEY_DIR/password"
    chmod 644 keystore/lineage
    echo "Wrote keystore/lineage."
fi

base64 < "$KEY_DIR/release.p12" | gh secret set SIGNING_KEYSTORE
gh secret set SIGNING_PASSWORD < "$KEY_DIR/password"

cat <<END

Two things left:
1. Save both files in your password manager: $KEY_DIR/release.p12 and $KEY_DIR/password.
   GitHub never gives a secret back. Without this copy the key is lost with this computer.
2. Commit keystore/lineage and merge it. Every build after that is signed with the new key.
END
