# shellcheck shell=bash
# Shared version helpers for release.sh and release-notes.sh (bash 3.2 compatible, macOS default).
# Scheme (same as app/version.gradle.kts and core/update/.../AppVersion.kt):
#   versionCode = major*1000000 + minor*10000 + patch*100 + suffix
#   suffix      = alpha.N -> 1+N, beta.N -> 33+N, rc.N -> 65+N, final -> 99   (N in 0..31)

KA_VERSION_RE='^([0-9]{1,4})\.([0-9]{1,2})\.([0-9]{1,2})(-(alpha|beta|rc)\.([0-9]{1,2}))?$'

# ka_valid_version 1.4.0-beta.2 -> exit status
ka_valid_version() {
  [[ "$1" =~ $KA_VERSION_RE ]] || return 1
  [ "${BASH_REMATCH[1]}" -le 2099 ] || return 1
  [ -z "${BASH_REMATCH[6]}" ] || [ "$((10#${BASH_REMATCH[6]}))" -le 31 ] || return 1
}

# ka_version_code 1.4.0-beta.2 -> 1040035
ka_version_code() {
  local v="$1"
  ka_valid_version "$v" || { echo "invalid version: $v" >&2; return 1; }
  [[ "$v" =~ $KA_VERSION_RE ]]
  local major=$((10#${BASH_REMATCH[1]})) minor=$((10#${BASH_REMATCH[2]})) patch=$((10#${BASH_REMATCH[3]}))
  local kind="${BASH_REMATCH[5]}" num="${BASH_REMATCH[6]}" suffix=99
  case "$kind" in
    alpha) suffix=$((1 + 10#$num)) ;;
    beta) suffix=$((33 + 10#$num)) ;;
    rc) suffix=$((65 + 10#$num)) ;;
  esac
  echo $((major * 1000000 + minor * 10000 + patch * 100 + suffix))
}

# Prints "<versionCode> <tag>" for every valid v* tag, highest first.
ka_tags_by_code() {
  local tag v
  git tag -l 'v*' | while read -r tag; do
    v="${tag#v}"
    if ka_valid_version "$v"; then echo "$(ka_version_code "$v") $tag"; fi
  done | sort -rn
}
