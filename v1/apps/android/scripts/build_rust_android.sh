#!/usr/bin/env bash
# Cross-compile `remotehub-ffi` (JNI) and `remotehub-rootd` (optional Root evdev/uinput daemon)
# into Android jniLibs (.so) for arm64-v8a and armeabi-v7a (Android 7.0 / API 24+).
#
# Env options:
#   ANDROID_ABIS="arm64-v8a armeabi-v7a"   Space-separated ABI list to build (default: both)
#   ANDROID_API_LEVEL=24                   NDK min API level (default: 24, Android 7.0)
#   REQUIRE_ALL_ABIS=1                     Fail if any requested Rust target is not installed

set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
V1_DIR="$(cd "${SCRIPT_DIR}/../../.." && pwd)"
JNI_BASE="${V1_DIR}/apps/android/app/src/main/jniLibs"
API_LEVEL="${ANDROID_API_LEVEL:-24}"
ABIS=(${ANDROID_ABIS:-arm64-v8a armeabi-v7a})
REQUIRE_ALL="${REQUIRE_ALL_ABIS:-0}"
TARGET_DIR="${CARGO_TARGET_DIR:-${V1_DIR}/target}"

unset RUSTFLAGS
export CARGO_ENCODED_RUSTFLAGS="--remap-path-prefix=${HOME}=/home"$'\x1f'"--remap-path-prefix=${V1_DIR}=/src"$'\x1f'"--remap-path-prefix=${TARGET_DIR}=/target"

cd "${V1_DIR}"
INSTALLED_TARGETS="$(rustup target list --installed 2>/dev/null || true)"
BUILT_ANY=0

build_abi() {
  local abi="$1"
  local rust_target clang_prefix linker_env ar_env
  case "${abi}" in
    arm64-v8a)
      rust_target="aarch64-linux-android"
      clang_prefix="aarch64-linux-android${API_LEVEL}-clang"
      linker_env="CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
      ar_env="CARGO_TARGET_AARCH64_LINUX_ANDROID_AR"
      ;;
    armeabi-v7a)
      rust_target="armv7-linux-androideabi"
      clang_prefix="armv7a-linux-androideabi${API_LEVEL}-clang"
      linker_env="CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER"
      ar_env="CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_AR"
      ;;
    *)
      echo "ERROR: Unsupported Android ABI: ${abi}" >&2
      exit 1
      ;;
  esac

  if ! grep -qx "${rust_target}" <<<"${INSTALLED_TARGETS}"; then
    if [ "${REQUIRE_ALL}" = "1" ]; then
      echo "ERROR: Rust target '${rust_target}' (${abi}) is not installed. Run: rustup target add ${rust_target}" >&2
      exit 1
    fi
    echo "WARN: Skipping ${abi} because Rust target '${rust_target}' is not installed (run: rustup target add ${rust_target})." >&2
    return 0
  fi

  local jni_out="${JNI_BASE}/${abi}"
  mkdir -p "${jni_out}"

  if command -v cargo-ndk >/dev/null 2>&1; then
    cargo ndk -p "${API_LEVEL}" -t "${abi}" -o "${JNI_BASE}" build --release -p remotehub-ffi --lib
    cargo ndk -p "${API_LEVEL}" -t "${abi}" build --release -p remotehub-hal-linux --bin remotehub-rootd
    cp "${TARGET_DIR}/${rust_target}/release/remotehub-rootd" "${jni_out}/libremotehub_rootd.so"
  else
    : "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME or install cargo-ndk}"
    local host_tag ndk_bin
    host_tag="$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)"
    ndk_bin="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/${host_tag}/bin"
    [ -d "${ndk_bin}" ] || ndk_bin="$(find "${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt" -maxdepth 2 -name bin -type d | head -n 1)"
    env \
      "${linker_env}=${ndk_bin}/${clang_prefix}" \
      "${ar_env}=${ndk_bin}/llvm-ar" \
      cargo build --release --target "${rust_target}" -p remotehub-ffi --lib
    env \
      "${linker_env}=${ndk_bin}/${clang_prefix}" \
      "${ar_env}=${ndk_bin}/llvm-ar" \
      cargo build --release --target "${rust_target}" -p remotehub-hal-linux --bin remotehub-rootd
    cp "${TARGET_DIR}/${rust_target}/release/libremotehub_ffi.so" "${jni_out}/libremotehub_ffi.so"
    cp "${TARGET_DIR}/${rust_target}/release/remotehub-rootd" "${jni_out}/libremotehub_rootd.so"
    if [ -x "${ndk_bin}/llvm-strip" ]; then
      "${ndk_bin}/llvm-strip" --strip-unneeded "${jni_out}/libremotehub_ffi.so" "${jni_out}/libremotehub_rootd.so"
    fi
  fi

  for so in "${jni_out}/libremotehub_ffi.so" "${jni_out}/libremotehub_rootd.so"; do
    if strings -a "${so}" | grep -qE "${HOME}|${V1_DIR}"; then
      echo "ERROR: ${so} still contains a local build-machine path" >&2
      exit 1
    fi
  done
  ls -lh "${jni_out}"
  BUILT_ANY=1
}

for abi in "${ABIS[@]}"; do
  build_abi "${abi}"
done

if [ "${BUILT_ANY}" != "1" ]; then
  echo "ERROR: No Android ABI was built. Install at least one Rust Android target." >&2
  exit 1
fi
