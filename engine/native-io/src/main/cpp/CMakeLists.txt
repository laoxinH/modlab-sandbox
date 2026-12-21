cmake_minimum_required(VERSION 3.22.1)
project(modlab_native_io LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(MODLAB_PLT_BACKEND "LSPLT" CACHE STRING "PLT Hook backend implementation: BYTEHOOK or LSPLT")
set_property(CACHE MODLAB_PLT_BACKEND PROPERTY STRINGS BYTEHOOK LSPLT)

set(MODLAB_IO_SOURCES
    binder_runtime_lookup.cpp
    binder_transact_hook.cpp
    guest_mount_identity.cpp
    isolated_deny_policy.cpp
    native_crash_dump.cpp
    native_crash_recorder.cpp
    native_io_bridge.cpp
    native_io_jni_helpers.cpp
    path_redirector.cpp
    posix_io_callbacks.cpp
    posix_io_hooks.cpp
    posix_syscall_hook.cpp
    proc_content_filter.cpp
    proc_vfd_table.cpp
    proc_virtualizer.cpp
    seccomp_raw_syscall.cpp
    seccomp_snapshot.cpp
    seccomp_proc_filter.cpp
    seccomp_bpf_builder.cpp
    seccomp_syscall_hook.cpp
)

if(MODLAB_PLT_BACKEND STREQUAL "BYTEHOOK")
    find_package(bytehook REQUIRED CONFIG)
    list(APPEND MODLAB_IO_SOURCES bytehook_backend.cpp elf_got_fallback.cpp)
elseif(MODLAB_PLT_BACKEND STREQUAL "LSPLT")
    list(APPEND MODLAB_IO_SOURCES
        lsplt_backend.cpp
        dl_stealth_hooks.cpp
        elf_android_rela.cpp
        elf_got_patcher.cpp
        nativeloader_ns_hook.cpp
        proc_maps_protector.cpp
        dlopen_plt_monitor.cpp
    )
else()
    message(FATAL_ERROR "Unsupported MODLAB_PLT_BACKEND='${MODLAB_PLT_BACKEND}'. Expected BYTEHOOK or LSPLT.")
endif()

add_library(modlab_io SHARED
    ${MODLAB_IO_SOURCES}
)

target_compile_options(modlab_io PRIVATE
    -fvisibility=hidden
    -Wall
    -Wextra
)

target_link_options(modlab_io PRIVATE
    -Wl,-z,max-page-size=16384
    -Wl,--gc-sections
)

if(MODLAB_PLT_BACKEND STREQUAL "BYTEHOOK")
    target_link_libraries(modlab_io PRIVATE bytehook::bytehook dl log)
else()
    target_link_libraries(modlab_io PRIVATE dl log)
endif()
