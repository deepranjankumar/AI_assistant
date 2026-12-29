# Native AI engine: llama.cpp (language model, embeddings) and whisper.cpp (speech-to-text),
# each behind a small JNI library.
#
# The same file builds for Android (through the app's Gradle build) and for the desktop JVM
# (through scripts/build-native-host.*), so laptop tests exercise the same code as the phone.
cmake_minimum_required(VERSION 3.22)
project(deepranjan_engine LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE Release)
endif()

set(THIRD_PARTY ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party)

# ---- llama.cpp ---------------------------------------------------------------------------------
set(LLAMA_BUILD_COMMON   ON  CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP      OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL        OFF CACHE BOOL "" FORCE)   # no TLS stack: the engine never talks to a network
set(LLAMA_CURL           OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP          OFF CACHE BOOL "" FORCE)   # ggml's own thread pool; no OpenMP runtime to ship

if(ANDROID)
    # The CPU backend is built once per instruction-set level and the best one the phone supports
    # is loaded at run time, so one APK is both safe on older cores and fast on newer ones.
    set(BUILD_SHARED_LIBS     ON  CACHE BOOL "" FORCE)
    set(GGML_NATIVE           OFF CACHE BOOL "" FORCE)
    set(GGML_BACKEND_DL       ON  CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON  CACHE BOOL "" FORCE)
    set(GGML_LLAMAFILE        OFF CACHE BOOL "" FORCE)
else()
    # Desktop: everything linked statically into the two JNI libraries, tuned for this machine.
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(GGML_NATIVE       ON  CACHE BOOL "" FORCE)
endif()

add_subdirectory(${THIRD_PARTY}/llama.cpp llama.cpp)

# ---- whisper.cpp (reuses the ggml target defined by llama.cpp) --------------------------------------
set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
add_subdirectory(${THIRD_PARTY}/whisper.cpp whisper.cpp)

if(ANDROID AND ANDROID_ABI STREQUAL "x86_64")
    # x86_64 Android is only ever an emulator (phones are arm64). Under the emulator's software CPU
    # mode, a vectorised loop in whisper.cpp's audio pre-processing faults: the instruction reads
    # 8 bytes on a real processor but the emulated one reads 16, past the end of the buffer.
    # Turning auto-vectorisation off for this one target on this one ABI avoids it.
    target_compile_options(whisper PRIVATE -fno-vectorize -fno-slp-vectorize)
endif()

# ---- JNI libraries ------------------------------------------------------------------------------
add_library(deepranjan_llm SHARED llm_jni.cpp)
target_include_directories(deepranjan_llm PRIVATE
        ${THIRD_PARTY}/llama.cpp/common
        ${THIRD_PARTY}/llama.cpp/include
        ${THIRD_PARTY}/llama.cpp/ggml/include)
target_link_libraries(deepranjan_llm PRIVATE llama-common llama)

add_library(deepranjan_stt SHARED stt_jni.cpp)
target_include_directories(deepranjan_stt PRIVATE
        ${THIRD_PARTY}/whisper.cpp/include
        ${THIRD_PARTY}/llama.cpp/ggml/include)
target_link_libraries(deepranjan_stt PRIVATE whisper)

if(ANDROID)
    target_link_libraries(deepranjan_llm PRIVATE log)
    target_link_libraries(deepranjan_stt PRIVATE log)
else()
    find_package(JNI REQUIRED)
    target_include_directories(deepranjan_llm PRIVATE ${JNI_INCLUDE_DIRS})
    target_include_directories(deepranjan_stt PRIVATE ${JNI_INCLUDE_DIRS})
    if(UNIX AND NOT APPLE)
        # Each library carries its own static copy of ggml; keep their symbols from mixing.
        target_link_options(deepranjan_llm PRIVATE -Wl,-Bsymbolic)
        target_link_options(deepranjan_stt PRIVATE -Wl,-Bsymbolic)
    endif()
endif()
