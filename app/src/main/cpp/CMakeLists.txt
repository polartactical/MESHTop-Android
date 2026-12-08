cmake_minimum_required(VERSION 3.22.1)
project(meshtop_companion LANGUAGES CXX)

add_library(meshtop_companion SHARED
    native_bridge.cpp
    upstream/core/companion.cpp
)

target_compile_features(meshtop_companion PRIVATE cxx_std_17)
target_include_directories(meshtop_companion PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/upstream/core)
target_compile_options(meshtop_companion PRIVATE -Wall -Wextra -Wno-unused-parameter)

find_library(log-lib log)
target_link_libraries(meshtop_companion ${log-lib})
