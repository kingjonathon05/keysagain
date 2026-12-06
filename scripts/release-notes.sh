#!/usr/bin/env bash
# Prints Markdown release notes for TAG: the commits since the previous release.
#   scripts/release-notes.sh v1.4.0 [--version-code N] [--sha256 HEX]
# Previous release = the previous final release for a final tag (so beta changes are included again),
# or the previous tag of any kind for a pre-release. --version-code/--sha256 add the hidden markers the app reads.
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/version-lib.sh

TAG="${1:?usage: release-notes.sh <tag> [--version-code N] [--sha256 HEX]}"
shift
VERSION_CODE=""
SHA256=""
while [ $# -gt 0 ]; do
  case "$1" in
    --version-code) VERSION_CODE="$2"; shift 2 ;;
    --sha256) SHA256="$2"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
REPO="${GITHUB_REPOSITORY:-kingjonathon05/keysagain}"
VERSION="${TAG#v}"
ka_valid_version "$VERSION" || { echo "not a release tag: $TAG" >&2; exit 2; }
CODE=$(ka_version_code "$VERSION")
IS_PRE=false
[[ "$VERSION" == *-* ]] && IS_PRE=true

PREV=""
while read -r code tag; do
  [ -z "$code" ] && continue
  [ "$code" -ge "$CODE" ] && continue
  if [ "$IS_PRE" = false ] && [[ "$tag" == *-* ]]; then continue; fi
  PREV="$tag"
  break
done < <(ka_tags_by_code)

# Before the tag exists (release.sh previews the notes), describe HEAD.
END="$TAG"
git rev-parse -q --verify "refs/tags/$TAG" > /dev/null || END=HEAD
if [ -n "$PREV" ]; then RANGE="$PREV..$END"; else RANGE="$END"; fi

features=""; fixes=""; other=""
while IFS= read -r line; do
  subject="${line% (*}"
  lower=$(printf '%s' "$subject" | tr '[:upper:]' '[:lower:]')
  case "$lower" in
    "release v"*|"merge "*|"bump version"*) continue ;;
    feat*|add*|new*) features+="- ${line}"$'\n' ;;
    fix*|bug*) fixes+="- ${line}"$'\n' ;;
    *) other+="- ${line}"$'\n' ;;
  esac
done < <(git log --no-merges --format='%s (%h)' "$RANGE")

if [ -n "$PREV" ]; then
  echo "Changes since ${PREV#v}."
else
  echo "First release."
fi
echo
if [ -z "$features$fixes$other" ]; then
  echo "- No code changes."
  echo
fi
[ -n "$features" ] && printf '### New\n%s\n' "$features"
[ -n "$fixes" ] && printf '### Fixes\n%s\n' "$fixes"
[ -n "$other" ] && printf '### Other changes\n%s\n' "$other"
if [ -n "$PREV" ]; then
  echo "**Full changelog**: https://github.com/$REPO/compare/$PREV...$TAG"
fi
if [ "$IS_PRE" = true ]; then
  echo
  echo "_Pre-release: offered only to devices with the beta channel turned on._"
fi
echo
echo "<!-- keysagain:versionCode=${VERSION_CODE:-$CODE} -->"
[ -n "$SHA256" ] && echo "<!-- keysagain:sha256=$SHA256 -->"
exit 0
