#!/usr/bin/env bash
# The gate of this backend. backends/operaton-dmn/test/check.sh [<another folder of cases, from the repository root> ...]
#
# It builds the backend with its unit tests, starts an Operaton of its own in docker and removes it again, installs the
# pinned edge-rule-engine, and then holds:
#   1. every golden and red case, and the backend's own, plays on both engines with its expected outcome. A
#      document that is refused stands in `not-played.txt` with its code: one that starts or stops playing, or changes
#      its code, fails by name (replay.py --expect). Another folder is played too, but what is refused there is only counted;
#   2. random cases over every document that plays give the end state of the reference interpreter (differential.py);
#   3. a wrong expected value and an altered input are reported: a check that cannot fail holds nothing.
# Needs docker, node, java 21, maven and the OCaml toolchain of scripts/check-oracle.sh; without one of them it fails.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
cd "$here/../../.."
for zone in "$@"; do [ -d "$zone" ] || { echo "operaton-dmn: FAIL: no folder $zone" >&2; exit 2; }; done
OPERATON_IMAGE=operaton/operaton:2.1.5
CASES=5 # random cases per document; more with differential.py itself
if ! command -v dune >/dev/null && command -v opam >/dev/null; then eval "$(opam env)"; fi
for tool in docker node npm java mvn python3 dune; do
  command -v $tool >/dev/null || { echo "operaton-dmn: FAIL: $tool is missing" >&2; exit 2; }
done
work=$(mktemp -d)
container=
finish() { [ -z "$container" ] || docker rm -f "$container" >/dev/null; rm -rf "$work"; }
trap finish EXIT
trap 'exit 130' INT TERM

container=$(docker run -d -p 127.0.0.1::8080 $OPERATON_IMAGE)
OPERATON=http://$(docker port "$container" 8080/tcp | head -n 1)/engine-rest
. scripts/lib/ocaml-build.sh
ensure_ocaml
(cd backends/operaton-dmn && rm -rf target && mvn -o -q package)
[ -d "$here/engine/node_modules" ] && [ "$here/engine/node_modules/.package-lock.json" -nt "$here/engine/package-lock.json" ] || (cd "$here/engine" && npm ci --ignore-scripts --silent)
BACKEND=$(ls "$PWD"/backends/operaton-dmn/target/uchar-operaton-dmn-backend-*-shaded.jar)
EDGE_ENGINE=$here/engine PYTHONDONTWRITEBYTECODE=1
export OPERATON BACKEND EDGE_ENGINE PYTHONDONTWRITEBYTECODE
for i in $(seq 90); do
  curl -sf "$OPERATON/engine" >/dev/null && break
  [ "$i" -lt 90 ] || { echo "operaton-dmn: FAIL: Operaton did not start" >&2; exit 1; }
  sleep 1
done

fail=0
names=() pids=()
start() { names+=("$1"); shift; "$@" >"$work/${#names[@]}" 2>&1 & pids+=($!); }
collect() { # the expected exit code, then the results in the order of the starts
  for i in "${!pids[@]}"; do
    rc=0; wait "${pids[$i]}" || rc=$?
    # a script that crashes exits with 1 as well, and has reported nothing
    if [ "$rc" = 1 ] && ! grep -qE 'failed [1-9]|[1-9][0-9]* different|^MOVED' "$work/$((i + 1))"; then rc=crash; fi
    if [ "$rc" = "$1" ]; then echo "ok   ${names[$i]}"; else echo "FAIL ${names[$i]} (exit $rc, expected $1)"; fail=1; fi
    if [ "$rc" != "$1" ]; then cut -c1-600 "$work/$((i + 1))" | head -n 60; else grep -E 'played|documents;' "$work/$((i + 1))" | sed 's/^/     /' || true; fi
  done
  names=() pids=()
}

own=backends/operaton-dmn
for zone in corpus/golden corpus/red $own/test/golden $own/test/red $own/example; do
  start "replay $zone" python3 "$here/replay.py" --expect "$here/not-played.txt" "$zone"
done
for zone in "$@"; do start "replay $zone" python3 "$here/replay.py" "$zone"; done
collect 0

find corpus/golden "$@" $own/test/golden $own/example -name ir.json | sort >"$work/all"
for part in 1 2 3 4; do
  start "random cases, part $part of 4" python3 "$here/differential.py" --cases $CASES $(awk "NR % 4 == $part % 4" "$work/all")
done
collect 0

cp -R $own/test/golden/links-and-unique-keys "$work/wrong"
sed 's/"number": "1116"/"number": "1117"/' "$work/wrong/case1.json" >"$work/case" && mv "$work/case" "$work/wrong/case1.json"
start "control: a wrong expected value is reported" python3 "$here/replay.py" "$work" wrong
start "control: an altered input is reported" python3 "$here/differential.py" --cases 40 --control $own/test/golden/links-and-unique-keys
collect 1

if [ $fail -eq 0 ]; then echo "operaton-dmn: PASS"; else echo "operaton-dmn: FAIL"; fi
exit $fail
