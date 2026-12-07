#!/usr/bin/env bash
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
ndk="$1"
work="$2"
output="$3"
api="${4:-24}"
version=9.1
sha256=1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433

case "$(uname -s)" in
    Linux) host=linux-x86_64 ;;
    Darwin) host=darwin-x86_64 ;;
    *) echo "Build the Android ALAC decoder on Linux or macOS." >&2; exit 1 ;;
esac
toolchain="$ndk/toolchains/llvm/prebuilt/$host/bin"
if [[ ! -x "$toolchain/llvm-ar" ]]; then
    echo "Android NDK 28.2.13676358 is required for the ALAC decoder." >&2
    exit 1
fi

mkdir -p "$work" "$output"
archive="$work/ffmpeg-$version.tar.xz"
verify_archive() {
    if command -v sha256sum >/dev/null; then
        printf '%s  %s\n' "$sha256" "$1" | sha256sum --status -c
    else
        printf '%s  %s\n' "$sha256" "$1" | shasum -a 256 -c -s
    fi
}
if [[ ! -f "$archive" ]] || ! verify_archive "$archive"; then
    tmp="$(mktemp "$work/download.XXXXXXXX")"
    trap 'rm -f "$tmp"' EXIT
    curl --fail --silent --show-error --location --proto '=https' --proto-redir '=https' \
        --retry 2 --max-time 120 "https://ffmpeg.org/releases/ffmpeg-$version.tar.xz" -o "$tmp"
    if ! verify_archive "$tmp"; then
        echo "The FFmpeg archive does not match the pinned SHA-256." >&2
        exit 1
    fi
    mv -f "$tmp" "$archive"
fi

scratch="$(mktemp -d "$work/build.XXXXXXXX")"
trap 'rm -rf "$scratch"' EXIT
tar -xJf "$archive" -C "$scratch"
source="$scratch/ffmpeg-$version"
jobs="$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 2)"
if (( jobs > 8 )); then jobs=8; fi

build_abi() {
    local abi="$1" arch="$2" triple="$3"
    local cc="$toolchain/${triple}${api}-clang"
    local cxx="$toolchain/${triple}${api}-clang++"
    local install="$scratch/install-$abi"
    mkdir -p "$scratch/$abi" "$output/$abi"
    (
        cd "$scratch/$abi"
        "$source/configure" --prefix="$install" --target-os=android --arch="$arch" \
            --enable-cross-compile --cc="$cc" --cxx="$cxx" --ar="$toolchain/llvm-ar" \
            --nm="$toolchain/llvm-nm" --ranlib="$toolchain/llvm-ranlib" --strip="$toolchain/llvm-strip" \
            --enable-pic --enable-shared --disable-static --disable-debug --disable-asm \
            --disable-programs --disable-doc --disable-network --disable-autodetect \
            --disable-avdevice --disable-avfilter --disable-avformat --disable-swscale \
            --disable-everything --enable-decoder=alac
        make -s -j "$jobs" install
    )
    "$cxx" -std=c++11 -shared -fPIC -O2 -static-libstdc++ -Wl,--no-undefined \
        -I"$install/include" "$here/ffmpeg_jni.cc" -L"$install/lib" \
        -lavcodec -lswresample -lavutil -llog -o "$output/$abi/libffmpegJNI.so"
    for library in avcodec avutil swresample; do
        cp -L "$install/lib/lib$library.so" "$output/$abi/"
    done
}

build_abi arm64-v8a aarch64 aarch64-linux-android
build_abi armeabi-v7a arm armv7a-linux-androideabi
build_abi x86_64 x86_64 x86_64-linux-android
build_abi x86 x86 i686-linux-android
