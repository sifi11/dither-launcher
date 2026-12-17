#!/bin/bash
# Node.js 24 LTS from nodejs.org, checked against its published SHA-256 sums.
set -euo pipefail
case "$(uname -m)" in
    aarch64) arch=arm64 ;;
    x86_64) arch=x64 ;;
    *) echo "No Node.js build for $(uname -m)" >&2; exit 1 ;;
esac
base=https://nodejs.org/dist/latest-v24.x
sums=$(curl -fsSL "$base/SHASUMS256.txt")
line=$(grep -E " node-v[0-9.]+-linux-$arch\.tar\.xz$" <<<"$sums")
file=${line##* }
if [[ -x /usr/local/bin/node && "$(/usr/local/bin/node --version)" == "$(sed -E 's/node-(v[0-9.]+)-.*/\1/' <<<"$file")" ]]; then
    echo "Node.js $(/usr/local/bin/node --version) is current"
    exit 0
fi
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
echo "Downloading $file"
curl -fSL --progress-bar -o "$tmp/$file" "$base/$file"
(cd "$tmp" && sha256sum -c - <<<"$line")
tar -xJf "$tmp/$file" -C /usr/local --strip-components=1 --no-same-owner \
    --exclude='*/include' --exclude='*/share/doc' --exclude='CHANGELOG.md' --exclude='README.md' --exclude='LICENSE'
echo "Node.js $(/usr/local/bin/node --version), npm $(/usr/local/bin/npm --version)"
