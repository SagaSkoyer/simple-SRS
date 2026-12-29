#!/usr/bin/env bash
# Builds the iOS app; needs a Mac with Xcode and XcodeGen. Run ios/build-core.sh first.
#
# Usage: ios/build-app.sh project   only make ios/App/SimpleSRS.xcodeproj
#        ios/build-app.sh test      run the UI tests in the simulator
#        ios/build-app.sh archive   make out/ios/SimpleSRS.xcarchive, which is not signed yet
#
# The archive takes its bundle ID and build number from IOS_BUNDLE_ID and IOS_BUILD_NUMBER.

set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

OUT=$PWD/out/ios
PROJECT=ios/App/SimpleSRS.xcodeproj
xcodegen generate --quiet --spec ios/App/project.yml

flags=(-project "$PROJECT" -scheme SimpleSRS -derivedDataPath "$OUT/xcode" -skipPackagePluginValidation)
case ${1:-} in
    project) ;;
    test)
        # any recent iPhone will do
        id=$(xcrun simctl list devices available -j | python3 -c '
import json, sys
devices = json.load(sys.stdin)["devices"]
found = [(tuple(map(int, runtime.rsplit("iOS-", 1)[1].split("-"))), "Pro" not in d["name"], d["udid"])
         for runtime, ds in devices.items() if "iOS-" in runtime for d in ds if d["name"].startswith("iPhone")]
print(max(found)[2])')
        rm -rf "$OUT/tests.xcresult"
        xcodebuild test "${flags[@]}" -destination "id=$id" -resultBundlePath "$OUT/tests.xcresult"
        ;;
    archive)
        rm -rf "$OUT/SimpleSRS.xcarchive"
        xcodebuild archive "${flags[@]}" -destination generic/platform=iOS \
            -archivePath "$OUT/SimpleSRS.xcarchive" CODE_SIGNING_ALLOWED=NO \
            APP_BUNDLE_ID="${IOS_BUNDLE_ID:-com.simplesrs.app}" \
            CURRENT_PROJECT_VERSION="${IOS_BUILD_NUMBER:-1}" \
            SOURCE_COMMIT="$(git rev-parse HEAD)"
        ;;
    *) sed -n '2,/^$/p' "$0" >&2; exit 1 ;;
esac
