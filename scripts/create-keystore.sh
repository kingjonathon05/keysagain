#!/usr/bin/env bash
# One-time: creates the release signing keystore on the Mac Studio, OUTSIDE the repo, and prints what to put in
# GitHub (base64 keystore + `gh secret set` commands). Every future release must be signed with this key, or
# installed apps will refuse the update, so back it up (password manager / encrypted backup).
#
#   scripts/create-keystore.sh                 # creates ~/.keysagain/keysagain-release.jks + keystore.properties
#   scripts/create-keystore.sh --set-secrets   # ...and runs the `gh secret set` commands for you (needs `gh auth login`)
#   scripts/create-keystore.sh --print         # re-print the commands for an existing keystore
# Env: KEYSAGAIN_SECRETS_DIR (default ~/.keysagain), KEYSAGAIN_KEY_ALIAS (default keysagain),
#      KEYSAGAIN_REPO (default kingjonathon05/keysagain), KEYSAGAIN_DNAME (certificate subject)
set -euo pipefail

DIR="${KEYSAGAIN_SECRETS_DIR:-$HOME/.keysagain}"
ALIAS="${KEYSAGAIN_KEY_ALIAS:-keysagain}"
REPO="${KEYSAGAIN_REPO:-kingjonathon05/keysagain}"
DNAME="${KEYSAGAIN_DNAME:-CN=Keys Again, O=Keys Again}"
KS="$DIR/keysagain-release.jks"
PROPS="$DIR/keystore.properties"
MODE=create
for arg in "$@"; do
  case "$arg" in
    --set-secrets) SET_SECRETS=true ;;
    --print) MODE=print ;;
    -h|--help) sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "unknown argument: $arg" >&2; exit 2 ;;
  esac
done
SET_SECRETS="${SET_SECRETS:-false}"
die() { echo "create-keystore: $*" >&2; exit 1; }

# Never inside a git work tree: the keystore must not be committable by accident.
mkdir -p "$DIR"
if git -C "$DIR" rev-parse --is-inside-work-tree > /dev/null 2>&1; then
  die "$DIR is inside a git repository; choose a directory outside any repo (KEYSAGAIN_SECRETS_DIR)"
fi
chmod 700 "$DIR"

find_keytool() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/keytool" ]; then echo "$JAVA_HOME/bin/keytool"; return; fi
  local studio="/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/keytool"
  if [ -x "$studio" ]; then echo "$studio"; return; fi
  command -v keytool || die "keytool not found; set JAVA_HOME (e.g. to Android Studio's jbr)"
}
KEYTOOL=$(find_keytool)

if [ "$MODE" = create ]; then
  [ -e "$KS" ] && die "$KS already exists. Never replace a release key that has shipped; use --print to see the commands again."
  command -v openssl > /dev/null || die "openssl not found"
  # PKCS12 uses one password for the store and the key. Passed to keytool via env, never on the command line.
  KEYSAGAIN_PW=$(openssl rand -base64 48 | tr -dc 'A-Za-z0-9' | cut -c1-40)
  export KEYSAGAIN_PW
  umask 077
  "$KEYTOOL" -genkeypair -v \
    -keystore "$KS" -storetype PKCS12 \
    -alias "$ALIAS" -keyalg RSA -keysize 4096 -validity 10950 \
    -dname "$DNAME" \
    -storepass:env KEYSAGAIN_PW -keypass:env KEYSAGAIN_PW > /dev/null 2>&1 || die "keytool failed"
  cat > "$PROPS" <<PROPS_EOF
# Keys Again release signing. Lives outside the repo; never commit. See docs/RELEASING.md.
storeFile=$KS
storePassword=$KEYSAGAIN_PW
keyAlias=$ALIAS
keyPassword=$KEYSAGAIN_PW
PROPS_EOF
  chmod 600 "$KS" "$PROPS"
  unset KEYSAGAIN_PW
  echo "Created $KS"
  echo "Passwords saved in $PROPS (mode 600)."
else
  [ -f "$KS" ] && [ -f "$PROPS" ] || die "no keystore at $KS (run without --print to create one)"
fi

prop() { sed -n "s/^$1=//p" "$PROPS" | sed -n 1p; }
export KEYSAGAIN_PW="$(prop storePassword)"
FINGERPRINT=$("$KEYTOOL" -list -v -keystore "$KS" -storetype PKCS12 -alias "$(prop keyAlias)" -storepass:env KEYSAGAIN_PW \
  | sed -n 's/^[[:space:]]*SHA256: //p' | sed -n 1p)
unset KEYSAGAIN_PW

cat <<EOF2

Signing certificate SHA-256: $FINGERPRINT

== Keystore as base64 (the value of the KEYSAGAIN_KEYSTORE_BASE64 secret) ==
$(base64 < "$KS" | tr -d '\n')

== Add the GitHub secrets (run from anywhere, after 'gh auth login') ==
base64 < "$KS" | tr -d '\n' | gh secret set KEYSAGAIN_KEYSTORE_BASE64 --repo $REPO
sed -n 's/^storePassword=//p' "$PROPS" | tr -d '\n' | gh secret set KEYSAGAIN_KEYSTORE_PASSWORD --repo $REPO
gh secret set KEYSAGAIN_KEY_ALIAS --repo $REPO --body "$(prop keyAlias)"
sed -n 's/^keyPassword=//p' "$PROPS" | tr -d '\n' | gh secret set KEYSAGAIN_KEY_PASSWORD --repo $REPO
gh variable set KEYSAGAIN_CERT_SHA256 --repo $REPO --body "$FINGERPRINT"

== Local release builds (optional) ==
ln -s "$PROPS" <repo>/keystore.properties     # gitignored; app/build.gradle.kts reads it

Back up $DIR now (password manager or encrypted backup). If this key is lost, installed copies of
Keys Again can't be updated any more; they would have to be uninstalled first.
EOF2

if [ "$SET_SECRETS" = true ]; then
  command -v gh > /dev/null || die "gh (GitHub CLI) not found; run the commands above by hand"
  base64 < "$KS" | tr -d '\n' | gh secret set KEYSAGAIN_KEYSTORE_BASE64 --repo "$REPO"
  sed -n 's/^storePassword=//p' "$PROPS" | tr -d '\n' | gh secret set KEYSAGAIN_KEYSTORE_PASSWORD --repo "$REPO"
  gh secret set KEYSAGAIN_KEY_ALIAS --repo "$REPO" --body "$(prop keyAlias)"
  sed -n 's/^keyPassword=//p' "$PROPS" | tr -d '\n' | gh secret set KEYSAGAIN_KEY_PASSWORD --repo "$REPO"
  gh variable set KEYSAGAIN_CERT_SHA256 --repo "$REPO" --body "$FINGERPRINT"
  echo "Secrets and KEYSAGAIN_CERT_SHA256 set on $REPO."
fi
