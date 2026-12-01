cmake_minimum_required(VERSION 3.22.1)
project(dsden C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# The melonDS source lives in <project>/third_party/melonDS (see third_party/README.txt).
set(MELONDS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/melonDS")
if(NOT EXISTS "${MELONDS_DIR}/src/NDS.cpp")
    message(FATAL_ERROR "melonDS source not found. Put it in third_party/melonDS (see third_party/README.txt).")
endif()

# Only build the emulator core: no desktop app, no OpenGL, no debugger.
set(BUILD_QT_SDL OFF CACHE BOOL "" FORCE)
set(ENABLE_OGLRENDERER OFF CACHE BOOL "" FORCE)
set(ENABLE_GDBSTUB OFF CACHE BOOL "" FORCE)
set(ENABLE_LTO_RELEASE OFF CACHE BOOL "" FORCE)
set(ENABLE_LTO OFF CACHE BOOL "" FORCE)
set(USE_CCACHE OFF CACHE BOOL "" FORCE)
set(USE_VCPKG OFF CACHE BOOL "" FORCE)

add_subdirectory("${MELONDS_DIR}" melonds_build EXCLUDE_FROM_ALL)

# Always optimize the emulator, even in Debug builds, or games run far too slow.
target_compile_options(core PRIVATE -O2)
target_compile_options(teakra PRIVATE -O2)

add_library(dsden SHARED dsden_jni.cpp platform_android.cpp rompatch.cpp)
target_compile_options(dsden PRIVATE -O2)

find_library(log-lib log)
find_library(android-lib android)
find_library(z-lib z)
target_link_libraries(dsden core ${log-lib} ${android-lib} ${z-lib})

# 16 KB page-size alignment, required for new Play Store uploads targeting Android 15+.
target_link_options(dsden PRIVATE "-Wl,-z,max-page-size=16384")
