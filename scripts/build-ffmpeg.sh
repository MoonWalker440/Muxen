#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-or-later
# Builds the FFmpeg program the app runs: LGPL, with software decoders for the sound formats many
# phones cannot play (DTS, AC-3, E-AC-3, TrueHD) and libopus for surround Opus.
# Usage: build-ffmpeg.sh <output file> [work folder]. With ANDROID_NDK_ROOT set it builds for
# arm64 Android; without it, for this computer (to try the commands).
set -euo pipefail
out=$(realpath -m "$1")
work=$(realpath -m "${2:-/tmp/ffmpeg-build}")
mkdir -p "$work" && cd "$work"
[ -d opus ] || git clone -q --depth 1 --branch v1.5.2 https://github.com/xiph/opus opus
[ -d ffmpeg ] || git clone -q --depth 1 --branch n9.1 https://github.com/FFmpeg/FFmpeg ffmpeg

cross=()
cmake_cross=()
if [ -n "${ANDROID_NDK_ROOT:-}" ]; then
  bin=$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin
  cross=(--target-os=android --arch=aarch64 --cpu=armv8-a --enable-cross-compile
    --cc="$bin/aarch64-linux-android28-clang" --cxx="$bin/aarch64-linux-android28-clang++"
    --ar="$bin/llvm-ar" --nm="$bin/llvm-nm" --ranlib="$bin/llvm-ranlib" --strip="$bin/llvm-strip"
    --extra-cflags="-O2 -fPIE" --extra-ldflags="-pie -Wl,-z,max-page-size=16384")
  cmake_cross=(-DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_ROOT/build/cmake/android.toolchain.cmake"
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28)
fi

cmake -S opus -B opus-build "${cmake_cross[@]}" -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX="$work/deps" -DCMAKE_INSTALL_LIBDIR=lib -DBUILD_SHARED_LIBS=OFF >/dev/null
cmake --build opus-build -j"$(nproc)" >/dev/null
cmake --install opus-build >/dev/null

cd ffmpeg
PKG_CONFIG_LIBDIR="$work/deps/lib/pkgconfig" ./configure "${cross[@]}" \
  --pkg-config=pkg-config --pkg-config-flags=--static --extra-libs=-lm \
  --disable-shared --enable-static --disable-ffplay --disable-ffprobe --disable-doc --disable-debug \
  --disable-network --disable-autodetect --disable-everything --disable-gpl --disable-nonfree \
  --disable-avdevice --disable-iconv --enable-libopus \
  --enable-protocol=file,pipe \
  --enable-demuxer=mov,matroska,mpegts,avi,flv,ogg,mp3,wav,aac,flac,h264,hevc,mpegvideo,mpegps,srt,ass,webvtt,microdvd,subviewer,subviewer1,vplayer,sami,realtext,stl,ac3,eac3,dts,dtshd,truehd,mlp \
  --enable-muxer=mp4,mov,matroska,matroska_audio,webm,mpegts,avi,flv,ogg,opus,ipod,adts,srt,ass,webvtt,null,flac,wav \
  --enable-parser=aac,aac_latm,ac3,av1,dca,flac,h263,h264,hevc,mjpeg,mpeg4video,mpegaudio,mpegvideo,mlp,opus,vorbis,vp8,vp9 \
  --enable-bsf=aac_adtstoasc,h264_mp4toannexb,hevc_mp4toannexb,extract_extradata,hevc_metadata,h264_metadata,vp9_superframe,vp9_superframe_split,vp9_metadata,av1_frame_merge,av1_frame_split,av1_metadata,setts,mov2textsub,text2movsub \
  --enable-decoder=srt,ass,webvtt,mov_text,dca,ac3,eac3,truehd,mlp,aac,mp3,mp2,flac,vorbis,opus,alac,pcm_s16le,pcm_s24le,pcm_s32le,pcm_f32le \
  --enable-encoder=mov_text,srt,ass,webvtt,flac,pcm_s16le,libopus \
  --enable-filter=aresample,aformat,anull,atrim,channelmap \
  >/dev/null || { tail -30 ffbuild/config.log; exit 1; }
make -j"$(nproc)" ffmpeg >/dev/null
mkdir -p "$(dirname "$out")"
cp ffmpeg "$out"
