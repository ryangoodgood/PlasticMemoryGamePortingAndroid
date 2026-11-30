cmake_minimum_required(VERSION 3.22.1)
project(atrac9dec CXX)

set(FFMPEG_DIR ${CMAKE_SOURCE_DIR}/ffmpeg/${ANDROID_ABI})

add_library(avcodec STATIC IMPORTED)
set_target_properties(avcodec PROPERTIES IMPORTED_LOCATION ${FFMPEG_DIR}/lib/libavcodec.a)
add_library(avutil STATIC IMPORTED)
set_target_properties(avutil PROPERTIES IMPORTED_LOCATION ${FFMPEG_DIR}/lib/libavutil.a)

add_library(atrac9dec SHARED atrac9_jni.cpp)
target_include_directories(atrac9dec PRIVATE ${CMAKE_SOURCE_DIR}/ffmpeg/include)
target_link_libraries(atrac9dec
    -Wl,--start-group avcodec avutil -Wl,--end-group
    android log z m dl)
target_compile_options(atrac9dec PRIVATE -O2 -fPIC)
