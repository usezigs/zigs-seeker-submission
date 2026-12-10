cmake_minimum_required(VERSION 3.22)
project(zigs_android LANGUAGES C)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(rust_target aarch64-linux-android)
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(rust_target x86_64-linux-android)
else()
    message(FATAL_ERROR "Unsupported Zigs engine ABI: ${ANDROID_ABI}")
endif()

find_program(cargo cargo REQUIRED)
get_filename_component(zigs_root "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
get_filename_component(ndk_bin "${CMAKE_C_COMPILER}" DIRECTORY)
string(REPLACE "-" "_" rust_target_env "${rust_target}")
string(TOUPPER "${rust_target_env}" rust_target_env_upper)
string(REGEX REPLACE "^android-" "" android_api "${ANDROID_PLATFORM}")
set(ndk_clang "${ndk_bin}/${rust_target}${android_api}-clang")
if(NOT EXISTS "${ndk_clang}")
    message(FATAL_ERROR "No Android NDK compiler for ${rust_target} API ${android_api}")
endif()
string(ASCII 31 rust_flag_separator)
set(cargo_flags "--remap-path-prefix=${zigs_root}=/zigs${rust_flag_separator}--remap-path-prefix=$ENV{HOME}=/build")

function(native_engine target project archive output cargo_command vendor)
    set(source_dir "${zigs_root}/${project}")
    set(rust_out "${CMAKE_CURRENT_BINARY_DIR}/${output}")
    set(rust_archive "${rust_out}/${rust_target}/release/${archive}")
    file(GLOB_RECURSE rust_sources CONFIGURE_DEPENDS
        "${source_dir}/src/*.rs"
        "${zigs_root}/wasm-sol/vendor/${vendor}/*.rs"
        "${zigs_root}/wasm-sol/vendor/${vendor}/Cargo.toml")
    if(target STREQUAL "zigs_android_sol_scan")
        file(GLOB_RECURSE checker_sources CONFIGURE_DEPENDS "${zigs_root}/wasm-sol/src/*.rs")
        list(APPEND rust_sources ${checker_sources} "${zigs_root}/wasm-sol/Cargo.toml")
    endif()
    if(target STREQUAL "zigs_android_sol_prover")
        list(APPEND rust_sources "${source_dir}/keys.json")
    endif()
    add_custom_command(
        OUTPUT "${rust_archive}"
        COMMAND "${CMAKE_COMMAND}" -E env
            "CARGO_TARGET_${rust_target_env_upper}_LINKER=${ndk_clang}"
            "CC_${rust_target_env}=${ndk_clang}"
            "AR_${rust_target_env}=${ndk_bin}/llvm-ar"
            "CARGO_ENCODED_RUSTFLAGS=${cargo_flags}"
            "${cargo}" ${cargo_command} --lib --release --locked --target "${rust_target}"
            --target-dir "${rust_out}" --manifest-path "${source_dir}/Cargo.toml" ${ARGN}
        DEPENDS ${rust_sources} "${source_dir}/Cargo.lock" "${source_dir}/Cargo.toml"
        VERBATIM USES_TERMINAL)
    add_custom_target(${target}_rust DEPENDS "${rust_archive}")
    add_library(${target} SHARED bridge.c)
    add_dependencies(${target} ${target}_rust)
    target_link_libraries(${target} PRIVATE "${rust_archive}" log dl m)
    target_link_options(${target} PRIVATE "-Wl,--exclude-libs,ALL")
    target_compile_options(${target} PRIVATE -Wall -Wextra -Werror)
endfunction()

native_engine(zigs_android wasm libzigs_engine.a cargo build frost-core)
native_engine(zigs_android_sol wasm-sol libp3_check.a cargo-sol rustc "*" --crate-type staticlib)
native_engine(zigs_android_sol_scan android/solana-scan libzigs_solana_scan.a cargo-sol-scan build "*")
native_engine(zigs_android_sol_prover android/solana-prover libzigs_solana_prover.a cargo-sol-prover build "*")
target_include_directories(zigs_android PRIVATE "${zigs_root}/ios/ZigsCore/include")
target_compile_definitions(zigs_android_sol PRIVATE ZIGS_SOL_BRIDGE=1)
target_compile_definitions(zigs_android_sol_scan PRIVATE ZIGS_SOL_SCAN_BRIDGE=1)
target_compile_definitions(zigs_android_sol_prover PRIVATE ZIGS_SOL_PROVER_BRIDGE=1)
