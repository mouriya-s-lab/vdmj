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
case $(uname -sm) in
  "Darwin arm64") portable=-H:NativeLinkerOption=-mmacosx-version-min=11.0 ;;
  Linux*) portable=-march=compatibility ;;
  *) echo "unsupported platform: $(uname -sm)" >&2; exit 1 ;;
esac
native-image --no-fallback -O3 --gc=serial --parallelism=4 -J-Xmx3g -H:+UnlockExperimentalVMOptions "$portable" -H:+AddAllCharsets \
  -cp "$(IFS=:; echo "$extra:${roots[*]}")" -o "$out" com.fujitsu.vdmj.plugins.VDMJ
