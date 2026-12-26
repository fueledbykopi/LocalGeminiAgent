cmake_minimum_required(VERSION 3.22.1)
project(localgemini_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_library(log-lib log)

set(LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama.cpp")
set(SD_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/stable-diffusion.cpp")

set(EXTRA_LIBS "")
set(EXTRA_DEFS "")

# Optional real llama.cpp integration (cloned automatically by CI or setup script)
if(EXISTS "${LLAMA_DIR}/CMakeLists.txt")
    message(STATUS "Found llama.cpp at ${LLAMA_DIR}")
    set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    add_subdirectory("${LLAMA_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama_build")
    list(APPEND EXTRA_LIBS llama)
    list(APPEND EXTRA_DEFS HAVE_LLAMA_CPP=1)
else()
    message(STATUS "llama.cpp not found in third_party/llama.cpp - building with stub fallback")
    list(APPEND EXTRA_DEFS HAVE_LLAMA_CPP=0)
endif()

# Optional real stable-diffusion.cpp integration
if(EXISTS "${SD_DIR}/CMakeLists.txt")
    message(STATUS "Found stable-diffusion.cpp at ${SD_DIR}")
    set(SD_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(SD_BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(SD_USE_UPSTREAM_GGML ON CACHE BOOL "" FORCE)
    add_subdirectory("${SD_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/sd_build")
    list(APPEND EXTRA_LIBS stable-diffusion)
    list(APPEND EXTRA_DEFS HAVE_SD_CPP=1)
else()
    message(STATUS "stable-diffusion.cpp not found in third_party/stable-diffusion.cpp - building with stub fallback")
    list(APPEND EXTRA_DEFS HAVE_SD_CPP=0)
endif()

add_library(localgemini_native SHARED
    llama_jni.cpp
    sd_jni.cpp
)

target_compile_definitions(localgemini_native PRIVATE ${EXTRA_DEFS})
target_link_libraries(localgemini_native PRIVATE ${log-lib} ${EXTRA_LIBS})
