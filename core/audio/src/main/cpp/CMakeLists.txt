cmake_minimum_required(VERSION 3.22.1)
project(keysaudio LANGUAGES CXX)

find_package(oboe REQUIRED CONFIG)

add_library(keysaudio SHARED
        AudioEngine.cpp
        Metronome.cpp
        ModalPiano.cpp
        TinySoundFont.cpp
        jni_bridge.cpp)

target_include_directories(keysaudio PRIVATE ${CMAKE_CURRENT_SOURCE_DIR} ${CMAKE_CURRENT_SOURCE_DIR}/third_party)
target_compile_options(keysaudio PRIVATE -Wall -Wextra -Wno-unused-parameter -O3 -ffast-math)
target_link_libraries(keysaudio PRIVATE oboe::oboe log android)
# 16 KB page alignment (Android 15+ devices).
target_link_options(keysaudio PRIVATE "-Wl,-z,max-page-size=16384")
