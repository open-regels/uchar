#!/bin/sh
# SMI export of ALEF to a DMN model: RegelSpraak source, uchar IR with the names of ALEF, DMN.
#   alef2dmn.sh <smi.json> <out-dir> [--model <name>]… [--rekenjaar <jjjj>] [--kenmerk <type>.<name>=<dag|week|maand|kwartaal|jaar|geen>]… [--dimensie <type>.<name>=<dimension>[,<dimension>]]…
# Needs JDK 21+ and Maven for a build that is missing; the first build fetches its libraries.
set -eu
[ $# -ge 2 ] || { sed -n '2,3p' "$0" >&2; exit 1; }
root=$(cd "$(dirname "$0")/../.." && pwd)
out=$2
build() { ls "$root/$1"/target/*-shaded.jar >/dev/null 2>&1 || (cd "$root/$1" && mvn -q -DskipTests package) >&2; ls "$root/$1"/target/*-shaded.jar; }
smi=$(build frontends/alef-smi)
dmn=$(build backends/operaton-dmn)
make -s -C "$root/frontends/regelspraak" compile >&2
java -jar "$smi" "$@"
java -cp "$(ls "$root"/frontends/regelspraak/lib/antlr-*-complete.jar):$root/frontends/regelspraak/out" dev.uchar.regelspraak.resolver.Resolver --ir "$out/ir.json" "$out/source.rgs" >&2
java -jar "$smi" --names "$out/names.json" "$out/ir.json"
java -jar "$dmn" "$out/ir.json" > "$out/model.dmn"
echo "$out/model.dmn"
