#!/usr/bin/env bash
# Decides whether `CI (all checks)` is green (ADR 0073). The workflow passes in the environment:
#
#   EVENT  the event that started the run
#   CODE   the `changes` job's decision: `true` runs every job, `false` skips the heavy ones
#   NEEDS  the `needs` context as JSON: every needed job's id and result
#
# It lists what is allowed, not what is forbidden, so a result GitHub adds one day is red:
#   - `skipped`, only in a documentation-only run;
#   - `abandoned`, which is how a job ends that never got a runner, only for a macOS job of a pull
#     request. GitHub is too short of Macs to make every pull request wait for one; `main` is run again
#     until it gets one (.github/rerun-lost-jobs.sh). The merge is then allowed, but not silently.
set -euo pipefail

results=$(jq -r 'to_entries[] | "\(.key) \(.value.result)"' <<<"${NEEDS:-null}")
printf 'event: %s; code: %s; job results:\n%s\n' "${EVENT:-unknown}" "${CODE:-undecided}" "${results:-none}"
[ -n "$results" ] || exit 1

status=0
untested=()
while read -r job result; do
  case "$result" in
    success) continue ;;
    skipped) if [ "${CODE:-}" = false ]; then continue; fi ;;
    abandoned)
      if [ "${EVENT:-}" = pull_request ] && [[ $job == macos-* ]]; then
        untested+=("$job")
        continue
      fi
      ;;
  esac
  echo "::error::$job ended $result"
  status=1
done <<<"$results"

if [ "${#untested[@]}" -gt 0 ]; then
  echo "::warning title=Not tested on macOS::GitHub had no Mac for: ${untested[*]}. To try again, re-run the failed jobs."
  {
    echo '### ⚠️ Not tested on macOS'
    echo
    echo "GitHub had no Mac for: ${untested[*]}. This does not block the merge: \`main\` tests it on macOS"
    echo 'afterwards. To try again before merging, choose **Re-run failed jobs** (ADR 0073).'
  } >>"$GITHUB_STEP_SUMMARY"
fi
exit "$status"
