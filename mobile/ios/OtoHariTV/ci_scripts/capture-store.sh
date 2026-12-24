#!/bin/bash
# QA only. Run the simulator fixture against an isolated loopback server.
# Keep screenshots outside Products and do not modify the archived .app.
set -eu
[[ "${CI_BRANCH:-}" = build/otohari-2.0.0-rc && "${CI_XCODEBUILD_ACTION:-}" = archive && "${CI_XCODE_SCHEME:-}" = OtoHariTV ]] || exit 0
cd "$CI_PRIMARY_REPOSITORY_PATH/mobile/ios"
dest="$TMPDIR/StoreReview"
mkdir -p "$dest"
for target in tvOS iPhone iPad; do
    platform=iOS
    scheme=OtoHariNative
    if [[ "$target" = tvOS ]]; then platform=tvOS;scheme=OtoHariTV;fi
    echo "Checking $target"
    export OH_SCREEN_TARGET="$target"
    results="$TMPDIR/$target.xcresult"
    if python3 ../scripts/simulator-listening.py --timeout 720 "$platform" xcodebuild \
      -project "$scheme/$scheme.xcodeproj" -scheme "$scheme" -configuration Debug \
      -destination "platform=$platform Simulator,id=FIXTURE_UDID,arch=$(uname -m)" \
      -derivedDataPath "$TMPDIR/oh-sim-$platform" -resultBundlePath "$results" \
      'OTHER_SWIFT_FLAGS=$(inherited) -DOTOHARI_LOOPBACK_TEST' \
      -parallel-testing-enabled NO OH_HOST_NAME=OtoHari ONLY_ACTIVE_ARCH=YES ARCHS="$(uname -m)" \
      COMPILER_INDEX_STORE_ENABLE=NO CODE_SIGNING_ALLOWED=YES CODE_SIGN_IDENTITY="-" \
      -only-testing:ListeningJourneys/ListeningJourney/testStoreScreens -quiet test;then
      echo "Simulator journey passed for $target"
    else
      echo "Simulator journey needs review for $target"
    fi
    if [[ -d "$results" ]];then
      folder="$TMPDIR/attachments-$target"
      xcrun xcresulttool export attachments --path "$results" --output-path "$folder" || continue
      python3 - "$folder" "$dest" "$target" <<'PY' || continue
import json,pathlib,sys,shutil
src,dst=map(pathlib.Path,sys.argv[1:3])
for suite in json.loads((src/'manifest.json').read_text()):
    for a in suite['attachments']:
        name=a.get('suggestedHumanReadableName','')
        if "Store-" not in name:continue
        f=src/pathlib.Path(a['exportedFileName']).name
        if f.read_bytes()[:4]!=b'\x89PNG':continue
        shutil.copyfile(f,dst/(sys.argv[3]+'-'+pathlib.Path(name).stem+'.png'))
        print('Captured',name)
PY
    fi
done
