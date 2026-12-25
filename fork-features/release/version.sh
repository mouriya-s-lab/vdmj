#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
base=$(sed -n 's:.*<revision>\(.*\)</revision>.*:\1:p' pom.xml)
base=${base%-SNAPSHOT}
[[ $base =~ ^[0-9]+(\.[0-9]+)+$ ]] || { echo "unexpected upstream version in pom.xml: $base" >&2; exit 1; }
released=$(git tag --points-at HEAD --list "*-fork.*")
[[ -z $released ]] || { echo "this commit is already released as $released" >&2; exit 1; }
last=$(git tag --list "$base-fork.*" | sed "s/^$base-fork\.//" | sort -n | tail -1)
echo "$base-fork.$((${last:-0} + 1))"
