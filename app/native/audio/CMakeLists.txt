# Einspila's audio core: one shared library with the C API (include/einspila_audio.h) and its JNI entry points.
# The libraries come as pinned release archives, checked by SHA-256, and are used as headers only.
cmake_minimum_required(VERSION 3.22)
project(einspila_audio CXX C)
if(POLICY CMP0135)  # 3.24+: extracted files get the extraction time (the NDK build uses 3.22)
    cmake_policy(SET CMP0135 NEW)
endif()
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

include(FetchContent)
set(FETCHCONTENT_QUIET ON)
# SOURCE_SUBDIR points at no CMakeLists.txt: only the files are fetched, nothing of theirs is built.
FetchContent_Declare(miniaudio URL https://github.com/mackron/miniaudio/archive/refs/tags/0.11.26.tar.gz
    URL_HASH SHA256=838ba55a21c9142adf7b76bdc4351e5cd8b7ae128f46b25ec25f94ae9969c600 SOURCE_SUBDIR none)  # MIT-0 / public domain
FetchContent_Declare(stretch URL https://github.com/Signalsmith-Audio/signalsmith-stretch/archive/refs/tags/1.4.0.tar.gz
    URL_HASH SHA256=077235709ecf2a358545e3ca7bdf32859f70f5c9afb4493e078bd753c9aff284 SOURCE_SUBDIR none)  # MIT
FetchContent_Declare(linear URL https://github.com/Signalsmith-Audio/linear/archive/refs/tags/0.6.4.tar.gz
    URL_HASH SHA256=2cb10d84b96c626255ab46c4aa4c80f64ae532be487063cff6a08903c1445a56 SOURCE_SUBDIR none)  # MIT
FetchContent_MakeAvailable(miniaudio stretch linear)

if(IOS)  # linked into the Xcode app with the Kotlin framework (../ios)
    add_library(einspila_audio STATIC src/engine.cpp)
    target_compile_options(einspila_audio PRIVATE -x objective-c++)  # miniaudio sets the audio session through AVFoundation
else()
    add_library(einspila_audio SHARED src/engine.cpp)
endif()
target_include_directories(einspila_audio PRIVATE include ${miniaudio_SOURCE_DIR} ${stretch_SOURCE_DIR}/include ${linear_SOURCE_DIR}/include)
if(ANDROID)  # the NDK's sysroot has jni.h
    target_sources(einspila_audio PRIVATE src/jni.cpp)
    target_link_libraries(einspila_audio PRIVATE log OpenSLES)
elseif(NOT IOS)
    find_package(JNI REQUIRED COMPONENTS JVM)
    target_sources(einspila_audio PRIVATE src/jni.cpp)
    target_include_directories(einspila_audio PRIVATE ${JNI_INCLUDE_DIRS})
endif()
if(WIN32)
    target_compile_definitions(einspila_audio PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)  # windows.h, through miniaudio too
endif()
if(MSVC)
    target_compile_options(einspila_audio PRIVATE /O2 /fp:fast /EHsc)
else()
    target_compile_options(einspila_audio PRIVATE -O3 -ffast-math)
    find_package(Threads REQUIRED)
    target_link_libraries(einspila_audio PRIVATE Threads::Threads ${CMAKE_DL_LIBS})
endif()
if(APPLE)
    target_link_libraries(einspila_audio PRIVATE "-framework CoreAudio" "-framework AudioToolbox" "-framework CoreFoundation")
endif()

# A small check without a device: peaks of a generated WAV (ctest)
add_executable(einspila_audio_check tests/check.cpp)
target_include_directories(einspila_audio_check PRIVATE include)
target_link_libraries(einspila_audio_check PRIVATE einspila_audio)
enable_testing()
add_test(NAME peaks COMMAND einspila_audio_check)
