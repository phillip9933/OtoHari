#!/bin/bash
# Archive only. The signed export must pass verify-signed.py before distribution.
set -euo pipefail
cd "$(dirname "$0")"
: "${1:?Pass the output .xcarchive path}"
node verify-widget.mjs
version=$(awk '/^MARKETING_VERSION = / {print $3}' Native.xcconfig)
build=$(awk '/^OH_HOST_BUILD = / {print $3}' Native.xcconfig)
test -n "$version" && test -n "$build" || exit 1
# Private build machines never receive signing keys. Require an explicit
# unsigned archive request and verify the final export on the signing host.
options=(COMPILER_INDEX_STORE_ENABLE=NO)
case "${2:-}" in
  --unsigned) options+=(CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO SWIFT_COMPILATION_MODE=incremental) ;;
  "") ;;
  *) echo "Usage: $0 output.xcarchive [--unsigned]" >&2; exit 2 ;;
esac
xcodebuild -project OtoHariNative.xcodeproj -scheme OtoHariNativeWidgets \
  -configuration Release -destination 'generic/platform=iOS' -archivePath "$1" \
  OH_HOST_IDENTIFIER=app.dnmusic.mobile OH_HOST_NAME=OtoHari DN_WIDGET_HOST_ID=app.dnmusic.mobile "${options[@]}" archive
if [[ "${2:-}" == --unsigned ]]; then
  app="$1/Products/Applications/OtoHariNativeWidgets.app"
  test -x "$app/OtoHariNativeWidgets" && test ! -f "$app/embedded.mobileprovision" || exit 1
  for name in ShareSong NowPlayingWidget; do
    test -x "$app/PlugIns/$name.appex/$name"
    test -f "$app/PlugIns/$name.appex/PrivacyInfo.xcprivacy"
  done
  echo "Unsigned archive only. Sign locally and run verify-signed.py before upload."
  exit 0
fi
python3 verify-signed.py "$1/Products/Applications/OtoHariNativeWidgets.app" --widget \
  --identifier app.dnmusic.mobile --distribution "$version" "$build"
