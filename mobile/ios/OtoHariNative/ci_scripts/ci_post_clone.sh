#!/bin/sh
# Only the Cloud archive of the widget host uses the App Store identity.
# All three signed targets share Widget.xcconfig. SwiftPM bundles do not.
set -eu
[ "${CI_XCODE_CLOUD:-}" = TRUE ] || exit 0
[ "${CI_XCODEBUILD_ACTION:?}" = archive ] || exit 0
[ "${CI_XCODE_SCHEME:?}" = OtoHariNativeWidgets ] || exit 0
# Check the linked Cloud product before overriding the preview settings.
product=$(printf '%s' "${CI_PRODUCT_ID:?}" | tr '[:lower:]' '[:upper:]')
if [ "$product" != C88128DC-3C33-47F7-8C18-516F83E97C19 ]; then
    echo "Unexpected OtoHari Cloud product. Check the workflow." >&2
    exit 1
fi

cd "${CI_PRIMARY_REPOSITORY_PATH:?}/mobile/ios/OtoHariNative"
test -f Widget.xcconfig
cat >> Widget.xcconfig <<'SETTINGS'

OH_HOST_IDENTIFIER[config=Release] = app.dnmusic.mobile
DN_WIDGET_HOST_ID[config=Release] = app.dnmusic.mobile
OH_HOST_NAME[config=Release] = OtoHari
DEVELOPMENT_TEAM[config=Release] = YKL5J8V34X
CODE_SIGN_STYLE[config=Release] = Automatic
SETTINGS

# Test the package from this checkout before archiving the release candidate.
swift test --package-path ../OtoHariCore --scratch-path "${TMPDIR:-/tmp}/oh-core-tests" --jobs 4
