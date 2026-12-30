cmake_minimum_required(VERSION 3.22.1)
project(sultan-llama LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(LLAMA_CPP_COMMIT 7b923e60af99239b876f33c192b736623ab573cf)  # release v1.2.0

set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)  # the Jinja engine that renders each model's own chat template
foreach(option LLAMA_SUBPROCESS LLAMA_BUILD_TESTS LLAMA_BUILD_TOOLS LLAMA_BUILD_EXAMPLES LLAMA_BUILD_SERVER LLAMA_BUILD_APP
        LLAMA_OPENSSL GGML_NATIVE GGML_LLAMAFILE GGML_OPENMP)
    set(${option} OFF CACHE BOOL "" FORCE)
endforeach()
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # One CPU library per instruction-set level; the best one for the phone is picked at run time.
    set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
endif()

# LLAMA_CPP_DIR may point at an existing checkout for offline builds.
if(NOT LLAMA_CPP_DIR)
    include(FetchContent)
    FetchContent_Declare(llama_cpp GIT_REPOSITORY https://github.com/ggml-org/llama.cpp GIT_TAG ${LLAMA_CPP_COMMIT})
    FetchContent_GetProperties(llama_cpp)
    if(NOT llama_cpp_POPULATED)
        FetchContent_Populate(llama_cpp)
    endif()
    set(LLAMA_CPP_DIR ${llama_cpp_SOURCE_DIR})
endif()
add_subdirectory(${LLAMA_CPP_DIR} llama.cpp)

add_library(sultan-llama SHARED bridge.cpp)
target_link_libraries(sultan-llama PRIVATE llama-common llama ggml)
if(ANDROID)
    target_link_libraries(sultan-llama PRIVATE log)
    target_link_options(sultan-llama PRIVATE "-Wl,-z,max-page-size=16384")
else()
    find_package(JNI REQUIRED)
    target_include_directories(sultan-llama PRIVATE ${JNI_INCLUDE_DIRS})
endif()
