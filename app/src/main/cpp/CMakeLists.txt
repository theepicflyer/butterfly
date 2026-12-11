# The language model runtime (lm.c), for the app. Unit tests build the same sources for the
# desktop with app/build.gradle.kts's buildHostLm task.
cmake_minimum_required(VERSION 3.22.1)
project(butterflylm C)

add_library(butterflylm SHARED lm.c lm_dot.c lm_jni.c)
# No fused multiply-adds: the plain and dot-product kernels must add up in the same order.
target_compile_options(butterflylm PRIVATE -O2 -ffp-contract=off -fvisibility=hidden -Wall)
if(CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64")
  set_source_files_properties(lm_dot.c PROPERTIES COMPILE_OPTIONS "-march=armv8.2-a+dotprod")
endif()
target_link_libraries(butterflylm m)
# 16 KB pages (Android 15+ devices may use them).
target_link_options(butterflylm PRIVATE "-Wl,-z,max-page-size=16384")
