#!/usr/bin/env bash
# Cuts a release: works out the next version, tags it and pushes the tag. GitHub Actions does the rest
# (.github/workflows/release.yml builds, signs and publishes the APK). The tag is the only place the version lives.
#
#   scripts/release.sh patch            # 1.3.0 -> 1.3.1
#   scripts/release.sh minor            # 1.3.0 -> 1.4.0
#   scripts/release.sh major            # 1.3.0 -> 2.0.0
#   scripts/release.sh beta [minor]     # 1.3.0 -> 1.4.0-beta.1, then 1.4.0-beta.2 ... (bump kind defaults to minor)
#   scripts/release.sh rc [minor]       # like beta, for release candidates
#   scripts/release.sh final            # 1.4.0-beta.3 -> 1.4.0
#   scripts/release.sh 1.5.2            # an explicit version
# Options: --dry-run (show what would happen), --yes (don't ask), --test (run unit tests first),
#          --allow-branch (release from a branch other than main), --remote NAME (default origin)
set -euo pipefail
cd "$(dirname "$0")/.."
. scripts/version-lib.sh

usage() { sed -n '2,15p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }

KIND=""; BUMP=""; DRY=false; YES=false; TEST=false; ALLOW_BRANCH=false; REMOTE=origin
while [ $# -gt 0 ]; do
  case "$1" in
    -h|--help) usage ;;
    --dry-run) DRY=true ;;
    --yes|-y) YES=true ;;
    --test) TEST=true ;;
    --allow-branch) ALLOW_BRANCH=true ;;
    --remote) REMOTE="$2"; shift ;;
    patch|minor|major)
      if [ -z "$KIND" ]; then KIND="$1"; else BUMP="$1"; fi ;;
    beta|rc|alpha|final|promote) KIND="$1" ;;
    v[0-9]*|[0-9]*) KIND=explicit; EXPLICIT="${1#v}" ;;
    *) echo "unknown argument: $1" >&2; usage 2 ;;
  esac
  shift
done
[ -n "$KIND" ] || usage 2

die() { echo "release: $*" >&2; exit 1; }

# --- preconditions ---------------------------------------------------------------------------------------------
git rev-parse --is-inside-work-tree > /dev/null 2>&1 || die "not in a git repository"
[ -z "$(git status --porcelain)" ] || die "working tree has uncommitted changes"
BRANCH=$(git rev-parse --abbrev-ref HEAD)
if [ "$BRANCH" != "main" ] && [ "$ALLOW_BRANCH" = false ]; then die "on branch '$BRANCH'; releases come from main (use --allow-branch to override)"; fi
if git remote get-url "$REMOTE" > /dev/null 2>&1; then
  git fetch --quiet --tags "$REMOTE"
  if [ "$BRANCH" = "main" ] && git rev-parse -q --verify "$REMOTE/main" > /dev/null; then
    git fetch --quiet "$REMOTE" main
    [ "$(git rev-parse HEAD)" = "$(git rev-parse "$REMOTE/main")" ] || die "main isn't in sync with $REMOTE/main (pull or push first)"
  fi
else
  [ "$DRY" = true ] || die "remote '$REMOTE' not configured (git remote add $REMOTE git@github.com:kingjonathon05/keysagain.git)"
fi

# --- current versions ------------------------------------------------------------------------------------------
LATEST_TAG=$(ka_tags_by_code | awk 'NR == 1 { print $2 }')
LATEST_FINAL_TAG=$(ka_tags_by_code | awk '$2 !~ /-/ && !found { print $2; found = 1 }')
LATEST="${LATEST_TAG#v}"; LATEST="${LATEST:-0.0.0}"
LATEST_FINAL="${LATEST_FINAL_TAG#v}"; LATEST_FINAL="${LATEST_FINAL:-0.0.0}"
[ -z "$LATEST_TAG" ] && LATEST_FINAL="0.0.0"

split() { # split 1.4.0-beta.2 -> sets MA MI PA PK PN
  [[ "$1" =~ $KA_VERSION_RE ]] || die "bad version $1"
  MA=$((10#${BASH_REMATCH[1]})); MI=$((10#${BASH_REMATCH[2]})); PA=$((10#${BASH_REMATCH[3]}))
  PK="${BASH_REMATCH[5]}"; PN="${BASH_REMATCH[6]:-0}"
}
bumped() { # bumped <kind> from latest final
  split "$LATEST_FINAL"
  case "$1" in
    patch) echo "$MA.$MI.$((PA + 1))" ;;
    minor) echo "$MA.$((MI + 1)).0" ;;
    major) echo "$((MA + 1)).0.0" ;;
  esac
}

case "$KIND" in
  patch|minor|major) NEXT=$(bumped "$KIND") ;;
  alpha|beta|rc)
    split "$LATEST"
    if [ "$PK" = "$KIND" ] && [ -z "$BUMP" ]; then
      NEXT="$MA.$MI.$PA-$KIND.$((10#$PN + 1))"                      # next beta of the same version
    elif [ -n "$PK" ] && [ -z "$BUMP" ]; then
      NEXT="$MA.$MI.$PA-$KIND.1"                                     # e.g. beta -> rc of the same version
    else
      NEXT="$(bumped "${BUMP:-minor}")-$KIND.1"
    fi ;;
  final|promote)
    split "$LATEST"
    [ -n "$PK" ] || die "latest tag $LATEST_TAG is already a final release"
    NEXT="$MA.$MI.$PA" ;;
  explicit) NEXT="$EXPLICIT" ;;
esac

ka_valid_version "$NEXT" || die "computed version '$NEXT' is outside the scheme (see docs/RELEASING.md)"
NEXT_CODE=$(ka_version_code "$NEXT")
if [ -n "$LATEST_TAG" ]; then
  LATEST_CODE=$(ka_version_code "$LATEST")
  [ "$NEXT_CODE" -gt "$LATEST_CODE" ] || die "$NEXT (versionCode $NEXT_CODE) isn't newer than $LATEST ($LATEST_CODE)"
fi
TAG="v$NEXT"
git rev-parse -q --verify "refs/tags/$TAG" > /dev/null && die "tag $TAG already exists"

echo "Latest release : ${LATEST_TAG:-none}"
echo "New release    : $TAG (versionCode $NEXT_CODE)$([[ "$NEXT" == *-* ]] && echo ', pre-release')"
echo "Commit         : $(git log -1 --format='%h %s')"
echo
echo "----- release notes preview -----"
scripts/release-notes.sh "$TAG"
echo "---------------------------------"

if [ "$DRY" = true ]; then echo "Dry run: nothing tagged."; exit 0; fi

if [ "$TEST" = true ]; then
  ./gradlew testDebugUnitTest :core:model:test :core:testing:test
fi

if [ "$YES" = false ]; then
  printf 'Tag %s and push it to %s? [y/N] ' "$TAG" "$REMOTE"
  read -r answer
  case "$answer" in y|Y|yes|YES) ;; *) echo "Cancelled."; exit 1 ;; esac
fi

git tag -a "$TAG" -m "Keys Again $NEXT"
git push "$REMOTE" "$TAG"
echo
echo "Pushed $TAG. The Release workflow is building it:"
echo "  https://github.com/kingjonathon05/keysagain/actions/workflows/release.yml"
command -v gh > /dev/null && echo "  (or: gh run watch --repo kingjonathon05/keysagain)"
exit 0
