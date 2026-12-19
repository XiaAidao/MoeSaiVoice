cmake_minimum_required(VERSION 3.22.1)
project(moesaivoice_openjtalk C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

find_library(log-lib log)

set(OPEN_JTALK_HEADERS_DIR ${CMAKE_SOURCE_DIR}/open_jtalk/src)
include_directories(
    ${OPEN_JTALK_HEADERS_DIR}
    ${OPEN_JTALK_HEADERS_DIR}/mecab/src
    ${OPEN_JTALK_HEADERS_DIR}/text2mecab
    ${OPEN_JTALK_HEADERS_DIR}/mecab2njd
    ${OPEN_JTALK_HEADERS_DIR}/njd
    ${OPEN_JTALK_HEADERS_DIR}/njd_set_pronunciation
    ${OPEN_JTALK_HEADERS_DIR}/njd_set_digit
    ${OPEN_JTALK_HEADERS_DIR}/njd_set_accent_phrase
    ${OPEN_JTALK_HEADERS_DIR}/njd_set_accent_type
    ${OPEN_JTALK_HEADERS_DIR}/njd_set_long_vowel
    ${OPEN_JTALK_HEADERS_DIR}/njd_set_unvoiced_vowel
    ${OPEN_JTALK_HEADERS_DIR}/njd2jpcommon
    ${OPEN_JTALK_HEADERS_DIR}/jpcommon
)

add_library(libopenjtalk SHARED IMPORTED)
set_target_properties(libopenjtalk PROPERTIES
    IMPORTED_LOCATION ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libopenjtalk.so
)

add_library(openjtalk_wrapper SHARED openjtalk_wrapper.c)
set_target_properties(openjtalk_wrapper PROPERTIES OUTPUT_NAME "openjtalkjni")
target_link_libraries(openjtalk_wrapper libopenjtalk ${log-lib})


# HY-MT local translation engine (C++17, ARM64 supported).
include(FetchContent)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(HYMT_BUILD_APPS OFF CACHE BOOL "Do not build HY-MT command-line/server apps" FORCE)
set(HYMT_BUILD_PYTHON OFF CACHE BOOL "Do not build HY-MT Python bindings" FORCE)
set(HYMT_BUILD_TESTS OFF CACHE BOOL "Do not build HY-MT tests in Android app" FORCE)
FetchContent_Declare(
    hymt_cpp
    GIT_REPOSITORY https://github.com/touken928/hymt.cpp.git
    GIT_TAG c13c4ae5238c8ec603145359411947cf600cfd5c
    GIT_SUBMODULES_RECURSE TRUE
    GIT_SHALLOW FALSE
)
FetchContent_MakeAvailable(hymt_cpp)

add_library(moesai_hymt_jni SHARED hymt_jni.cpp)
target_link_libraries(moesai_hymt_jni PRIVATE hymt_core ${log-lib})
set_target_properties(moesai_hymt_jni PROPERTIES OUTPUT_NAME "moesai_hymt")
