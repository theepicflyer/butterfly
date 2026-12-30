# Shared by make_signing_key.sh and sign_apk.sh; sourced from the repository's root.
KEY_DIR="${BUTTERFLY_KEY_DIR:-$HOME/.config/butterfly}"
KEY_ALIAS=butterfly

# The newest apksigner of the Android SDK (33 or later is needed to sign with a rotated key).
apksigner_path() {
    local sdk dir
    [ -e local.properties ] && sdk=$(sed -n 's/^sdk\.dir=//p' local.properties)
    for dir in "${sdk:-}" "${ANDROID_HOME:-}" "$HOME/Android/Sdk"; do
        if [ -n "$dir" ] && ls "$dir"/build-tools/*/apksigner > /dev/null 2>&1; then
            ls "$dir"/build-tools/*/apksigner | sort -V | tail -1
            return
        fi
    done
    echo "No apksigner: install the Android SDK's build tools." >&2
    return 1
}
