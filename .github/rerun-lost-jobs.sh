#!/usr/bin/env bash
# Re-runs a CI run whose only problem is jobs that GitHub never gave a runner (ADR 0073):
#
#   GH_REPO=owner/repo bash .github/rerun-lost-jobs.sh <run id>
#
# Such a job ends `cancelled` after about 15 minutes, with no step run and the annotation below. A run
# with any other problem is left alone: a real failure, or a job someone cancelled, is never retried.
# The script stays with the run until it is settled, because a re-run started with a workflow's token
# may not trigger the workflow again.
set -euo pipefail
# A failed request inside $(…) ends the script too: read as an empty answer, it would look like a run
# without problems.
shopt -s inherit_errexit

run_id=$1
max_attempts=5
# The shortage lasts longer than one queue timeout: wait 10 minutes after the first attempt, then 20…
wait_seconds=${WAIT_SECONDS:-600}
poll_seconds=${POLL_SECONDS:-60}
not_acquired='The job was not acquired by Runner of type hosted'

# The script runs for hours, so one failed request must not end it. `gh` prints the body of an error
# too, so only a successful answer is passed on.
api() {
  local try answer
  for try in 1 2 3 4 5; do
    if answer=$(gh api "repos/$GH_REPO/$1"); then
      printf '%s\n' "$answer"
      return
    fi
    echo "request $try for $1 failed" >&2
    sleep "$poll_seconds"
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

# Why this run must not be re-run now, if so. CI runs of one ref share a concurrency group, so
# re-running an outdated run would cancel the newer one.
outdated() {
  local newest number
  newest=$(api "actions/workflows/$(field .workflow_id)/runs?per_page=1&branch=$(field '.head_branch | @uri')" |
    jq -r '.workflow_runs[0].id')
  if [ "$newest" != "$run_id" ]; then
    echo "a newer run of its branch exists ($newest)"
    return
  fi
  number=$(field 'if .event == "pull_request" then .pull_requests[0].number // empty else empty end')
  if [ -n "$number" ] && [ "$(api "pulls/$number" | jq -r .state)" != open ]; then
    echo "pull request $number is closed"
  fi
}

while true; do
  read_run
  while [ "$(field .status)" != completed ]; do
    sleep "$poll_seconds"
    read_run
  done
  attempt=$(field .run_attempt)
  if [ "$(field .conclusion)" = success ]; then
    echo "attempt $attempt is green"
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

  echo "it only lacked runners; waiting $((attempt * wait_seconds)) s"
  sleep "$((attempt * wait_seconds))"
  read_run
  # Someone re-ran it meanwhile: judge that attempt instead.
  if [ "$(field .run_attempt)" != "$attempt" ]; then continue; fi
  reason=$(outdated)
  if [ -n "$reason" ]; then
    echo "not re-running: $reason"
    exit 0
  fi
  gh run rerun "$run_id" --failed
  # The API may answer with the old attempt for a moment.
  while [ "$(field .run_attempt)" = "$attempt" ]; do
    sleep "$poll_seconds"
    read_run
  done
done
