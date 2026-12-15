#!/bin/sh
# Build RimDroidDualBridge.dll (tools/rimworld17/dualbridge), the game side of the dual-screen UI on
# RimWorld 1.7, against the .NET 10 Android runtime pack that fetchDotnetRuntime unpacks. Built by CI
# into app/build/dualbridge/assets/dotnet/hooks (an assets folder of the dotnet engine), not kept in git.
# usage: build_dualbridge.sh [framework-dir]
# Roslyn: CSC_DLL (+ DOTNET) or CSC, as build_clrhooks.sh.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/../.." && pwd)
FW=${1:-$ROOT/app/build/dotnet/assets/dotnet/framework}
OUT=$ROOT/app/build/dualbridge/assets/dotnet/hooks
test -f "$FW/System.Private.CoreLib.dll" || { echo "no .NET framework in $FW (run fetchDotnetRuntime first)" >&2; exit 1; }
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
native() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }
REFS="$WORK/refs.rsp"
for f in "$FW"/*.dll; do printf '%s\n' "-r:\"$(native "$f")\"" >> "$REFS"; done
mkdir -p "$OUT"
set -- -nologo -noconfig -nostdlib+ -target:library -optimize+ -deterministic+ \
    "-out:$(native "$OUT/RimDroidDualBridge.dll")" "@$(native "$REFS")"
for f in "$HERE"/dualbridge/*.cs; do set -- "$@" "$(native "$f")"; done
if [ -n "${CSC_DLL:-}" ]; then
    "${DOTNET:-dotnet}" "$CSC_DLL" "$@"
else
    "${CSC:-csc}" "$@"
fi
echo "built $OUT/RimDroidDualBridge.dll"
