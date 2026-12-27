#!/usr/bin/env bash
# Decides whether `CI (all checks)` is green (ADR 0073). The workflow passes in the environment:
#
#   CODE     the `changes` job's decision: `true` runs every job, `false` skips the heavy ones
#   RESULTS  every needed job's result, separated by spaces
#
# It lists what is allowed, not what is forbidden: a job that never got a runner ends `abandoned`, a
# result GitHub does not document, and a check for `failure` and `cancelled` let it through (run
# 52012025105, attempt 2). Only a documentation-only run may skip jobs.
set -euo pipefail

echo "code: ${CODE:-undecided}; job results: ${RESULTS:-none}"
[ -n "${RESULTS:-}" ] || exit 1
for result in $RESULTS; do
  case "$result" in
    success) ;;
    skipped) [ "${CODE:-}" = false ] || { echo 'a job was skipped in a run that builds code' >&2; exit 1; } ;;
    *) echo "a job ended $result" >&2; exit 1 ;;
  esac
done
