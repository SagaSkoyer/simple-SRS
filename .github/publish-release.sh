#!/usr/bin/env bash
# Publishes the files built by android.yml, windows.yml or macos.yml as the release
# "simpleSRS - <platform> - v<N>", then removes that platform's older releases.
#
#   publish-release.sh <platform> <dir> [gh release create options]
#
# N is shared by all platforms and goes up by one with each release. The release's tag is
# "v<N>"; creating a tag fails if it exists, so two platforms publishing at the same time can't
# get the same number.
#
# "vNEXT" in the file names, in <dir>/SHA256SUMS* and in notes.md becomes "v<N>". For a release
# published by hand, the files are attached to it instead, without a number in their names.
#
# Needs: GH_TOKEN, GH_REPO, RELEASE_TAG (the release published by hand, if any), and notes.md in
# the current directory.
set -euo pipefail

platform=$1 dir=$2
shift 2

# set_version <from> <to>
set_version() {
  local f
  for f in "$dir"/*"$1"*; do mv "$f" "${f/"$1"/"$2"}"; done
  sed -i "s/$1/$2/g" "$dir"/SHA256SUMS* notes.md
}

if [ "$GITHUB_EVENT_NAME" = release ]; then
  set_version -vNEXT ""
  gh release upload "$RELEASE_TAG" "$dir"/* --clobber
  exit 0
fi

# A platform's old release is only removed once its new one is out, so the highest number used
# so far always still has its tag.
refs=$(gh api --paginate "repos/$GH_REPO/git/matching-refs/tags/v" --jq '.[].ref')
n=$(sed -nE 's#^refs/tags/v([0-9]+)$#\1#p' <<< "$refs" | sort -n | tail -1)
n=$((${n:-0} + 1))
until out=$(gh api "repos/$GH_REPO/git/refs" -f ref="refs/tags/v$n" -f sha="$GITHUB_SHA" 2>&1); do
  if [[ $out != *"already exists"* ]]; then
    echo "$out" >&2
    exit 1
  fi
  n=$((n + 1))
done
tag=v$n

set_version vNEXT "$tag"
if ! gh release create "$tag" "$dir"/* --verify-tag \
  --title "simpleSRS - $platform - $tag" --notes-file notes.md "$@"; then
  # give the number back
  gh api -X DELETE "repos/$GH_REPO/git/refs/tags/$tag" || true
  exit 1
fi

# The second prefix is how these releases were tagged before they were numbered.
old_releases=$(gh release list --limit 1000 --json tagName,name --jq ".[]
  | select((.name | startswith(\"simpleSRS - $platform - \")) or (.tagName | startswith(\"${platform,,}-\")))
  | .tagName")
while read -r old; do
  if [ -n "$old" ] && [ "$old" != "$tag" ]; then gh release delete "$old" --yes --cleanup-tag; fi
done <<< "$old_releases"
