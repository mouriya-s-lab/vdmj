#!/bin/bash
set -euo pipefail
version=$1
out=$2
cd "$(dirname "$0")/../.."
roots=()
for module in vdmj annotations annotations2 cmd-plugins stdlib quickcheck smtlib; do
  roots+=("$PWD/$module/target/classes")
done
extra=$PWD/target/native
config=$extra/META-INF/native-image/vdmj
rm -rf "$extra"
mkdir -p "$config" "$(dirname "$out")"
echo "$version" > "$extra/vdmj.version"
python3 fork-features/release/reachability.py "$config/reachability-metadata.json" "$extra" "${roots[@]}"
march=()
[[ $(uname -m) != x86_64 ]] || march=(-march=compatibility)
native-image --no-fallback -O3 ${march[@]+"${march[@]}"} --gc=serial --parallelism=4 -J-Xmx3g -H:+UnlockExperimentalVMOptions -H:+AddAllCharsets \
  -cp "$(IFS=:; echo "$extra:${roots[*]}")" -o "$out" com.fujitsu.vdmj.plugins.VDMJ
