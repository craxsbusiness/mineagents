cmake_minimum_required(VERSION 3.22.1)
project(rajma-core CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

option(BUILD_LIBGIT2 "Build the optional libgit2 JNI bridge (requires vendored libgit2)" OFF)

add_library(rajma-core SHARED pty_jni.cpp)
target_link_libraries(rajma-core PRIVATE log)
target_compile_options(rajma-core PRIVATE -Wall -Wextra -O2)

if(BUILD_LIBGIT2)
    # libgit2 must be prebuilt for the target ABI (scripts/fetch-libgit2.sh).
    # Expected layout: cpp/libgit2/include + cpp/libgit2/lib/libgit2.a
    if(NOT EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/libgit2/lib/libgit2.a")
        message(FATAL_ERROR "libgit2 not vendored. Run scripts/fetch-libgit2.sh first, or build with -DBUILD_LIBGIT2=OFF.")
    endif()
    target_sources(rajma-core PRIVATE git_jni.cpp)
    target_include_directories(rajma-core PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/libgit2/include)
    target_link_libraries(rajma-core PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/libgit2/lib/libgit2.a)
    target_compile_definitions(rajma-core PRIVATE RAJMA_WITH_LIBGIT2=1)
endif()