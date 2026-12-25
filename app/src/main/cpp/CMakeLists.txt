cmake_minimum_required(VERSION 3.22.1)
project(zimujun_llama LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LLAMA_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/third_party/llama.cpp")

if(EXISTS "${LLAMA_CPP_DIR}/CMakeLists.txt")
    message(STATUS "Building zimujun_llama with llama.cpp at ${LLAMA_CPP_DIR}")

    # 仅编译手机端 CPU 静态推理核心，大幅缩短编译耗时并控制 APK 体积
    set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
    set(LLAMA_BUILD_UI OFF CACHE BOOL "" FORCE)
    set(LLAMA_USE_PREBUILT_UI OFF CACHE BOOL "" FORCE)
    set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
    set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
    set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
    set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

    # 针对第五代骁龙 8 至尊版 / 现代 arm64-v8a 启用 dotprod 优化
    if(ANDROID_ABI STREQUAL "arm64-v8a")
        set(CMAKE_C_FLAGS "${CMAKE_C_FLAGS} -O3 -march=armv8.2-a+dotprod")
        set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O3 -march=armv8.2-a+dotprod")
    endif()

    add_subdirectory("${LLAMA_CPP_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama_build" EXCLUDE_FROM_ALL)

    add_library(zimujun_llama SHARED llama_jni.cpp)
    target_include_directories(zimujun_llama PRIVATE
        "${LLAMA_CPP_DIR}/include"
        "${LLAMA_CPP_DIR}/ggml/include"
    )
    target_compile_definitions(zimujun_llama PRIVATE ZIMUJUN_HAS_LLAMA=1)
    target_link_libraries(zimujun_llama PRIVATE
        llama
        ggml
        log
        android
    )
else()
    message(WARNING "llama.cpp source not found at ${LLAMA_CPP_DIR}; compiling stub zimujun_llama.")
    add_library(zimujun_llama SHARED llama_jni.cpp)
    target_compile_definitions(zimujun_llama PRIVATE ZIMUJUN_HAS_LLAMA=0)
    target_link_libraries(zimujun_llama PRIVATE log android)
endif()
