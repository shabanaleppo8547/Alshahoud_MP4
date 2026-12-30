#!/usr/bin/env bash
#
# Builds ffmpeg (with x264, x265, the AV1 decoder dav1d and, on 64-bit targets,
# the AV1 encoder SVT-AV1 linked in) from source as a standalone PIE executable
# for each Android ABI, saved as native/out/<abi>/libffmpeg.so so it can ship in
# jniLibs and be exec'd from nativeLibraryDir.
#
#   native/build-ffmpeg.sh                     all three Android ABIs
#   native/build-ffmpeg.sh arm64-v8a           only the ABIs named
#   native/build-ffmpeg.sh host                same configuration for this Linux
#                                              machine -> $NATIVE_WORK/host/ffmpeg
#
# Environment:
#   NATIVE_WORK       download/build directory     (default native/.work)
#   NATIVE_OUT        where <abi>/libffmpeg.so go  (default native/out)
#   ANDROID_NDK_HOME  NDK to use; r28c is downloaded when unset. GitHub runners
#                     preset it to another version: unset it there for r28c
#   JOBS              parallel jobs                (default nproc)
#   STATIC_TEST=1     also link the same objects against static bionic, giving
#                     $NATIVE_WORK/test/<abi>/ffmpeg-static, which runs on Linux
#                     (x86_64 directly, ARM under qemu-user) without a device
#
# The resulting binaries are GPL-2.0-or-later (libx264, libx265).

set -euo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
NATIVE_WORK=${NATIVE_WORK:-$HERE/.work}
NATIVE_OUT=${NATIVE_OUT:-$HERE/out}
JOBS=${JOBS:-$(nproc)}
STATIC_TEST=${STATIC_TEST:-0}
API=29

NDK_VERSION=r28c
NDK_URL=https://dl.google.com/android/repository/android-ndk-r28c-linux.zip
NDK_SHA256=dfb20d396df28ca02a8c708314b814a4d961dc9074f9a161932746f815aa552f

UBUNTU=http://archive.ubuntu.com/ubuntu/pool/universe
UBUNTU_MAIN=http://archive.ubuntu.com/ubuntu/pool/main
FFMPEG_URL=$UBUNTU/f/ffmpeg/ffmpeg_8.1.2.orig.tar.xz
FFMPEG_SHA256=464beb5e7bf0c311e68b45ae2f04e9cc2af88851abb4082231742a74d97b524c
X264_URL=$UBUNTU/x/x264/x264_0.164.3108+git31e19f9.orig.tar.gz
X264_SHA256=41606cb8e788a7f8c4514290646d4ba5c7bc68d9e1ccd1a73f446a90546913eb
X265_URL=https://bitbucket.org/multicoreware/x265_git/get/4.1.tar.gz
X265_SHA256=7d23cdcdbd510728202c0dfbf7c51eda26a395de2096c504c2b10d6035711102
DAV1D_VERSION=1.5.3 # the version in Ubuntu 26.04 LTS, so the URL stays valid
DAV1D_URL=$UBUNTU_MAIN/d/dav1d/dav1d_$DAV1D_VERSION.orig.tar.xz
DAV1D_SHA256=732010aa5ef461fa93355ed2c6c5fedb48ddc4b74e697eaabe8907eaeb943011
# The newest version, from Ubuntu's development series: the pool drops it once a
# newer one replaces it there, and this has to be updated then.
SVTAV1_VERSION=4.3.0
SVTAV1_URL=$UBUNTU/s/svt-av1/svt-av1_$SVTAV1_VERSION+dfsg.orig.tar.xz
SVTAV1_SHA256=6169e88df356c6c0ffaa913787a90fda49dff607f17048ea9d83a4094590efa8

log() { printf '\n==> %s\n' "$*"; }
die() { printf 'error: %s\n' "$*" >&2; exit 1; }

mkdir -p "$NATIVE_WORK" "$NATIVE_OUT"
NATIVE_WORK=$(cd "$NATIVE_WORK" && pwd)
NATIVE_OUT=$(cd "$NATIVE_OUT" && pwd)
DL=$NATIVE_WORK/dl

# Keep version scripts from picking up the commit of a repository around us, and
# the host's compiler settings and pkg-config packages from leaking in.
export GIT_CEILING_DIRECTORIES=$NATIVE_WORK
export LC_ALL=C TZ=UTC SOURCE_DATE_EPOCH=0
unset CC CXX CPP AS AR LD NM RANLIB STRIP CFLAGS CXXFLAGS CPPFLAGS LDFLAGS PKG_CONFIG_PATH

# ---------------------------------------------------------------- tools, sources

ensure_tools() {
    local missing=() pair
    for pair in nasm:nasm cmake:cmake make:make pkg-config:pkg-config curl:curl \
                unzip:unzip xz:xz-utils readelf:binutils python3:python3 \
                meson:meson ninja:ninja-build "$@"; do
        command -v "${pair%%:*}" >/dev/null || missing+=("${pair##*:}")
    done
    ((${#missing[@]})) || return 0
    log "Installing ${missing[*]}"
    local sudo=()
    ((EUID == 0)) || sudo=(sudo)
    "${sudo[@]}" apt-get update
    "${sudo[@]}" apt-get install -y --no-install-recommends "${missing[@]}"
}

# fetch URL SHA256 FILE: download unless a verified copy is already there
fetch() {
    local url=$1 sha=$2 file=$DL/$3
    mkdir -p "$DL"
    if [[ ! -f $file ]] || ! sha256sum -c --quiet --status <<<"$sha  $file"; then
        log "Downloading $url"
        curl -fL --retry 4 --retry-delay 3 --silent --show-error -o "$file.part" "$url"
        sha256sum -c --quiet <<<"$sha  $file.part" || die "SHA-256 mismatch for $url"
        mv "$file.part" "$file"
    fi
}

# unpack FILE DIR: fresh copy of a source tree
unpack() {
    rm -rf "$2"
    mkdir -p "$2"
    tar xf "$DL/$1" -C "$2" --strip-components=1 --no-same-owner
}

# replace FILE OLD NEW: literal one-line edit that fails if OLD is not there
# exactly once, so a version bump cannot silently drop a patch
replace() {
    [[ $(grep -cF -- "$2" "$1") == 1 ]] || die "patch context not found once in $1: $2"
    local esc_old esc_new
    esc_old=$(sed 's/[][\.*^$|]/\\&/g' <<<"$2")
    esc_new=$(sed 's/[\&|]/\\&/g' <<<"$3")
    sed -i "s|$esc_old|$esc_new|" "$1"
}

ensure_ndk() {
    if [[ -z ${ANDROID_NDK_HOME:-} ]]; then
        ANDROID_NDK_HOME=$NATIVE_WORK/ndk/android-ndk-$NDK_VERSION
        if [[ ! -f $ANDROID_NDK_HOME/.unpacked ]]; then
            fetch "$NDK_URL" "$NDK_SHA256" "${NDK_URL##*/}"
            log "Unpacking NDK $NDK_VERSION"
            rm -rf "$NATIVE_WORK/ndk"
            mkdir -p "$NATIVE_WORK/ndk"
            unzip -q "$DL/${NDK_URL##*/}" -d "$NATIVE_WORK/ndk"
            touch "$ANDROID_NDK_HOME/.unpacked"
        fi
    fi
    NDK_BIN=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin
    [[ -x $NDK_BIN/clang ]] || die "no usable NDK at $ANDROID_NDK_HOME"
    log "NDK: $ANDROID_NDK_HOME ($(sed -n 's/^Pkg.Revision *= *//p' "$ANDROID_NDK_HOME/source.properties"))"
}

# ------------------------------------------------------------------------- x264

build_x264() {
    log "[$TARGET] x264"
    local src=$BUILD/x264 args=()
    unpack x264.tar.gz "$src"
    [[ $TARGET == host ]] || args+=(--host="$TRIPLE")
    (
        cd "$src"
        export CC=$T_CC AR=$T_AR RANLIB=$T_RANLIB STRIP=true # the result is stripped instead
        [[ $TARGET == host || $TARGET == x86_64 ]] || export AS=$T_CC
        ./configure --prefix="$PREFIX" "${args[@]}" \
            --enable-static --enable-pic --disable-cli --disable-opencl \
            --bit-depth=all --chroma-format=all \
            --extra-cflags="$T_CFLAGS -ffile-prefix-map=$BUILD=."
        make -j"$JOBS"
        make install
    )
    grep -q '^#define HAVE_THREAD 1' "$src/config.h" || die "x264 built without threads"
    if ! grep -qE '^#define HAVE_(MMX|NEON|AARCH64) 1' "$src/config.h"; then
        die "x264 built without assembly"
    fi
}

# ------------------------------------------------------------------------- x265

patch_x265() {
    local src=$1
    # The 4.1 tag's version file still says "4.0 + 1 commit"; label it correctly.
    grep -q '^set(X265_BUILD 215)' "$src/source/CMakeLists.txt" || die "not x265 4.1"
    sed -i -e 's/^releasetagdistance: .*/releasetagdistance: 0/' \
           -e 's/^releasetag: .*/releasetag: 4.1/' "$src/x265Version.txt"

    # 32-bit ARM: the cross build assumes soft-float ARMv6, and its assembly loads
    # absolute addresses, i.e. text relocations, which Android refuses to load.
    replace "$src/source/CMakeLists.txt" \
        'set(ARM_ARGS -march=armv6 -mfloat-abi=soft -mfpu=vfp -marm -fPIC)' \
        'set(ARM_ARGS -march=armv7-a -mfloat-abi=softfp -mfpu=neon -marm -fPIC -DHAVE_NEON=1)'
    python3 -I - "$src/source/common/arm/asm.S" "$src/source/common/arm/asm-primitives.cpp" <<'PY'
import re
import sys

path = sys.argv[1]
text = open(path).read()
start = text.index(".macro movrel rd, val")
end = text.index(".endm", start)
text = text[:start] + r""".macro movrel rd, val
        ldr             \rd, .Lmovrel_off\@
        b               .Lmovrel_add\@
.Lmovrel_off\@:
        .word           \val - (.Lmovrel_add\@ + 8)
.Lmovrel_add\@:
        add             \rd, \rd, pc
""" + text[end:]
open(path, "w").write(text)

# Many of the ARM functions overwrite d8-d15, which the calling convention says
# they must preserve. The compiler keeps rate-distortion values there, so the
# encoder silently made worse decisions (11-15% more bits, at lower quality).
# Call each one through a wrapper that saves and restores those registers.
path = sys.argv[2]
text = open(path).read()
text, count = re.subn(r"= *(PFX\(\w+\));", r"= KEEP_D8_D15(\1);", text)
if count < 800 or len(re.findall(r"PFX\(", text)) != count:
    sys.exit("x265 ARM primitive table is not as expected")
marker = "void setupAssemblyPrimitives("
if text.count(marker) != 1:
    sys.exit("x265 ARM primitive table is not as expected")
text = text.replace(marker, """template<class F, F f> struct KeepD8D15;
template<class R, class... A, R (*f)(A...)>
struct KeepD8D15<R (*)(A...), f>
{
    struct Guard
    {
        inline __attribute__((always_inline)) ~Guard()
        {
            __asm__ __volatile__("" : : : "d8", "d9", "d10", "d11", "d12", "d13", "d14", "d15");
        }
    };
    static R call(A... args) { Guard guard; return f(args...); }
};
#define KEEP_D8_D15(fn) KeepD8D15<__typeof__(&fn), &fn>::call

""" + marker)
open(path, "w").write(text)
PY
}

# cmake_x265 DIR [options...]
cmake_x265() {
    local dir=$1
    shift
    cmake -S "$BUILD/x265/source" -B "$BUILD/x265/$dir" -G "Unix Makefiles" \
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" \
        -DENABLE_SHARED=OFF -DENABLE_CLI=OFF -DENABLE_LIBNUMA=OFF -DENABLE_PIC=ON \
        -DCMAKE_C_FLAGS="$T_CFLAGS -ffile-prefix-map=$BUILD=." \
        -DCMAKE_CXX_FLAGS="$T_CFLAGS -ffile-prefix-map=$BUILD=." \
        "${T_CMAKE[@]}" "$@"
    make -C "$BUILD/x265/$dir" -j"$JOBS" x265-static
}

build_x265() {
    log "[$TARGET] x265"
    unpack x265.tar.gz "$BUILD/x265"
    patch_x265 "$BUILD/x265"
    if [[ $TARGET == armeabi-v7a ]]; then
        # x265 supports high bit depth on 64-bit targets only.
        cmake_x265 8bit -DENABLE_ASSEMBLY=ON
        cp "$BUILD/x265/8bit/libx265.a" "$PREFIX/lib/libx265.a"
    else
        cmake_x265 10bit -DENABLE_ASSEMBLY=ON -DHIGH_BIT_DEPTH=ON -DEXPORT_C_API=OFF
        cmake_x265 8bit -DENABLE_ASSEMBLY=ON -DEXTRA_LIB=x265_main10 -DLINKED_10BIT=ON
        rm -f "$PREFIX/lib/libx265.a"
        "$T_AR" -M <<MRI
CREATE $PREFIX/lib/libx265.a
ADDLIB $BUILD/x265/8bit/libx265.a
ADDLIB $BUILD/x265/10bit/libx265.a
SAVE
END
MRI
        "$T_RANLIB" "$PREFIX/lib/libx265.a"
    fi
    grep -q '^ENABLE_ASSEMBLY:BOOL=ON' "$BUILD/x265/8bit/CMakeCache.txt" ||
        die "x265 built without assembly"

    cp "$BUILD/x265/source/x265.h" "$BUILD/x265/8bit/x265_config.h" "$PREFIX/include/"
    mkdir -p "$PREFIX/lib/pkgconfig"
    cat >"$PREFIX/lib/pkgconfig/x265.pc" <<PC
prefix=$PREFIX
Name: x265
Description: H.265/HEVC video encoder
Version: 4.1
Libs: -L\${prefix}/lib -lx265 $T_CXXLIBS
Cflags: -I\${prefix}/include
PC
}

# ------------------------------------------------------------------------ dav1d

# FFmpeg's own AV1 decoder only works with hardware acceleration.
build_dav1d() {
    log "[$TARGET] dav1d"
    local src=$BUILD/dav1d args=() flag cflags=
    unpack dav1d.tar.xz "$src"
    for flag in $T_CFLAGS "-ffile-prefix-map=$BUILD=."; do
        cflags+="${cflags:+, }'$flag'"
    done
    cat >"$BUILD/dav1d.ini" <<INI
[binaries]
c = '$T_CC'
ar = '$T_AR'
strip = 'true'
[built-in options]
c_args = [$cflags]
INI
    if [[ $TARGET == host ]]; then
        args=(--native-file "$BUILD/dav1d.ini")
    else
        local family=${TRIPLE%%-*}
        cat >>"$BUILD/dav1d.ini" <<INI
[host_machine]
system = 'android'
cpu_family = '$family'
cpu = '${family/%arm/armv7a}'
endian = 'little'
INI
        args=(--cross-file "$BUILD/dav1d.ini")
    fi
    meson setup "$src/build" "$src" "${args[@]}" \
        --prefix="$PREFIX" --libdir=lib --buildtype=release --default-library=static \
        --wrap-mode=nodownload -Db_staticpic=true -Denable_asm=true \
        -Denable_tools=false -Denable_examples=false -Denable_tests=false
    ninja -C "$src/build" -j"$JOBS" install
    grep -qE '^#define HAVE_ASM 1' "$src/build/config.h" || die "dav1d built without assembly"
}

# ---------------------------------------------------------------------- svt-av1

# 64-bit targets only: SVT-AV1 does not support 32-bit ones.
build_svtav1() {
    log "[$TARGET] SVT-AV1"
    local src=$BUILD/svt-av1 simd=HAVE_ARM_PLATFORM
    [[ $TARGET == arm64-v8a ]] || simd=HAVE_X86_PLATFORM
    unpack svt-av1.tar.xz "$src"
    # LTO would put compiler bitcode instead of machine code into the library.
    cmake -S "$src" -B "$src/build" -G "Unix Makefiles" \
        -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$PREFIX" \
        -DCMAKE_INSTALL_LIBDIR=lib -DCMAKE_OUTPUT_DIRECTORY="$src/build/out" \
        -DBUILD_SHARED_LIBS=OFF -DBUILD_APPS=OFF -DBUILD_TESTING=OFF \
        -DSVT_AV1_LTO=OFF -DEXCLUDE_HASH=ON -DCOMPILE_C_ONLY=OFF \
        -DCMAKE_C_FLAGS="$T_CFLAGS -ffile-prefix-map=$BUILD=." \
        -DCMAKE_CXX_FLAGS="$T_CFLAGS -ffile-prefix-map=$BUILD=." \
        "${T_CMAKE[@]}"
    make -C "$src/build" -j"$JOBS" install
    grep -q "^$simd:INTERNAL=1" "$src/build/CMakeCache.txt" ||
        die "SVT-AV1 built without assembly"
}

# ----------------------------------------------------------------------- ffmpeg

# Everything that decides which features exist, shared by all targets and the
# host build. All native decoders, demuxers, parsers, bitstream filters and
# filters stay in; encoders, muxers, protocols and devices are allowlists.
FFMPEG_FEATURES=(
    --enable-gpl --enable-libx264 --enable-libx265 --enable-libdav1d
    --disable-autodetect --enable-zlib
    --disable-network --disable-ffplay --disable-ffprobe --disable-doc --disable-debug
    --disable-encoders
    --enable-encoder=libx264,libx265,aac,rawvideo,pcm_s16le,png,mjpeg,wrapped_avframe
    --disable-muxers
    --enable-muxer=mp4,mov,ipod,matroska,mpegts,rawvideo,image2,image2pipe,null,adts,framehash,framemd5
    --disable-protocols --enable-protocol=file,pipe,fd,concat,data
    --disable-devices --enable-indev=lavfi
    --enable-static --disable-shared --enable-pic
)

build_ffmpeg() {
    log "[$TARGET] ffmpeg"
    unpack ffmpeg.tar.xz "$BUILD/ffmpeg"
    (
        cd "$BUILD/ffmpeg"
        export PKG_CONFIG_LIBDIR=$PREFIX/lib/pkgconfig
        # Paths come in through pkg-config and PATH, not through options: the
        # configure line is embedded in the binary.
        [[ $TARGET == armeabi-v7a ]] ||
            T_FFMPEG+=(--enable-libsvtav1 --enable-encoder=libsvtav1)
        ./configure --prefix=/usr "${FFMPEG_FEATURES[@]}" "${T_FFMPEG[@]}" ||
            { tail -n 40 ffbuild/config.log; exit 1; }
        make -j"$JOBS" ffmpeg
    )
}

# ---------------------------------------------------------------------- targets

setup_target() {
    TARGET=$1
    BUILD=$NATIVE_WORK/build/$TARGET
    PREFIX=$BUILD/prefix
    rm -rf "$BUILD"
    mkdir -p "$PREFIX/lib" "$PREFIX/include"
}

build_android() {
    setup_target "$1"
    local march=() cc_triple arch
    T_CFLAGS=
    case $TARGET in
        arm64-v8a)   TRIPLE=aarch64-linux-android arch=aarch64 cc_triple=$TRIPLE ;;
        x86_64)      TRIPLE=x86_64-linux-android  arch=x86_64  cc_triple=$TRIPLE ;;
        armeabi-v7a) TRIPLE=arm-linux-androideabi arch=armv7l cc_triple=armv7a-linux-androideabi
                     march=(--cpu=armv7-a)
                     T_CFLAGS="-march=armv7-a -mfloat-abi=softfp -mfpu=neon" ;;
        *) die "unknown target $TARGET (arm64-v8a, armeabi-v7a, x86_64, host)" ;;
    esac
    export PATH=$NDK_BIN:$ORIG_PATH
    T_CC=$cc_triple$API-clang T_CXX=$cc_triple$API-clang++
    T_AR=llvm-ar T_RANLIB=llvm-ranlib
    T_CXXLIBS="-lc++_static -lc++abi -lm"

    # CMAKE_SYSTEM_NAME is Linux on purpose. x265 only knows run-time CPU
    # detection for Linux; as "Android" it would be compiled for a fixed feature
    # set. It also runs the compiler by name for .S files, so the target has to be
    # part of that name, which the NDK's own toolchain file does not do.
    T_CMAKE=(
        -DCMAKE_SYSTEM_NAME=Linux -DCMAKE_SYSTEM_PROCESSOR=$arch
        -DCMAKE_C_COMPILER="$NDK_BIN/$T_CC" -DCMAKE_CXX_COMPILER="$NDK_BIN/$T_CXX"
        -DCMAKE_AR="$NDK_BIN/llvm-ar" -DCMAKE_RANLIB="$NDK_BIN/llvm-ranlib"
        -DCMAKE_FIND_ROOT_PATH_MODE_LIBRARY=ONLY -DCMAKE_FIND_ROOT_PATH_MODE_INCLUDE=ONLY
        -DCMAKE_FIND_ROOT_PATH="$PREFIX"
    )
    case $TARGET in
        # NEON, DotProd and I8MM paths are compiled in and picked at run time.
        # SVE/SVE2 are left out: at phones' 128-bit vectors they add little, and
        # they could only be exercised on a few devices.
        arm64-v8a)   T_CMAKE+=(-DENABLE_SVE=OFF -DENABLE_SVE2=OFF) ;;
        armeabi-v7a) T_CMAKE+=(-DCROSS_COMPILE_ARM=1 -DENABLE_NEON=ON) ;;
    esac

    T_FFMPEG=(
        --enable-cross-compile --target-os=android --arch="${arch/armv7l/arm}" "${march[@]}"
        --cc="$T_CC" --cxx="$T_CXX" --ar=llvm-ar --nm=llvm-nm --ranlib=llvm-ranlib
        --strip=llvm-strip --pkg-config=pkg-config --pkg-config-flags=--static
        --extra-ldflags="-Wl,-z,max-page-size=16384 -Wl,-z,text -Wl,--gc-sections"
    )

    build_x264
    build_x265
    build_dav1d
    [[ $TARGET == armeabi-v7a ]] || build_svtav1
    build_ffmpeg

    local out=$NATIVE_OUT/$TARGET/libffmpeg.so
    mkdir -p "${out%/*}"
    llvm-strip --strip-all -o "$out" "$BUILD/ffmpeg/ffmpeg_g"
    chmod 755 "$out"
    check_android "$out"

    log "[$TARGET] process launcher (libspawn.so)"
    "$T_CC" -shared -fPIC -O2 -Wall -Werror -Wl,-z,max-page-size=16384 \
        -o "$NATIVE_OUT/$TARGET/libspawn.so" "$HERE/jni/spawn.c"
    llvm-strip --strip-unneeded "$NATIVE_OUT/$TARGET/libspawn.so"

    if [[ $STATIC_TEST == 1 ]]; then
        log "[$TARGET] static test binary"
        local test=$NATIVE_WORK/test/$TARGET/ffmpeg-static
        mkdir -p "${test%/*}"
        (
            cd "$BUILD/ffmpeg"
            rm -f ffmpeg_g
            # A static executable has no dlopen (x265 looks for a 12-bit libx265.so
            # with it), and the NDK no static libandroid and libmediandk, which are
            # on the link line but unused.
            echo 'void *dlopen(const char *f, int m) { return 0; }
                  void *dlsym(void *h, const char *s) { return 0; }
                  int dlclose(void *h) { return 0; }
                  char *dlerror(void) { return 0; }' |
                "$T_CC" -x c -c -o "${test%/*}/dlstub.o" -
            for lib in android mediandk; do
                printf '!<arch>\n' >"${test%/*}/lib$lib.a"
            done
            make ffmpeg_g LDEXEFLAGS="-static -L${test%/*} ${test%/*}/dlstub.o"
            llvm-strip --strip-all -o "$test" ffmpeg_g
        )
    fi
}

check_android() {
    local file=$1 headers dynamic aligns lib
    log "[$TARGET] checking ${file#"$NATIVE_OUT"/}"
    headers=$(readelf -hlW "$file")
    dynamic=$(readelf -dW "$file")
    grep -q 'Type: *DYN' <<<"$headers" || die "not position independent"
    grep -q '/system/bin/linker' <<<"$headers" || die "no program interpreter: not an executable"
    aligns=$(awk '$1 == "LOAD" { print $NF }' <<<"$headers" | sort -u)
    [[ $aligns == 0x4000 ]] || die "LOAD segments not aligned to 16 KB: $aligns"
    ! grep -q TEXTREL <<<"$dynamic" || die "has text relocations"
    while read -r lib; do
        case $lib in
            libc.so | libm.so | libdl.so | libz.so) ;;
            *) die "unexpected shared dependency $lib" ;;
        esac
    done < <(sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' <<<"$dynamic")
    ! readelf -SW "$file" | grep -qE ' \.(symtab|debug_)' || die "not stripped"
    echo "ok: PIE, 16 KB aligned, no text relocations, stripped, needs" \
         "$(sed -n 's/.*(NEEDED).*\[\(.*\)\]/\1/p' <<<"$dynamic" | xargs)"
}

build_host() {
    setup_target host
    export PATH=$ORIG_PATH
    TRIPLE= T_CFLAGS=
    T_CC=gcc T_CXX=g++ T_AR=ar T_RANLIB=ranlib
    T_CXXLIBS="-lstdc++ -lm -lpthread"
    T_CMAKE=(-DCMAKE_C_COMPILER=gcc -DCMAKE_CXX_COMPILER=g++)
    T_FFMPEG=(--pkg-config-flags=--static)
    build_x264
    build_x265
    build_dav1d
    build_svtav1
    build_ffmpeg
    mkdir -p "$NATIVE_WORK/host"
    strip -o "$NATIVE_WORK/host/ffmpeg" "$BUILD/ffmpeg/ffmpeg_g"
    "$NATIVE_WORK/host/ffmpeg" -hide_banner -version
}

# ------------------------------------------------------------------------- main

ORIG_PATH=$PATH
targets=("$@")
((${#targets[@]})) || targets=(arm64-v8a armeabi-v7a x86_64)

if [[ " ${targets[*]} " == *" host "* ]]; then
    ensure_tools gcc:gcc g++:g++
    [[ -f /usr/include/zlib.h ]] || ensure_tools no-zlib-header:zlib1g-dev
else
    ensure_tools
fi
fetch "$FFMPEG_URL" "$FFMPEG_SHA256" ffmpeg.tar.xz
fetch "$X264_URL" "$X264_SHA256" x264.tar.gz
fetch "$X265_URL" "$X265_SHA256" x265.tar.gz
fetch "$DAV1D_URL" "$DAV1D_SHA256" dav1d.tar.xz
[[ ${targets[*]} == armeabi-v7a ]] || fetch "$SVTAV1_URL" "$SVTAV1_SHA256" svt-av1.tar.xz
[[ ${targets[*]} == host ]] || ensure_ndk

built=()
for target in "${targets[@]}"; do
    if [[ $target == host ]]; then
        build_host
    else
        build_android "$target"
        built+=("$NATIVE_OUT/$target/libffmpeg.so")
    fi
done

if ((${#built[@]})); then
    log "Done"
    for file in "${built[@]}"; do
        printf '%-14s %10d bytes  %10d gzip  %s\n' "$(basename "${file%/*}")" \
            "$(stat -c %s "$file")" "$(gzip -9 -c "$file" | wc -c)" \
            "$(sha256sum "$file" | cut -d' ' -f1)"
    done
fi
