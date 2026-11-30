// omp_android_fix.h
// 被 streamer 构建脚本用 clang -include 强制注入到每个翻译单元最前面。
// 用途：
//   1) vendored plugin SDK 的 sclinux.h 用 #if !defined __BYTE_ORDER 判定字节序
//      （不是主 Pawn 的 HAVE_ENDIAN_H 守卫，-DHAVE_ENDIAN_H 无效），Android/bionic
//      下需手动给出 clang 内建 little-endian 取值；
//   2) 部分上游头假定 glibc（__GLIBC__），bionic 下补齐必要符号判定。
#ifndef OMP_ANDROID_FIX_H
#define OMP_ANDROID_FIX_H

// ---- 字节序：arm64 Android 恒为小端 ----
#ifndef __BYTE_ORDER
# define __BYTE_ORDER __ORDER_LITTLE_ENDIAN__
#endif
#ifndef __LITTLE_ENDIAN
# define __LITTLE_ENDIAN __ORDER_LITTLE_ENDIAN__
#endif
#ifndef __BIG_ENDIAN
# define __BIG_ENDIAN __ORDER_BIG_ENDIAN__
#endif
#ifndef __ORDER_LITTLE_ENDIAN__
# define __ORDER_LITTLE_ENDIAN__ 1234
#endif
#ifndef __ORDER_BIG_ENDIAN__
# define __ORDER_BIG_ENDIAN__ 4321
#endif

// ---- bionic 兼容：部分插件 SDK 用 __GLIBC__ 分支取 sigwait 等 ----
// 若 omp_network/omp_gdk 源里出现，可在此补充必要分支；当前保持最小集，
// 避免误开 glibc-only 分支引入不存在的符号。

#endif // OMP_ANDROID_FIX_H