cmake_minimum_required(VERSION 3.22.1)
project(fujimonitor C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

set(VENDOR ${CMAKE_CURRENT_SOURCE_DIR}/vendor)

# ---- libpict / camlib (Apache-2.0), only the PTP/IP-over-USB transport parts ----
add_library(pict STATIC
    ${VENDOR}/libpict/src/operations.c
    ${VENDOR}/libpict/src/packet.c
    ${VENDOR}/libpict/src/enums.c
    ${VENDOR}/libpict/src/data.c
    ${VENDOR}/libpict/src/enum_dump.c
    ${VENDOR}/libpict/src/lib.c
    ${VENDOR}/libpict/src/canon.c
    ${VENDOR}/libpict/src/liveview.c
    ${VENDOR}/libpict/src/ml.c
    ${VENDOR}/libpict/src/conv.c
    ${VENDOR}/libpict/src/generic.c
    ${VENDOR}/libpict/src/transport.c
    ${VENDOR}/libpict/src/ip.c
    ${VENDOR}/libpict/src/no_usb.c
)
target_include_directories(pict PUBLIC ${VENDOR}/libpict/src)
target_compile_options(pict PRIVATE -Wno-everything)

# ---- libfuji (MIT) ----
add_library(fuji STATIC
    ${VENDOR}/libfuji/fuji.c
    ${VENDOR}/libfuji/data.c
    ${VENDOR}/libfuji/exif.c
)
target_include_directories(fuji PUBLIC ${VENDOR}/libfuji)
target_link_libraries(fuji PUBLIC pict)
target_compile_options(fuji PRIVATE -Wno-everything)

# ---- JNI bridge ----
add_library(fujimonitor SHARED native-lib.c)
target_link_libraries(fujimonitor PRIVATE fuji pict)
find_library(log-lib log)
find_library(android-lib android)
target_link_libraries(fujimonitor PRIVATE ${log-lib} ${android-lib})
