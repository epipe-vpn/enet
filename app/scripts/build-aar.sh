#!/usr/bin/env bash
# Builds the Go probe core (xray-core) into app/app/libs/probe.aar.
set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)}"

if [[ -z "${NDK:-}" || ! -d "$NDK" ]]; then
  echo "Android NDK not found under $SDK/ndk" >&2
  exit 1
fi

export ANDROID_HOME="$SDK"
export ANDROID_NDK_HOME="$NDK"
export PATH="$PATH:$(go env GOPATH)/bin"

# xray pulls in anet, which relies on go:linkname; Go 1.23+ rejects it unless
# explicitly allowed.
export GOFLAGS="${GOFLAGS:-} -ldflags=-checklinkname=0"

if ! command -v gomobile >/dev/null 2>&1; then
  echo "gomobile not found in PATH ($(go env GOPATH)/bin)" >&2
  exit 1
fi

gomobile init

mkdir -p "$APP_DIR/app/libs"
cd "$APP_DIR/go"

gomobile bind \
  -target=android/arm64,android/amd64 \
  -androidapi 26 \
  -javapkg=net.enet.probe.gen \
  -o "$APP_DIR/app/libs/probe.aar" \
  ./bridge

echo "Built $APP_DIR/app/libs/probe.aar"
