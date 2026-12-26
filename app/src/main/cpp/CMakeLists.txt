cmake_minimum_required(VERSION 3.10.2)
project("native-audio")

set(CMAKE_CXX_STANDARD 14)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(CMAKE_SHARED_LINKER_FLAGS "${CMAKE_SHARED_LINKER_FLAGS} -Wl,-z,max-page-size=16384")

set(LIBUSB_INCLUDE_DIR ${CMAKE_SOURCE_DIR}/include/libusb-1.0)
set(TAGLIB_INCLUDE_DIR ${CMAKE_SOURCE_DIR}/include/taglib)
set(FFMPEG_INCLUDE_DIR ${CMAKE_SOURCE_DIR}/include/ffmpeg)
set(EBUR128_DIR ${CMAKE_SOURCE_DIR}/third_party/libebur128)

set(PREBUILT_DIR ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI})

set(AVCODEC_LIB ${PREBUILT_DIR}/libavcodec.so)
set(AVFORMAT_LIB ${PREBUILT_DIR}/libavformat.so)
set(AVUTIL_LIB ${PREBUILT_DIR}/libavutil.so)
set(SWRESAMPLE_LIB ${PREBUILT_DIR}/libswresample.so)
set(AVFILTER_LIB ${PREBUILT_DIR}/libavfilter.so)
set(LIBUSB_LIB ${PREBUILT_DIR}/libusb-1.0.so)
set(TAGLIB_LIB ${PREBUILT_DIR}/libtag.so)

if(NOT EXISTS ${AVCODEC_LIB})
    message(FATAL_ERROR "libavcodec.so not found at: ${AVCODEC_LIB}")
endif()
if(NOT EXISTS ${AVFORMAT_LIB})
    message(FATAL_ERROR "libavformat.so not found at: ${AVFORMAT_LIB}")
endif()
if(NOT EXISTS ${AVUTIL_LIB})
    message(FATAL_ERROR "libavutil.so not found at: ${AVUTIL_LIB}")
endif()
if(NOT EXISTS ${SWRESAMPLE_LIB})
    message(FATAL_ERROR "libswresample.so not found at: ${SWRESAMPLE_LIB}")
endif()
if(NOT EXISTS ${AVFILTER_LIB})
    message(FATAL_ERROR "libavfilter.so not found at: ${AVFILTER_LIB}")
endif()
if(NOT EXISTS ${LIBUSB_LIB})
    message(FATAL_ERROR "libusb-1.0.so not found at: ${LIBUSB_LIB}")
endif()
if(NOT EXISTS ${TAGLIB_LIB})
    message(FATAL_ERROR "libtag.so not found at: ${TAGLIB_LIB}")
endif()

add_library(native-audio SHARED
        native-lib.cpp
        AudioDecoder.cpp
        AudioOutput.cpp
        AudioFilter.cpp
        DspChain.cpp
        AudioMetadata.cpp
        ReplayGainAnalyzer.cpp
        UsbAudioDriver.cpp
        StreamBridgeJni.cpp
        third_party/libebur128/ebur128.c)

target_include_directories(native-audio PRIVATE
        ${LIBUSB_INCLUDE_DIR}
        ${FFMPEG_INCLUDE_DIR}
        ${CMAKE_CURRENT_SOURCE_DIR}
        ${TAGLIB_INCLUDE_DIR}
        ${EBUR128_DIR}/queue
        ${EBUR128_DIR})

target_link_options(native-audio PRIVATE "-Wl,-z,max-page-size=16384")

find_library(log-lib log)
find_library(aaudio-lib aaudio)

target_link_libraries(native-audio
        ${AVCODEC_LIB}
        ${AVFORMAT_LIB}
        ${AVUTIL_LIB}
        ${SWRESAMPLE_LIB}
        ${AVFILTER_LIB}
        ${LIBUSB_LIB}
        ${TAGLIB_LIB}
        ${aaudio-lib}
        android
        dl
        ${log-lib})