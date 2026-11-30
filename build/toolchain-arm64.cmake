# 标准 Android arm64 交叉编译工具链（GitHub Actions / 任意装有 NDK 的环境通用）
#
# 与旧工具链（tools/android-toolchain.cmake 的 pseudo-ndk + box64、
# tools/android-arm64-native.cmake 的 /opt/armtc wrapper）不同，本文件不依赖任何
# 本地私货路径，只要求环境变量 ANDROID_NDK_HOME 指向官方 Android NDK（r26+）。
#
# 用法（CMake 自动识别 ANDROID_NDK_HOME，无需显式传 toolchain 也可，但显式更稳）：
#   cmake -B build-native \
#     -DCMAKE_TOOLCHAIN_FILE="$PWD/build/toolchain-arm64.cmake" \
#     -DCMAKE_BUILD_TYPE=Release <src>
#
# 也可被各插件 build-android.sh 通过 -DCMAKE_TOOLCHAIN_FILE=... 复用。

if(NOT DEFINED ENV{ANDROID_NDK_HOME})
    message(FATAL_ERROR
        "ANDROID_NDK_HOME 未设置。请先安装 Android NDK 并 export ANDROID_NDK_HOME=<ndk-root>。"
        " GitHub Actions 可用 nttld/setup-ndk 或 android-actions/setup-android。")
endif()

set(NDK_ROOT "$ENV{ANDROID_NDK_HOME}")
set(ANDROID_NDK "${NDK_ROOT}")
set(CMAKE_ANDROID_NDK "${NDK_ROOT}")

# 交给 NDK 自带的官方工具链做编译器/sysroot/ABI 的标准配置。
# NDK 自带工具链位于 <ndk>/build/cmake/android.toolchain.cmake
set(_NDK_TOOLCHAIN "${NDK_ROOT}/build/cmake/android.toolchain.cmake")
if(NOT EXISTS "${_NDK_TOOLCHAIN}")
    message(FATAL_ERROR "找不到 NDK 官方工具链: ${_NDK_TOOLCHAIN}")
endif()

# 目标平台与 ABI（arm64-v8a / android-26，与 APP minSdk 26 一致）
set(ANDROID_ABI "arm64-v8a" CACHE STRING "")
set(ANDROID_PLATFORM "android-26" CACHE STRING "")
set(CMAKE_SYSTEM_VERSION 26)
set(CMAKE_SYSTEM_NAME Android)
set(CMAKE_SYSTEM_PROCESSOR aarch64)
set(CMAKE_ANDROID_ARCH_ABI "arm64-v8a")

# 内核与组件静态链接 libc++，产出的 omp-server 不再额外依赖 libc++_shared
# （APK 打包时仍会附带 libc++_shared 供需要它的插件使用）。
set(ANDROID_STL "c++_static" CACHE STRING "")
set(CMAKE_ANDROID_STL_TYPE "c++_static")
# open.mp 根 CMakeLists 的 UNIX 分支会把 CMAKE_CXX_STDLIB 直接拼进
# `-stdlib=${CMAKE_CXX_STDLIB}`（clang 驱动参数）。clang 只认 libc++/libstdc++，
# c++_static 是 ANDROID_STL 的取值、不是 -stdlib 的合法值，会报
# "invalid library name in argument '-stdlib=c++_static'"。
# 实际静态/动态 STL 由下面的 ANDROID_STL=c++_static（NDK 官方机制）决定。
set(CMAKE_CXX_STDLIB "libc++" CACHE STRING "The C++ standard library to use.")
# 根 CMakeLists 据 STATIC_STDCXX 追加 -static-libstdc++；NDK clang 对该
# GCC 时代的 flag 支持不确定，而 ANDROID_STL=c++_static 已由 NDK 官方工具链
# 保证静态 libc++，故关掉这个多余 flag 消除链接期风险。
set(STATIC_STDCXX FALSE CACHE BOOL "Statically link against libc++ (NDK STL handles this).")
# 内核静态链接 OpenSSL（避免额外打包 libcrypto/libssl）
set(SHARED_OPENSSL FALSE CACHE BOOL "Dynamically link OpenSSL.")

include("${_NDK_TOOLCHAIN}")

set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# NDK 官方工具链已启用 shared 库支持；这里显式再声明一次，
# 兼容个别把 CMAKE_SYSTEM_NAME 设为 Generic 的老写法。
set_property(GLOBAL PROPERTY TARGET_SUPPORTS_SHARED_LIBS TRUE)
