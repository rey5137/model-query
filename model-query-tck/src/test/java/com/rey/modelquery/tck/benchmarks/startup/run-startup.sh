#!/bin/bash
set -eu
# From repository root: bash .../run-startup.sh [--rerun] OUT LINE DB [SIZES [FORKS]]
rerun=false
if [[ ${1:-} == --rerun ]]; then
    rerun=true
    shift
fi
sizes=${4:-10,100,500}
forks=${5:-20}
if $rerun; then
    forks=${5:-40}
    ordered=$(printf '%s' "$sizes" | tr ',' '\n' | sort -n | paste -sd, -)
    if [[ $forks != 40 || $2 != 7.4 || $ordered != 10,100,500 ]]; then
        echo "A rerun needs Hibernate 7.4, all three sizes and 40 forks" >&2
        exit 2
    fi
fi
mkdir -p "$1"
out=$(cd "$1" && pwd)
case "$2" in
    7.4) versions=(-Dhibernate.version=7.4.14.Final -Djakarta-persistence.version=3.2.0) ;;
    6.6) versions=(-Dhibernate.version=6.6.58.Final) ;;
    *) exit 2 ;;
esac
python3 -B -m unittest discover -s "$(dirname "$0")" -p 'test_*.py'
maven=(./mvnw -q -pl model-query-tck -am -Pbenchmarks "${versions[@]}" -Dsurefire.failIfNoSpecifiedTests=false)
"${maven[@]}" -Dtest=StartupModelsChecks test
for mode in classes paired; do
    "${maven[@]}" -Dtest=StartupRunner "-Dstartup.out=$out" "-Dstartup.db=$3" \
        "-Dstartup.n=$sizes" "-Dstartup.forks=$forks" "-Dstartup.mode=$mode" test
    args=("$out" "$mode" --sizes "$sizes")
    if $rerun && [[ $mode == paired ]]; then
        args+=(--rerun)
    fi
    python3 -B "$(dirname "$0")/summarize_startup.py" "${args[@]}" > "$out/$mode.json"
done
