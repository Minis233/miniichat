cmake_minimum_required(VERSION 3.22.1)
project(llama_jni LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# llama.cpp is fetched at configure time (pinned tag) and linked statically into libllama_jni.so.
# It brings its own ggml; that copy is hidden inside this library (--exclude-libs), so it cannot
# clash with the ggml inside libwhisper_jni*.so.
include(FetchContent)
set(LLAMA_CPP_TAG "b13438" CACHE STRING "llama.cpp git tag")

set(BUILD_SHARED_LIBS      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS      OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES   OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP        OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL          OFF CACHE BOOL "" FORCE)
set(LLAMA_ALL_WARNINGS     OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE            OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP            OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE         OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS       OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES    OFF CACHE BOOL "" FORCE)

if (DEFINED LLAMA_CPP_SOURCE_DIR AND EXISTS "${LLAMA_CPP_SOURCE_DIR}/CMakeLists.txt")
    # Offline / host builds: -DLLAMA_CPP_SOURCE_DIR=/path/to/llama.cpp
    add_subdirectory(${LLAMA_CPP_SOURCE_DIR} llama_build)
else()
    FetchContent_Declare(
        llama
        GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
        GIT_TAG        ${LLAMA_CPP_TAG}
        GIT_SHALLOW    TRUE
    )
    FetchContent_MakeAvailable(llama)
endif()

add_library(llama_jni SHARED llama_jni.cpp)
target_compile_options(llama_jni PRIVATE -O3)

if (ANDROID)
    find_library(LOG_LIB log)
    target_link_libraries(llama_jni PRIVATE llama ${LOG_LIB} android)
    target_link_options(llama_jni PRIVATE "-Wl,--exclude-libs,ALL")
else()
    # Host build (compile check only)
    find_package(JNI REQUIRED)
    target_include_directories(llama_jni PRIVATE ${JNI_INCLUDE_DIRS})
    target_link_libraries(llama_jni PRIVATE llama)
endif()
