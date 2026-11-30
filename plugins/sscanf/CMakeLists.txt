# sscanf Android 构建入口
# 真正的构建逻辑在 CMakeLists-android.txt（以 open.mp COMPONENT 方式构建，
# 避开 SA-MP legacy 路径所需的 x86 subhook）。此入口仅 include 它，
# 让 `cmake -S <dir>` 能被标准识别。
cmake_minimum_required(VERSION 3.5)   # CMake 4.x 硬要求 CMP0000
include(${CMAKE_CURRENT_SOURCE_DIR}/CMakeLists-android.txt)
