"""Compare APK contents before and after alignment and signing."""

import hashlib
import re
import sys
import zipfile


SIGNATURE = re.compile(r"META-INF/(?:MANIFEST\.MF|[A-Z0-9_-]+\.(?:SF|RSA|DSA|EC))")


def payload(path):
    files = {}
    seen = set()
    decoded = 0
    with zipfile.ZipFile(path) as apk:
        for entry in apk.infolist():
            if entry.filename in seen:
                raise ValueError("APK has duplicate entries.")
            seen.add(entry.filename)
            if entry.is_dir() or SIGNATURE.fullmatch(entry.filename):
                continue
            decoded += entry.file_size
            if decoded > 1024 * 1024 * 1024:
                raise ValueError("APK exceeds the decoded size limit.")
            with apk.open(entry) as contents:
                files[entry.filename] = hashlib.file_digest(contents, "sha256").digest()
    return files


if __name__ == "__main__":
    if payload(sys.argv[1]) != payload(sys.argv[2]):
        sys.exit("The signed APK contains different files from the approved CI candidate.")
