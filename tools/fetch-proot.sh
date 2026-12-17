#!/usr/bin/env bash
# Refreshes app/src/main/jniLibs with Termux's builds of proot (GPL-2.0) and the two libraries it
# links (libtalloc LGPL-3.0, libandroid-shmem BSD-3-Clause).
#
# Android only lets an app execute files from its native library directory, and only packages files
# there that are named lib*.so. So each program is renamed, and proot's link to libtalloc.so.2 is
# pointed at the new name. Nothing else about the binaries is changed.
#
# Needs curl, ar, tar, sha256sum and patchelf (pip install patchelf).
set -euo pipefail
cd "$(dirname "$0")/.."

repo=https://packages.termux.dev/apt/termux-main
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

fetch() { # abi path sha256
    local deb="$work/$1-$(basename "$2")"
    curl -fsSL -o "$deb" "$repo/$2"
    echo "$3  $deb" | sha256sum -c - >&2
    mkdir -p "$work/$1"
    (cd "$work/$1" && ar x "$deb" data.tar.xz && tar -xJf data.tar.xz && rm data.tar.xz)
}

install_abi() { # abi
    local usr="$work/$1/data/data/com.termux/files/usr" out="app/src/main/jniLibs/$1"
    mkdir -p "$out"
    install -m755 "$usr/bin/proot" "$out/libproot.so"
    install -m755 "$usr/libexec/proot/loader" "$out/libproot_loader.so"
    install -m755 -T "$(readlink -f "$usr/lib/libtalloc.so.2")" "$out/libtalloc.so"
    install -m755 "$usr/lib/libandroid-shmem.so" "$out/libandroid-shmem.so"
    patchelf --replace-needed libtalloc.so.2 libtalloc.so --remove-rpath "$out/libproot.so"
    patchelf --set-soname libtalloc.so --remove-rpath "$out/libtalloc.so"
}

fetch arm64-v8a pool/main/p/proot/proot_5.1.107.105_aarch64.deb da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439
fetch arm64-v8a pool/main/libt/libtalloc/libtalloc_2.5.0_aarch64.deb 556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7
fetch arm64-v8a pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb 0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6
fetch x86_64 pool/main/p/proot/proot_5.1.107.105_x86_64.deb 34ffe5451db21351365202c4932b0713d668628c34aad4a04046fe2dacc9e388
fetch x86_64 pool/main/libt/libtalloc/libtalloc_2.5.0_x86_64.deb b8c6d95f20075dc1f9ec6573575b2444e8d526e48e0d8d6d5cf4e071e6e06530
fetch x86_64 pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_x86_64.deb ffa9e4c87467b158b148d0ff92dda796aa038276c2075af3269cdcdb06f25797
install_abi arm64-v8a
install_abi x86_64
ls -l app/src/main/jniLibs/*
