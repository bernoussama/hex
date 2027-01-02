cmake_minimum_required(VERSION 3.22)
project(hexspeech LANGUAGES C CXX)

include(FetchContent)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "Link Whisper and ggml into the JNI library" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "")
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "")
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "")
set(GGML_NATIVE OFF CACHE BOOL "")
set(GGML_OPENMP OFF CACHE BOOL "")
set(GGML_LLAMAFILE OFF CACHE BOOL "")
set(GGML_CPU_ARM_ARCH armv8-a CACHE STRING "")
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
# Interactive decoding needs optimized kernels even in the debuggable APK.
# AGP strips symbols from release/preview APKs, so skip DWARF generation in RelWithDebInfo/Release.
add_compile_options($<$<CONFIG:Debug>:-O2> $<$<NOT:$<CONFIG:Debug>>:-g0>)
# Only the JNI entry points (JNIEXPORT) are exported; unused code, such as ggml's backend loader, is dropped.
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(CMAKE_VISIBILITY_INLINES_HIDDEN ON)
add_compile_options(-fvisibility=hidden -ffunction-sections -fdata-sections)
# A keyboard's process should not carry code that forks, executes programs, sets a ptracer or loads shared objects from
# a path: the patch keeps ggml_abort's backtrace in process (stock ggml forks gdb or lldb). A bump it no longer fits fails.
# whisper-state-timings.patch reads a decode's encoder and decoder time from its own state, and whisper-threadpool.patch
# lets a decode's state run on a thread pool kept with the model, which dictation keeps and Labs › Diagnostics compares.
# whisper-language-choice.patch lets Labs › Automatic listens for the language pick a decode's language among a few, from
# the first window the decode encodes anyway.
find_program(PATCH_EXECUTABLE patch REQUIRED)
FetchContent_Declare(whisper_cpp
    URL https://codeload.github.com/ggml-org/whisper.cpp/tar.gz/d1be6fde11ac6e0407606b4e42fe72d34add8037
    URL_HASH SHA256=645445da884df6dbd52b30f82d7be7c01d1767c938714e477e786b88d529e9f4
    TLS_VERIFY ON
    PATCH_COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/ggml-no-debugger.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-state-timings.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-threadpool.patch
          COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/whisper-language-choice.patch)
FetchContent_MakeAvailable(whisper_cpp)

add_library(hexspeech SHARED hexspeech.cpp)
target_compile_features(hexspeech PRIVATE cxx_std_17)
target_link_libraries(hexspeech PRIVATE whisper android log)
target_link_options(hexspeech PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexspeech POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexspeech> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# Faster English dictation (Labs): transcribe.cpp at the commit desktop Hex pins, in a library of its own,
# libhexenglish.so, loaded only when that switch is on. It vendors its own ggml, which builds whisper.cpp's targets'
# names, so it is a separate CMake build. The same patch keeps ggml_abort in process, and a second one leaves only
# Parakeet in transcribe.cpp's model registry and CMake target list. Either failing to apply fails the build.
# libtranscribe.a, libggml.a, and libggml-base.a are identical for armv8-a and armv8.2-a+dotprod+fp16; only
# libggml-cpu.a uses GGML_CPU_ARM_ARCH, so we download/patch once, build transcribe_cpp (armv8-a) once, and build
# only ggml-cpu a second time for libhexenglish_v82.so.
include(ExternalProject)
set(HEXENGLISH_FLAGS "-fvisibility=hidden -ffunction-sections -fdata-sections -g0")
set(HEXENGLISH_CCACHE_ARGS "")
if(ANDROID_CCACHE)
    list(APPEND HEXENGLISH_CCACHE_ARGS "-DANDROID_CCACHE=${ANDROID_CCACHE}")
endif()

ExternalProject_Add(transcribe_cpp_src
    URL https://codeload.github.com/anomalyco/transcribe.cpp/tar.gz/e5570b1e4584eacfb075d245366dc22a940e0f6e
    URL_HASH SHA256=bf3057dfcc8f30fb6a65037429923876ac93822a171c4ad92f56b2a7b1fd0b96
    TLS_VERIFY ON
    DOWNLOAD_EXTRACT_TIMESTAMP ON
    PATCH_COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/ggml-no-debugger.patch
        COMMAND ${PATCH_EXECUTABLE} -p1 -N -t -F0 -i ${CMAKE_CURRENT_LIST_DIR}/transcribe-parakeet-only.patch
    CONFIGURE_COMMAND ""
    BUILD_COMMAND ""
    INSTALL_COMMAND "")
ExternalProject_Get_Property(transcribe_cpp_src SOURCE_DIR)
set(TRANSCRIBE_SRC_DIR "${SOURCE_DIR}")

ExternalProject_Add(transcribe_cpp
    DEPENDS transcribe_cpp_src
    DOWNLOAD_COMMAND ""
    SOURCE_DIR "${TRANSCRIBE_SRC_DIR}"
    CMAKE_GENERATOR "${CMAKE_GENERATOR}"
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXENGLISH_FLAGS}" "-DCMAKE_CXX_FLAGS=${HEXENGLISH_FLAGS} -fvisibility-inlines-hidden"
        ${HEXENGLISH_CCACHE_ARGS}
        -DTRANSCRIBE_BUILD_TESTS=OFF -DTRANSCRIBE_BUILD_EXAMPLES=OFF -DTRANSCRIBE_BUILD_TOOLS=OFF -DTRANSCRIBE_METAL=OFF
        -DTRANSCRIBE_VULKAN=OFF -DTRANSCRIBE_USE_SYSTEM_BLAS=OFF -DTRANSCRIBE_USE_OPENMP=OFF -DTRANSCRIBE_BUILD_SHARED=OFF
        -DTRANSCRIBE_GGML_BACKEND_DL=OFF -DTRANSCRIBE_INSTALL=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF
        -DGGML_CPU_ARM_ARCH=armv8-a
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libtranscribe.a <BINARY_DIR>/ggml/src/libggml.a
        <BINARY_DIR>/ggml/src/libggml-cpu.a <BINARY_DIR>/ggml/src/libggml-base.a)
ExternalProject_Get_Property(transcribe_cpp BINARY_DIR)
set(TRANSCRIBE_V8_BIN "${BINARY_DIR}")

ExternalProject_Add(transcribe_cpp_v82
    DEPENDS transcribe_cpp_src
    DOWNLOAD_COMMAND ""
    SOURCE_DIR "${TRANSCRIBE_SRC_DIR}/ggml"
    CMAKE_GENERATOR "${CMAKE_GENERATOR}"
    CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=${ANDROID_STL}
        -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=${ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES}
        -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM} -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON
        "-DCMAKE_C_FLAGS=${HEXENGLISH_FLAGS}" "-DCMAKE_CXX_FLAGS=${HEXENGLISH_FLAGS} -fvisibility-inlines-hidden"
        ${HEXENGLISH_CCACHE_ARGS}
        -DBUILD_SHARED_LIBS=OFF -DGGML_BUILD_TESTS=OFF -DGGML_BUILD_EXAMPLES=OFF
        -DGGML_METAL=OFF -DGGML_VULKAN=OFF -DGGML_CUDA=OFF -DGGML_HIP=OFF -DGGML_BLAS=OFF
        -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=ON
        -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16
    BUILD_COMMAND ${CMAKE_COMMAND} --build <BINARY_DIR> --target ggml-cpu
    INSTALL_COMMAND ""
    BUILD_BYPRODUCTS <BINARY_DIR>/src/libggml-cpu.a)
ExternalProject_Get_Property(transcribe_cpp_v82 BINARY_DIR)
set(TRANSCRIBE_V82_BIN "${BINARY_DIR}")

function(add_hexenglish_lib library ggml_cpu_lib)
    add_library(${library} SHARED hexenglish.cpp)
    add_dependencies(${library} transcribe_cpp transcribe_cpp_v82)
    target_compile_features(${library} PRIVATE cxx_std_17)
    target_include_directories(${library} PRIVATE "${TRANSCRIBE_SRC_DIR}/include")
    target_link_libraries(${library} PRIVATE -Wl,--start-group "${TRANSCRIBE_V8_BIN}/src/libtranscribe.a"
        "${TRANSCRIBE_V8_BIN}/ggml/src/libggml.a" "${ggml_cpu_lib}"
        "${TRANSCRIBE_V8_BIN}/ggml/src/libggml-base.a" -Wl,--end-group android log)
    target_link_options(${library} PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
    add_custom_command(TARGET ${library} POST_BUILD VERBATIM
        COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:${library}> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)
endfunction()
add_hexenglish_lib(hexenglish "${TRANSCRIBE_V8_BIN}/ggml/src/libggml-cpu.a")
add_hexenglish_lib(hexenglish_v82 "${TRANSCRIBE_V82_BIN}/src/libggml-cpu.a")

# The optional speech model: Cohere Transcribe 2 Nano through tstt (MIT, C99, no dependencies), vendored in tstt/, in a
# library of its own, libhexnano.so, loaded only when that model is chosen. One binary carries ARMv8.0, dot-product and
# half-precision kernels and picks among them at load.
add_library(hexnano SHARED hexnano.cpp tstt/frontend.c tstt/model.c tstt/dispatch.c tstt/threads.c tstt/kernels.c
    tstt/kernels_arm64_sdot.c tstt/kernels_arm64_fp16.c)
set_target_properties(hexnano PROPERTIES C_STANDARD 99 C_EXTENSIONS OFF CXX_STANDARD 17)
target_include_directories(hexnano PRIVATE ${CMAKE_CURRENT_LIST_DIR}/tstt)
target_compile_definitions(hexnano PRIVATE TSTT_COHERE TSTT_DISPATCH_ARM64 _GNU_SOURCE)
target_compile_options(hexnano PRIVATE -O3)
set_source_files_properties(tstt/frontend.c tstt/model.c tstt/dispatch.c tstt/threads.c PROPERTIES
    COMPILE_OPTIONS "-march=armv8-a")
set_source_files_properties(tstt/kernels.c PROPERTIES COMPILE_OPTIONS
    "-march=armv8-a;-O2;-fno-tree-vectorize;-DTSTT_NO_DOTPROD;-DTSTT_EMIT_ARM64_TABLES;-DTSTT_KNAME=tstt_kernels_neon")
set_source_files_properties(tstt/kernels_arm64_sdot.c PROPERTIES COMPILE_OPTIONS
    "-march=armv8.2-a+dotprod;-O2;-fno-tree-vectorize;-DTSTT_KNAME=tstt_kernels_dotprod")
set_source_files_properties(tstt/kernels_arm64_fp16.c PROPERTIES COMPILE_OPTIONS
    "-march=armv8.2-a+dotprod+fp16;-O2;-fno-tree-vectorize;-DTSTT_KNAME=tstt_kernels_fp16")
target_link_libraries(hexnano PRIVATE m)
target_link_options(hexnano PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexnano POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexnano> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)

# The same model with custom vocabulary through blood-stt, checked in as libhexears.so (blood/README.md), behind the JNI
# entry points in libhexblood.so.
add_library(hexears SHARED IMPORTED)
set_target_properties(hexears PROPERTIES IMPORTED_LOCATION ${CMAKE_CURRENT_LIST_DIR}/blood/${ANDROID_ABI}/libhexears.so)
add_library(hexblood SHARED hexblood.cpp)
target_compile_features(hexblood PRIVATE cxx_std_17)
target_link_libraries(hexblood PRIVATE hexears)
target_link_options(hexblood PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
add_custom_command(TARGET hexblood POST_BUILD VERBATIM
    COMMAND ${CMAKE_COMMAND} -DNM=${CMAKE_NM} -DLIB=$<TARGET_FILE:hexblood> -P ${CMAKE_CURRENT_LIST_DIR}/check-imports.cmake)
