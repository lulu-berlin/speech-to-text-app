#!/usr/bin/env bash
# Re-runs a CI run whose only problem is jobs that GitHub never gave a runner (ADR 0073):
#
#   GH_REPO=owner/repo bash .github/rerun-lost-jobs.sh <run id>
#
# Such a job ends `cancelled` after about 15 minutes, with no step run and the annotation below. A run
# with any other problem is left alone: a real failure, or a job someone cancelled, is never retried.
# The script judges one attempt. The end of the attempt it starts triggers the workflow again.
set -euo pipefail
# A failed request inside $(…) ends the script too: read as an empty answer, it would look like a run
# without problems.
shopt -s inherit_errexit

run_id=$1
# About nine hours when no attempt gets a runner; the next nightly run starts over.
max_attempts=10
# The shortage lasts longer than one queue timeout: wait 10 minutes after the first attempt, then 20…
wait_seconds=${WAIT_SECONDS:-600}
max_wait_seconds=3600
retry_seconds=${RETRY_SECONDS:-60}
not_acquired='The job was not acquired by Runner of type hosted'

# One failed request must not end the wait. `gh` prints the body of an error too, so only a successful
# answer is passed on.
api() {
  local try answer
  for try in 1 2 3 4 5; do
    if answer=$(gh api "repos/$GH_REPO/$1"); then
      printf '%s\n' "$answer"
      return
    fi
    echo "request $try for $1 failed" >&2
    sleep "$retry_seconds"
  done
  return 1
}
read_run() { run=$(api "actions/runs/$run_id"); }
field() { jq -r "$1" <<<"$run"; }

# One line for each job that neither passed nor was skipped: `lost` or `real`, and its name. The
# summary is left out, because it only repeats the others.
unfinished_jobs() {
  local jobs rows id conclusion steps name annotations
  jobs=$(api "actions/runs/$run_id/jobs?per_page=100")
  rows=$(jq -r '.jobs[]
    | select(.conclusion as $c | ["success", "skipped", "neutral"] | index($c) | not)
    | select(.name != "CI (all checks)")
    | [.id, .conclusion, (.steps | length), .name] | @tsv' <<<"$jobs")
  while IFS=$'\t' read -r id conclusion steps name; do
    [ -n "$id" ] || continue
    annotations='[]'
    if [ "$conclusion" = cancelled ] && [ "$steps" = 0 ]; then
      annotations=$(api "check-runs/$id/annotations")
    fi
    if jq -e --arg text "$not_acquired" 'any(.[]; .message | startswith($text))' <<<"$annotations" >/dev/null; then
      echo "lost $name"
    else
      echo "real $name ($conclusion)"
    fi
  done <<<"$rows"
}

read_run
attempt=$(field .run_attempt)
if [ "$(field .status)" != completed ] || [ "$(field .conclusion)" = success ]; then
  echo "attempt $attempt is $(field '.conclusion // .status'): nothing to re-run"
  exit 0
fi

jobs=$(unfinished_jobs)
printf 'attempt %s:\n%s\n' "$attempt" "$jobs"
if grep -q '^real ' <<<"$jobs" || ! grep -q '^lost ' <<<"$jobs"; then
  echo 'not re-running: missing runners are not its only problem'
  exit 0
fi
if [ "$attempt" -ge "$max_attempts" ]; then
  echo "::warning::still no runner after $attempt attempts; re-run the failed jobs by hand later"
  exit 0
fi

seconds=$((attempt * wait_seconds))
if [ "$seconds" -gt "$max_wait_seconds" ]; then seconds=$max_wait_seconds; fi
echo "it only lacked runners; waiting $seconds s"
sleep "$seconds"

read_run
if [ "$(field .run_attempt)" != "$attempt" ] || [ "$(field .status)" != completed ]; then
  echo 'not re-running: someone started the next attempt'
  exit 0
fi
# CI runs of one ref share a concurrency group, so re-running an outdated run would cancel the newer one.
newest=$(api "actions/workflows/$(field .workflow_id)/runs?per_page=1&branch=$(field '.head_branch | @uri')" |
  jq -r '.workflow_runs[0].id')
if [ "$newest" != "$run_id" ]; then
  echo "not re-running: a newer run of its branch exists ($newest)"
  exit 0
fi
gh run rerun "$run_id" --failed
