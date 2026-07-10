#!/usr/bin/env bash
# generate-keystore.sh
#
# Generates a release keystore and writes all four GitHub Actions secrets
# to keystore-secrets.json in the project root.
#
# Usage:
#   chmod +x scripts/generate-keystore.sh
#   ./scripts/generate-keystore.sh
#
# Then copy the values from keystore-secrets.json into:
#   GitHub → repo → Settings → Secrets and variables → Actions

set -eu

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(dirname "$SCRIPT_DIR")"
KEYSTORE_FILE="$ROOT_DIR/release.jks"
OUTPUT_JSON="$ROOT_DIR/keystore-secrets.json"
echo $OUTPUT_JSON

# ── helpers ────────────────────────────────────────────────────────────────
random_password() {
  # 32 printable ASCII chars (letters + digits only, safe for all shells)
  LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 32
}

check_dependency() {
  if ! command -v "$1" &>/dev/null; then
    echo "ERROR: '$1' is required but not found in PATH." >&2
    echo "       Install a JDK (keytool) and ensure base64 is available." >&2
    exit 1
  fi
}

# ── checks ─────────────────────────────────────────────────────────────────
check_dependency keytool
check_dependency base64

if [ -f "$KEYSTORE_FILE" ]; then
  echo "WARNING: $KEYSTORE_FILE already exists."
  read -r -p "Overwrite it? [y/N] " confirm
  [[ "$confirm" =~ ^[Yy]$ ]] || { echo "Aborted."; exit 0; }
  rm -f "$KEYSTORE_FILE"
fi

# ── generate credentials ───────────────────────────────────────────────────
# keytool defaults to PKCS12 (even for a .jks file) since JDK 9+, and PKCS12
# forces the key password to equal the store password — keytool silently
# ignores a distinct -keypass. So both must be the same value here.
KEYSTORE_PASSWORD="$(random_password)"
KEY_PASSWORD="$KEYSTORE_PASSWORD"
KEY_ALIAS="release"

echo ""
echo "Generating keystore at: $KEYSTORE_FILE"
echo "  alias   : $KEY_ALIAS"
echo ""

keytool -genkey -v \
  -keystore  "$KEYSTORE_FILE" \
  -alias     "$KEY_ALIAS" \
  -keyalg    RSA \
  -keysize   4096 \
  -validity  10000 \
  -dname     "CN=InfraredManager, OU=Release, O=InfraredManager, L=Unknown, S=Unknown, C=US" \
  -storepass "$KEYSTORE_PASSWORD" \
  -keypass   "$KEY_PASSWORD" \
  2>&1 | grep -E '^\[|Generating|Storing|WARNING' || true

# ── base64-encode ──────────────────────────────────────────────────────────
if [[ "$(uname)" == "Darwin" ]]; then
  KEYSTORE_BASE64="$(base64 -i "$KEYSTORE_FILE")"
else
  KEYSTORE_BASE64="$(base64 -w 0 "$KEYSTORE_FILE")"
fi

# ── write JSON ─────────────────────────────────────────────────────────────
cat > "$OUTPUT_JSON" <<EOF
{
  "KEYSTORE_BASE64":    "$KEYSTORE_BASE64",
  "KEYSTORE_PASSWORD":  "$KEYSTORE_PASSWORD",
  "KEY_ALIAS":          "$KEY_ALIAS",
  "KEY_PASSWORD":       "$KEY_PASSWORD"
}
EOF

# ── done ───────────────────────────────────────────────────────────────────
echo ""
echo "✓ Keystore   : $KEYSTORE_FILE"
echo "✓ Secrets    : $OUTPUT_JSON"
echo ""
echo "Next steps:"
echo "  1. Open keystore-secrets.json"
echo "  2. Go to GitHub → repo → Settings → Secrets and variables → Actions"
echo "  3. Add each key/value as a new secret:"
echo "       KEYSTORE_BASE64"
echo "       KEYSTORE_PASSWORD"
echo "       KEY_ALIAS"
echo "       KEY_PASSWORD"
echo "  4. Delete keystore-secrets.json after copying the values"
echo "  5. Keep release.jks backed up somewhere safe (outside this repo)"
echo ""
echo "WARNING: Do NOT commit release.jks or keystore-secrets.json."
echo "         Both are already listed in .gitignore."
