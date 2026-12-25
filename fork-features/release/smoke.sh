#!/bin/bash
set -euo pipefail
version=$1
binary=$2
specs=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
cd "$work"

run() {
  env -i "$binary" "$@" < /dev/null
}

expect() {
  local wanted=$1
  shift
  local output
  output=$(run "$@") || { echo "$output"; echo "failed: $*"; exit 1; }
  [[ $output == *"$wanted"* ]] || { echo "$output"; echo "expected '$wanted' from: $*"; exit 1; }
  echo "ok: $*"
}

cat > lib.vdmsl <<'EOF'
module T
imports from IO all, from MATH all
exports all
definitions
functions
  f: nat -> nat
  f(n) ==
    -- @Printf("traced %s\n", n);
    n + 1;
operations
  run: () ==> real
  run() == (IO`println(f(1)); return MATH`sqrt(16))
end T
EOF

expect "VDMJ version = $version" -v
expect "traced 1" -vdmsl -annotations -e 'T`run()' lib.vdmsl IO.vdmsl MATH.vdmsl
expect "4.0" -vdmsl -e 'T`run()' lib.vdmsl IO.vdmsl MATH.vdmsl
expect "Generated" -vdmpp -p "$specs/vdmj/src/test/resources/pogtest/pog.vdmpp"
expect "PROVABLE by direct" -vdmsl -cmd "qc" "$specs/quickcheck/src/test/resources/qctest/qctest.vdmsl"
