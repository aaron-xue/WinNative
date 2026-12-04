cmake_minimum_required(VERSION 3.22.1)

project(Winlator)

include(FetchContent)

# ccache: transparent C/C++ compiler-cache wrapper. When present on PATH it
# caches translation units across builds, which makes incremental native builds
# (and Debug<->Release switches) much faster. No-op when ccache is not installed.
find_program(CCACHE_PROGRAM ccache)
if(CCACHE_PROGRAM)
    set(CMAKE_C_COMPILER_LAUNCHER   "${CCACHE_PROGRAM}")
    set(CMAKE_CXX_COMPILER_LAUNCHER "${CCACHE_PROGRAM}")
    message(STATUS "ccache enabled: ${CCACHE_PROGRAM}")
endif()

# Optional local source mirror for the zstd/xz FetchContent deps. Point this at a
# pre-cloned directory (e.g. a CI cache) to skip the network clone; unset (empty)
# keeps the default per-build-config _deps checkout.
set(WINLATOR_FETCHCONTENT_MIRROR "" CACHE PATH "Optional local mirror for zstd/xz sources")
if(WINLATOR_FETCHCONTENT_MIRROR)
    if(EXISTS "${WINLATOR_FETCHCONTENT_MIRROR}/zstd")
        set(FETCHCONTENT_SOURCE_DIR_ZSTD "${WINLATOR_FETCHCONTENT_MIRROR}/zstd")
    endif()
    if(EXISTS "${WINLATOR_FETCHCONTENT_MIRROR}/xz")
        set(FETCHCONTENT_SOURCE_DIR_XZ "${WINLATOR_FETCHCONTENT_MIRROR}/xz")
    endif()
endif()

# Warning hygiene that must stay on regardless of build type.
set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -Wno-unused-function -Wimplicit-function-declaration")

# Optimization is build-type specific. Release favours speed + size via -O3,
# ThinLTO and function/data section garbage collection; Debug keeps full symbols
# and disables optimization so the native stack stays debuggable.
set(CMAKE_C_FLAGS_RELEASE   "${CMAKE_C_FLAGS_RELEASE}   -O3 -ffunction-sections -fdata-sections -flto=thin")
set(CMAKE_CXX_FLAGS_RELEASE "${CMAKE_CXX_FLAGS_RELEASE} -O3 -ffunction-sections -fdata-sections -flto=thin")
set(CMAKE_C_FLAGS_DEBUG     "${CMAKE_C_FLAGS_DEBUG}     -O0 -g")
set(CMAKE_CXX_FLAGS_DEBUG   "${CMAKE_CXX_FLAGS_DEBUG}   -O0 -g")

# Linker-side ThinLTO + section GC only for Release. CMAKE_SHARED_LINKER_FLAGS is
# supplied by AGP (16 KB page alignment) and is left untouched.
set(CMAKE_SHARED_LINKER_FLAGS_RELEASE "${CMAKE_SHARED_LINKER_FLAGS_RELEASE} -flto=thin -Wl,--gc-sections")

# Zstandard is used by winlator/native_content_io.cpp. Keep this dependency in
# the parent build instead of relying on the Steam client subproject to create it.
FetchContent_Declare(
    zstd
    GIT_REPOSITORY https://github.com/facebook/zstd.git
    GIT_TAG        v1.5.6
    GIT_SHALLOW    TRUE
    SOURCE_SUBDIR  build/cmake
)
set(ZSTD_BUILD_STATIC    ON  CACHE BOOL "" FORCE)
set(ZSTD_BUILD_SHARED    OFF CACHE BOOL "" FORCE)
set(ZSTD_BUILD_PROGRAMS  OFF CACHE BOOL "" FORCE)
set(ZSTD_BUILD_TESTS     OFF CACHE BOOL "" FORCE)
set(ZSTD_LEGACY_SUPPORT  OFF CACHE BOOL "" FORCE)
FetchContent_MakeAvailable(zstd)

# liblzma (xz): fast XZ decoder for .txz/.xz layer extraction.
FetchContent_Declare(
    xz
    GIT_REPOSITORY https://github.com/tukaani-project/xz.git
    GIT_TAG        v5.4.6
    GIT_SHALLOW    TRUE
)
FetchContent_GetProperties(xz)
if(NOT xz_POPULATED)
    FetchContent_Populate(xz)
    set(_winlator_saved_bsl "${BUILD_SHARED_LIBS}")
    set(BUILD_SHARED_LIBS OFF)
    add_subdirectory(${xz_SOURCE_DIR} ${xz_BINARY_DIR} EXCLUDE_FROM_ALL)
    set(BUILD_SHARED_LIBS "${_winlator_saved_bsl}")
endif()

add_subdirectory(thirdparty/dxbc EXCLUDE_FROM_ALL)
add_subdirectory(patchelf)
add_subdirectory(adrenotools)
add_subdirectory(wn-steam-client)
add_subdirectory(wn-steam-bootstrap)
add_subdirectory(wn-libsteamclient)
# MMKV: high-performance key-value storage (built from Tencent/MMKV source)
add_subdirectory(mmkv)

find_package(curl REQUIRED CONFIG)

# ----------------------------------------------------------------------------
# SPIR-V shader compilation
# Each .glsl is compiled by glslc (shipped with the NDK) into a .spv binary,
# then converted to a C uint32_t array via bin2c.cmake. Headers are emitted
# under ${CMAKE_CURRENT_BINARY_DIR}/shaders/*.spv.h and included from vk_renderer.c.
# ----------------------------------------------------------------------------

# Locate glslc shipped with the NDK. ANDROID_NDK is provided by the Android Gradle plugin.
if(NOT DEFINED ANDROID_NDK)
    message(FATAL_ERROR "ANDROID_NDK not defined; this project must be built via the Android Gradle plugin")
endif()

if(CMAKE_HOST_WIN32)
    set(GLSLC_HOST_TAG "windows-x86_64")
    set(GLSLC_EXE_NAME "glslc.exe")
elseif(CMAKE_HOST_APPLE)
    set(GLSLC_HOST_TAG "darwin-x86_64")
    set(GLSLC_EXE_NAME "glslc")
else()
    set(GLSLC_HOST_TAG "linux-x86_64")
    set(GLSLC_EXE_NAME "glslc")
endif()

set(GLSLC "${ANDROID_NDK}/shader-tools/${GLSLC_HOST_TAG}/${GLSLC_EXE_NAME}")
if(NOT EXISTS "${GLSLC}")
    message(FATAL_ERROR "glslc not found at ${GLSLC}; check NDK installation")
endif()

set(SHADER_SRC_DIR "${CMAKE_CURRENT_SOURCE_DIR}/winlator/vk/shaders")
set(SHADER_OUT_DIR "${CMAKE_CURRENT_BINARY_DIR}/shaders")
set(WINLATOR_GENERATED_DIR "${CMAKE_CURRENT_BINARY_DIR}")
file(MAKE_DIRECTORY "${SHADER_OUT_DIR}")

set(BIN2C_SCRIPT "${CMAKE_CURRENT_SOURCE_DIR}/winlator/vk/bin2c.cmake")

# (input filename without extension, var name, stage)
set(SHADER_LIST
    "window:vert:window_vert"
    "window:frag:window_frag"
    "cursor:frag:cursor_frag"
    "quad:vert:quad_vert"
    "blit:frag:blit_frag"
    "effect_crt:frag:effect_crt_frag"
    "effect_vivid:frag:effect_vivid_frag"
    "effect_hdr:frag:effect_hdr_frag"
    "effect_natural:frag:effect_natural_frag"
    "effect_toon:frag:effect_toon_frag"
    "effect_ntsc:frag:effect_ntsc_frag"
    "effect_ntsc2:frag:effect_ntsc2_frag"
    "effect_coloradj:frag:effect_coloradj_frag"
    "effect_colorgrade:frag:effect_colorgrade_frag"
    "effect_sharpen:frag:effect_sharpen_frag"
    "effect_scanlines:frag:effect_scanlines_frag"
    "effect_colorblind:frag:effect_colorblind_frag"
    "effect_pixelate:frag:effect_pixelate_frag"
    "sgsr1:frag:sgsr1_frag"
)

set(SHADER_HEADERS "")
foreach(entry ${SHADER_LIST})
    string(REPLACE ":" ";" parts ${entry})
    list(GET parts 0 base)
    list(GET parts 1 stage)
    list(GET parts 2 var)
    set(input "${SHADER_SRC_DIR}/${base}.${stage}")
    set(spv   "${SHADER_OUT_DIR}/${var}.spv")
    set(hdr   "${SHADER_OUT_DIR}/${var}.spv.h")

    add_custom_command(
        OUTPUT  "${hdr}"
        COMMAND "${GLSLC}" --target-env=vulkan1.1 -O "${input}" -o "${spv}"
        COMMAND "${CMAKE_COMMAND}"
            -DINPUT_FILE=${spv}
            -DOUTPUT_FILE=${hdr}
            -DVAR_NAME=${var}
            -P "${BIN2C_SCRIPT}"
        DEPENDS "${input}" "${BIN2C_SCRIPT}"
        COMMENT "Compiling shader ${base}.${stage} -> ${var}.spv.h"
        VERBATIM
    )
    list(APPEND SHADER_HEADERS "${hdr}")
endforeach()

add_custom_target(winlator_shaders DEPENDS ${SHADER_HEADERS})

# WFG frame generator (DIS optical flow + interpolation), linked by libwinlator.
add_subdirectory(wfg)

# ----------------------------------------------------------------------------
# Winlator native library (X-server, AHB, Vulkan compositor, helpers)
# ----------------------------------------------------------------------------

add_library(winlator SHARED
        winlator/drawable.c
        winlator/native_content_io.cpp
        winlator/gpu_image.c
        winlator/surface_compositor.c
        winlator/ring_fence.c
        winlator/sync_fence.c
        winlator/sysvshared_memory.c
        winlator/xconnector_epoll.c
        winlator/process_lifecycle.c
        winlator/vulkan.c
        winlator/vk/vk_dispatch.c
        winlator/vk/vk_image.c
        winlator/vk/vk_renderer.c
        winlator/vk/lsfg/lsfg_dll.c
        winlator/vk/lsfg/lsfg_dxbc.cpp
        winlator/vk/lsfg/lsfg_common.cpp
        winlator/vk/lsfg/lsfg_shaders.cpp
        winlator/vk/lsfg/lsfg_mipmaps.cpp
        winlator/vk/lsfg/lsfg_generate.cpp
        winlator/vk/lsfg/lsfg_alpha.cpp
        winlator/vk/lsfg/lsfg_beta.cpp
        winlator/vk/lsfg/lsfg_gamma.cpp
        winlator/vk/lsfg/lsfg_delta.cpp
        winlator/vk/lsfg/lsfg_chain.cpp
        winlator/vk/lsfg/lsfg_pacer.cpp
        winlator/vk/lsfg/vkr_lsfg.cpp
        winlator/vk/lsfg/lsfg_probe.c
        winlator/vk/lsfg/lsfg_jni.c
        winlator/vk/framegen/fg_present.c
        winlator/vk/framegen/fg_jni.c
)

add_dependencies(winlator winlator_shaders)

target_compile_options(winlator PRIVATE -Wall -Wextra)
target_compile_definitions(winlator PRIVATE
        VK_USE_PLATFORM_ANDROID_KHR
)
target_include_directories(winlator PRIVATE
        ${xz_SOURCE_DIR}/src/liblzma/api
        winlator/vk
        ${CMAKE_CURRENT_BINARY_DIR}
)

target_compile_features(winlator PRIVATE cxx_std_17)

target_link_libraries(winlator
        wfg
        log
        android
        mediandk
        jnigraphics
        vulkan
        adrenotools
        dxbc
        libzstd_static
        liblzma
        curl::curl
)

# Fake evdev input shim used by the pb_controller_fix controller path.
add_library(netshim SHARED
        winlator/netshim.c
)
target_compile_options(netshim PRIVATE -Wall -Wextra)
target_link_libraries(netshim log)

add_library(fakeinput SHARED
        winlator/fakeinput.cpp
)
target_compile_options(fakeinput PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_libraries(fakeinput log dl)

add_library(waudio SHARED
        wnaudiohook/wn_aaudio_shim.c
)
target_compile_options(waudio PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_libraries(waudio log dl)

# Open-source W^X shim for the modern (targetSdk 36 / Android 16) flavor. It
# replaces the closed-source libredirect-bionic-wx-minimal.so: downgrades RWX
# mmap/mprotect requests and re-bakes JIT pages via a SIGSEGV handler, plus
# redirects /system/lib{64} bionic paths to /apex/com.android.runtime. Symbols
# must keep default visibility so they interpose libc through LD_PRELOAD.
add_library(redirect-bionic-wx-minimal SHARED
        libredirect-bionic-wx-minimal.c
)
target_compile_options(redirect-bionic-wx-minimal PRIVATE -Wall -Wextra)
# The shim re-bakes JIT pages at the host 4KB page granularity (see
# g_page_size / SIGSEGV flip logic) and interposes mmap/mprotect through
# LD_PRELOAD. It must therefore stay 4KB-aligned like the proton/FEX runtime
# binaries, unlike the app-side native libs which use 16KB alignment for
# 16KB-page device support. Override the global -z,max-page-size=16384 here.
target_link_options(redirect-bionic-wx-minimal PRIVATE "-Wl,-z,max-page-size=4096")
target_link_libraries(redirect-bionic-wx-minimal log dl)

find_package(SDL3 REQUIRED CONFIG)

add_library(steamctrl SHARED
        steamctrl/steam_controller_bridge.cpp
)
target_compile_options(steamctrl PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_libraries(steamctrl SDL3::SDL3 log)