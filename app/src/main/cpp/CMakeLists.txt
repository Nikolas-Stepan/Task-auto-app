# Spillway native inference: two JNI libraries, loaded only when needed.
#   libspillway_whisper.so  – speech-to-text (whisper.cpp)
#   libspillway_llama.so    – task extraction LLM (llama.cpp)
# Each upstream project vendors its own copy of ggml, so they are built as separate static builds and
# linked with all static-library symbols localised (--exclude-libs,ALL) to stop the two ggml copies clashing.
cmake_minimum_required(VERSION 3.22.1)
project(spillway_native C CXX)
include(ExternalProject)

set(SPILLWAY_LLAMA_TAG   "b13119" CACHE STRING "llama.cpp release tag")
set(SPILLWAY_WHISPER_TAG "v1.9.6" CACHE STRING "whisper.cpp release tag")
set(SPILLWAY_LLAMA_DIR   "" CACHE PATH "Use a local llama.cpp checkout instead of downloading")
set(SPILLWAY_WHISPER_DIR "" CACHE PATH "Use a local whisper.cpp checkout instead of downloading")
# Default is safe for any ARMv8.2 phone. The Galaxy S24 FE (Exynos 2400e) also supports i8mm:
# pass -Pspillway.armArch=armv8.2-a+dotprod+i8mm+fp16 for faster quantised matmuls there.
set(SPILLWAY_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "-march for arm64 builds")

set(UPSTREAM_ARGS
    -DCMAKE_BUILD_TYPE=Release
    -DBUILD_SHARED_LIBS=OFF
    -DCMAKE_POSITION_INDEPENDENT_CODE=ON
    -DCMAKE_INSTALL_PREFIX=<INSTALL_DIR>
    -DCMAKE_INSTALL_LIBDIR=lib
    -DCMAKE_C_VISIBILITY_PRESET=hidden
    -DCMAKE_CXX_VISIBILITY_PRESET=hidden
    -DGGML_NATIVE=OFF
    -DGGML_OPENMP=OFF
    -DGGML_BACKEND_DL=OFF
)
if(ANDROID)
    list(APPEND UPSTREAM_ARGS
        -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE}
        -DANDROID_ABI=${ANDROID_ABI}
        -DANDROID_PLATFORM=${ANDROID_PLATFORM}
        -DANDROID_STL=${ANDROID_STL})
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        list(APPEND UPSTREAM_ARGS -DGGML_CPU_ARM_ARCH=${SPILLWAY_ARM_ARCH})
    endif()
endif()
if(CMAKE_GENERATOR MATCHES "Ninja")
    list(APPEND UPSTREAM_ARGS -G Ninja)
endif()

function(spillway_source name tag dir url out)
    if(dir)
        set(${out} SOURCE_DIR ${dir} DOWNLOAD_COMMAND "" PARENT_SCOPE)
    else()
        set(${out} GIT_REPOSITORY ${url} GIT_TAG ${tag} GIT_SHALLOW TRUE PARENT_SCOPE)
    endif()
endfunction()

spillway_source(llama   ${SPILLWAY_LLAMA_TAG}   "${SPILLWAY_LLAMA_DIR}"   https://github.com/ggml-org/llama.cpp.git   LLAMA_SRC)
spillway_source(whisper ${SPILLWAY_WHISPER_TAG} "${SPILLWAY_WHISPER_DIR}" https://github.com/ggml-org/whisper.cpp.git WHISPER_SRC)

set(LLAMA_PREFIX   ${CMAKE_BINARY_DIR}/up/llama)
set(WHISPER_PREFIX ${CMAKE_BINARY_DIR}/up/whisper)
set(GGML_LIBS ggml ggml-cpu ggml-base)

macro(byproducts prefix main out)
    set(${out} ${prefix}/lib/lib${main}.a)
    foreach(l ${GGML_LIBS})
        list(APPEND ${out} ${prefix}/lib/lib${l}.a)
    endforeach()
endmacro()
byproducts(${LLAMA_PREFIX} llama LLAMA_LIBS)
byproducts(${WHISPER_PREFIX} whisper WHISPER_LIBS)

ExternalProject_Add(up_llama
    ${LLAMA_SRC}
    PREFIX ${LLAMA_PREFIX} INSTALL_DIR ${LLAMA_PREFIX}
    CMAKE_ARGS ${UPSTREAM_ARGS}
        -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_SERVER=OFF
        -DLLAMA_BUILD_COMMON=OFF -DLLAMA_BUILD_APP=OFF -DLLAMA_BUILD_UI=OFF -DLLAMA_CURL=OFF -DLLAMA_OPENSSL=OFF -DLLAMA_LLGUIDANCE=OFF
    BUILD_BYPRODUCTS ${LLAMA_LIBS}
    UPDATE_COMMAND "")

ExternalProject_Add(up_whisper
    ${WHISPER_SRC}
    PREFIX ${WHISPER_PREFIX} INSTALL_DIR ${WHISPER_PREFIX}
    CMAKE_ARGS ${UPSTREAM_ARGS}
        -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_EXAMPLES=OFF -DWHISPER_BUILD_SERVER=OFF -DWHISPER_CURL=OFF -DWHISPER_SDL2=OFF
    BUILD_BYPRODUCTS ${WHISPER_LIBS}
    UPDATE_COMMAND "")

if(NOT ANDROID)
    find_package(JNI REQUIRED)
endif()

function(spillway_jni target src upstream prefix libs)
    add_library(${target} SHARED ${src})
    add_dependencies(${target} ${upstream})
    target_include_directories(${target} PRIVATE ${prefix}/include ${JNI_INCLUDE_DIRS})
    target_compile_features(${target} PRIVATE cxx_std_17)
    target_compile_options(${target} PRIVATE -fvisibility=hidden -Wall -Wno-deprecated-declarations)
    target_link_libraries(${target} PRIVATE ${libs} Threads::Threads ${CMAKE_DL_LIBS})
    if(ANDROID)
        target_link_libraries(${target} PRIVATE log android)
        # 16 KB page-size compatibility (required for new Play uploads targeting Android 15+).
        target_link_options(${target} PRIVATE "-Wl,-z,max-page-size=16384")
    endif()
    target_link_options(${target} PRIVATE "-Wl,--exclude-libs,ALL" "-Wl,--gc-sections")
endfunction()

find_package(Threads REQUIRED)
spillway_jni(spillway_llama   llama_jni.cpp   up_llama   ${LLAMA_PREFIX}   "${LLAMA_LIBS}")
spillway_jni(spillway_whisper whisper_jni.cpp up_whisper ${WHISPER_PREFIX} "${WHISPER_LIBS}")
