#!/bin/bash
# Archive only. The signed export must pass verify-signed.py before distribution.
set -euo pipefail
cd "$(dirname "$0")"
: "${1:?Pass the output .xcarchive path}"
node verify-widget.mjs
version=$(awk '/^MARKETING_VERSION = / {print $3}' Native.xcconfig)
build=$(awk '/^OH_HOST_BUILD = / {print $3}' Native.xcconfig)
test -n "$version" && test -n "$build" || exit 1
xcodebuild -project OtoHariNative.xcodeproj -scheme OtoHariNativeWidgets \
  -configuration Release -destination 'generic/platform=iOS' -archivePath "$1" \
  OH_HOST_IDENTIFIER=app.dnmusic.mobile OH_HOST_NAME=OtoHari DN_WIDGET_HOST_ID=app.dnmusic.mobile archive
python3 verify-signed.py "$1/Products/Applications/OtoHariNativeWidgets.app" --widget \
  --identifier app.dnmusic.mobile --distribution "$version" "$build"
