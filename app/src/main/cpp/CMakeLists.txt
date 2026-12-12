cmake_minimum_required(VERSION 3.22.1)
project(moesaivoice_openjtalk C)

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
