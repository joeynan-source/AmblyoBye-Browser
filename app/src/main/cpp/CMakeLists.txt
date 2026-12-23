cmake_minimum_required(VERSION 3.22.1)
project(amblyobye_vr LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_package(OpenXR REQUIRED CONFIG)

add_library(amblyobye_vr SHARED
    native_vr_engine.cpp
)

target_include_directories(amblyobye_vr PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}
)

target_link_libraries(amblyobye_vr
    OpenXR::openxr_loader
    EGL
    GLESv3
    android
    log
    m
)
