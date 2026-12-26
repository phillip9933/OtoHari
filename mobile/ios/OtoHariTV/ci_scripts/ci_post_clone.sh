#!/bin/sh
# Use the shared App Store product only for the tvOS Cloud archive.
set -eu
[ "${CI_XCODE_CLOUD:-}" = TRUE ] || exit 0
[ "${CI_XCODEBUILD_ACTION:?}" = archive ] || exit 0
[ "${CI_XCODE_SCHEME:?}" = OtoHariTV ] || exit 0
# Check the linked Cloud product before overriding the preview settings.
product=$(printf '%s' "${CI_PRODUCT_ID:?}" | tr '[:lower:]' '[:upper:]')
if [ "$product" != C88128DC-3C33-47F7-8C18-516F83E97C19 ]; then
    echo "Unexpected OtoHari Cloud product. Check the workflow." >&2
    exit 1
fi

cd "${CI_PRIMARY_REPOSITORY_PATH:?}/mobile/ios/OtoHariTV"
test -f TV.xcconfig
cat >> TV.xcconfig <<'SETTINGS'

OH_TV_IDENTIFIER[config=Release] = app.dnmusic.mobile
DEVELOPMENT_TEAM[config=Release] = YKL5J8V34X
CODE_SIGN_STYLE[config=Release] = Automatic
SETTINGS
