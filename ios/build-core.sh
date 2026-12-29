#!/usr/bin/env bash
# Builds what the iOS app needs from the rest of this repository, into out/ios:
#
#   web/            the web pages (stats, deck options, reviewer...)
#   lib/<sdk>/      the Rust core as a static library, per SDK
#
# and generates the Swift interface to the core in ios/AnkiKit.
#
# Usage: ios/build-core.sh [generate|web|lib]... [--sdk iphoneos|iphonesimulator|host]...
#
# With no step named, all of them run. The host SDK is this computer, for the tests of AnkiKit,
# which also run on Linux. Run it through the recipes in the justfile.

set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

SWIFT_PROTOBUF_VERSION=1.30.0 # keep in step with ios/AnkiKit/Package.swift
OUT=$PWD/out/ios
PROTOC=$PWD/out/extracted/protoc/bin/protoc
KIT=$PWD/ios/AnkiKit/Sources
export IPHONEOS_DEPLOYMENT_TARGET=17.0
# a target folder of its own, as anki_i18n is built differently with STRINGS_JSON set
export CARGO_TARGET_DIR=$OUT/rust STRINGS_JSON=$OUT/strings.json

steps=()
sdks=()
while [ $# -gt 0 ]; do
    case $1 in
        --sdk) sdks+=("$2"); shift ;;
        generate | web | lib) steps+=("$1") ;;
        *) echo "unknown argument: $1" >&2; exit 1 ;;
    esac
    shift
done
[ ${#steps[@]} -gt 0 ] || steps=(generate web lib)
[ ${#sdks[@]} -gt 0 ] || sdks=(iphoneos iphonesimulator)

ninja() {
    # the main build has its own target folder and translations
    env -u CARGO_TARGET_DIR -u STRINGS_JSON ./ninja "$@"
}

generate() {
    ninja extract:protoc rslib:proto
    # writes strings.json as well
    cargo build --release -p anki_i18n -p anki_ios_codegen
    "$CARGO_TARGET_DIR/release/anki_ios_codegen" \
        out/rslib/proto/descriptors.bin "$STRINGS_JSON" "$KIT/AnkiKit/Generated"

    local plugin=$OUT/swift-protobuf/.build/release/protoc-gen-swift
    if [ ! -x "$plugin" ]; then
        rm -rf "$OUT/swift-protobuf"
        git -c advice.detachedHead=false clone -q --depth 1 -b "$SWIFT_PROTOBUF_VERSION" \
            https://github.com/apple/swift-protobuf "$OUT/swift-protobuf"
        swift build -c release --package-path "$OUT/swift-protobuf" --product protoc-gen-swift
    fi
    mkdir -p "$KIT/AnkiProto/Generated"
    rm -f "$KIT/AnkiProto/Generated"/*
    "$PROTOC" --plugin="$plugin" --proto_path=proto \
        --swift_opt=Visibility=Public --swift_opt=FileNaming=DropPath \
        --swift_out="$KIT/AnkiProto/Generated" proto/anki/*.proto
}

web() {
    ninja sveltekit qt:aqt:data:web:css qt:aqt:data:web:js
    local data=out/qt/_aqt/data/web web=$OUT/web
    rm -rf "$web"
    mkdir -p "$web"
    cp -R out/sveltekit "$web/sveltekit"
    mkdir -p "$web/css" "$web/js/vendor"
    cp "$data"/css/{webview,reviewer,onboarding}.css "$web/css/"
    cp "$data"/js/{webview,reviewer,onboarding,mathjax}.js "$web/js/"
    cp "$data"/js/vendor/jquery.min.js "$web/js/vendor/"
    cp -R "$data"/js/vendor/mathjax "$web/js/vendor/mathjax"
    # the app's own
    cp -R ios/App/web "$web/ios"
}

lib() {
    local sdk target built
    for sdk in "${sdks[@]}"; do
        case $sdk in
            iphoneos) target=aarch64-apple-ios ;;
            iphonesimulator) target=aarch64-apple-ios-sim ;;
            host) target= ;;
            *) echo "unknown SDK: $sdk" >&2; exit 1 ;;
        esac
        if [ -n "$target" ]; then
            rustup target add "$target"
            cargo build --release -p anki_ios_bridge --features rustls --target "$target"
        else
            # the sync server is for the tests; built along, as both need the same core
            cargo build --release -p anki_ios_bridge -p anki-sync-server --features anki_ios_bridge/rustls
        fi
        built=$CARGO_TARGET_DIR/$target/release/libanki_ios_bridge.a
        mkdir -p "$OUT/lib/$sdk"
        cp "$built" "$OUT/lib/$sdk/"
    done
}

for step in "${steps[@]}"; do
    echo "*** $step"
    $step
done
