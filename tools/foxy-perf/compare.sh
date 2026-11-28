#!/usr/bin/env bash
# Run the two observations independently; retain both sets if either harness fails.
set +e
set -uo pipefail
output=${1:?output directory}
shift
if (( $# )) && [[ $# != 2 || $1 != --direct-package ]]; then
    echo 'usage: compare.sh OUTPUT [--direct-package PACKAGE]' >&2; exit 2
fi
python3 tools/foxy-perf/run.py --points tools/foxy-perf/points.json --output "$output/timed" --trials "${NORMAL_TRIALS:-6}" --rounds "${NORMAL_ROUNDS:-8}" "$@"
normal_status=$?
python3 tools/foxy-perf/send_race.py --points tools/foxy-perf/points.json --output "$output/send-race" --trials "${SEND_TRIALS:-3}" "$@"
send_status=$?
(( normal_status == 0 && send_status == 0 ))
