cmake_minimum_required(VERSION 3.22)
project(inbox LANGUAGES C CXX)

# Link the CPU backend into the JNI library. Android must not inherit the build
# machine's CPU features or require any optional ARM instruction extensions.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
add_compile_options($<$<COMPILE_LANGUAGE:CXX>:-fexceptions>)
foreach(flag BUILD_SHARED_LIBS WHISPER_BUILD_IS_DEV WHISPER_BUILD_EXAMPLES WHISPER_BUILD_TESTS
             WHISPER_BUILD_SERVER GGML_NATIVE GGML_OPENMP GGML_METAL GGML_BLAS
             GGML_ACCELERATE GGML_CCACHE GGML_BACKEND_DL GGML_CPU_KLEIDIAI)
    set(${flag} OFF CACHE BOOL "" FORCE)
endforeach()
if(ANDROID)
    set(GGML_CPU_ARM_ARCH "armv8-a" CACHE STRING "" FORCE)
    # Assertion messages retain __FILE__ even when ELF symbols are stripped.
    # Give source files stable names without exposing the builder's local paths.
    add_compile_options(
        "-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=capture"
        "-ffile-prefix-map=${WHISPER_SRC}=whisper.cpp"
        "-ffile-prefix-map=${CMAKE_CURRENT_BINARY_DIR}=build"
        "-ffile-prefix-map=${CMAKE_ANDROID_NDK}=ndk"
    )
endif()
add_subdirectory("${WHISPER_SRC}" whisper EXCLUDE_FROM_ALL)

add_library(inbox SHARED inbox.cpp)
target_link_libraries(inbox PRIVATE whisper)
if(ANDROID)
    target_link_libraries(inbox PRIVATE log android)
    target_link_options(inbox PRIVATE -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL -Wl,--strip-all)
else()
    target_include_directories(inbox PRIVATE "${JAVA_HEADERS}" "${JAVA_HEADERS}/darwin")
endif()
