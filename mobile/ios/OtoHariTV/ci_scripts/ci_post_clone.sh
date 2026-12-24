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

# Isolated simulator run only. The QA archive must never be distributed.
if [ "${CI_BRANCH:-}" = build/otohari-2.0.0-rc ]; then
    bash ci_scripts/capture-store.sh
    python3 - <<'PY'
from pathlib import Path
import os, zipfile
shots = Path(os.environ["TMPDIR"]) / "StoreReview"
with zipfile.ZipFile("SimulatorReview.zip", "w") as out:
    for f in sorted(shots.glob("*-Store-*.png")):
        out.write(f, f.name)
project = Path("OtoHariTV.xcodeproj/project.pbxproj")
s = project.read_text()
old, new = "DD" + "0"*21 + "1", "DD" + "0"*21 + "2"
ref, build = "DD" + "0"*21 + "B", "DD" + "0"*21 + "C"
assert s.count(old) == 3 and s.count(ref) == 2 and new not in s and build not in s
lines = []
for line in s.splitlines():
    if old in line and "PBXFileReference" in line:
        lines.append(line.replace(old, new).replace("PrivacyInfo.xcprivacy", "SimulatorReview.zip").replace("text.xml", "archive.zip"))
    elif ref in line and "PBXBuildFile" in line:
        lines.append(line.replace(ref, build).replace(old, new))
    else:
        line = line.replace(old + ",", old + ", " + new + ",").replace(ref + ",", ref + ", " + build + ",")
    lines.append(line)
project.write_text("\n".join(lines) + "\n")
PY
fi
