cmake_minimum_required(VERSION 3.22.1)
project(termux C)
set(CMAKE_C_STANDARD 11)
add_library(termux SHARED termux.c)
target_compile_options(termux PRIVATE -Wall -Wextra -Os -fno-stack-protector)
# 16 KB page size support (Android 15+); also set via ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES.
target_link_options(termux PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
