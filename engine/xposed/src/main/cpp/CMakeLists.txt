cmake_minimum_required(VERSION 3.22.1)
project(modlab_xposed LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(lsplant REQUIRED CONFIG)
find_package(shadowhook REQUIRED CONFIG)
find_package(xdl REQUIRED CONFIG)

add_library(modlab_xposed SHARED
    elf_symbol_resolver.cpp
    lzma2_decoder.cpp
    shadowhook_adapter.cpp
    xposed_backup_helpers.cpp
    xposed_bridge.cpp
    xz_minidebug_decoder.cpp
)

target_compile_options(modlab_xposed PRIVATE
    -fvisibility=hidden
    -Wall
    -Wextra
)

target_link_options(modlab_xposed PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,--gc-sections
)

target_link_libraries(modlab_xposed PRIVATE
    lsplant::lsplant
    shadowhook::shadowhook
    xdl::xdl
    log
    dl
)
