#!/bin/sh
# Builds the Windows app (which is also its own setup program) on a Mac with cargo-xwin.
# Build paths are replaced so the .exe does not carry this machine's folder names.
set -e
cd "$(dirname "$0")"
ROOT="$(cd .. && pwd)"
US=$(printf '\037')
export CARGO_ENCODED_RUSTFLAGS="-C${US}target-feature=+crt-static${US}--remap-path-prefix=$HOME=/build${US}--remap-path-prefix=$ROOT=/airfiber"
cargo xwin build --release --target x86_64-pc-windows-msvc
mkdir -p ../dist
cp target/x86_64-pc-windows-msvc/release/airfiber.exe ../dist/AirFiber_Setup.exe
echo "built ../dist/AirFiber_Setup.exe"
