#!/usr/bin/env bash
# Runs the tests of ios/AnkiKit on this computer, which may run Linux.

set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

ios/build-core.sh generate lib --sdk host
flags=(-Xlinker "-L$PWD/out/ios/lib/host" -Xlinker -lanki_ios_bridge)
if [ "$(uname)" = Darwin ]; then
    for framework in Accelerate CoreFoundation Security SystemConfiguration; do
        flags+=(-Xlinker -framework -Xlinker "$framework")
    done
fi
export ANKI_SYNC_SERVER=$PWD/out/ios/rust/release/anki-sync-server
exec swift test --package-path ios/AnkiKit "${flags[@]}" "$@"
