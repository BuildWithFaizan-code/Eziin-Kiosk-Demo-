cmake_minimum_required(VERSION 3.22.1)
project(ezinn_hal LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(ezinn_hal SHARED
    serial_port.cpp
    k750_protocol.cpp
    crt603_ccid.cpp
    masung_escpos.cpp
    mrz_parser.cpp
    card_crypto.cpp
    ezinn_jni_bridge.cpp
)

find_library(log-lib log)
find_library(android-lib android)

target_link_libraries(ezinn_hal
    ${log-lib}
    ${android-lib}
)
