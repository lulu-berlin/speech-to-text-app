# 0073 — A CI job without a runner: `main` runs it again, a pull request may merge without a Mac

Status: accepted · Date: 2026-12-26 · Amended: 2026-12-28 (a pull request no longer waits for a Mac)

## Context

GitHub is short of macOS runners. In this repository's CI runs from 2026-11-19 to 2026-12-26, 44 of 309
macOS jobs (14%) never got a runner; of 974 Linux and Windows jobs, none. GitHub gives such a job up after
about 15 minutes. That did two kinds of harm:

- **Pull requests waited** until someone noticed and re-ran the job.
- **`CI (all checks)` was green without the job**, 11 times. GitHub reports the job to the workflow as
  `abandoned`, a result it does not document, and the check looked only for `failure` and `cancelled`.
  It is the one check branch protection requires, so an untested change could be merged.

The first version of this decision made every pull request wait for its Macs. On 2026-12-27 and 28, 12 of
22 requests for one got none, and other projects reported the same for ARM and Intel Macs. A pull request
that had passed everything else could not be merged for hours.

## Decision

- **`CI (all checks)` is green only when every job succeeded** (`.github/check-job-results.sh`), with two
  exceptions. Any other result is red, a new one included.
  - A documentation-only pull request may skip its heavy jobs.
  - A pull request may lack a macOS job that never got a runner. The run then carries the warning
    "Not tested on macOS". A macOS job that ran and failed still blocks the merge.
- **A run of `main` that lacked nothing but runners is re-run by itself**
  (`.github/workflows/rerun-lost-jobs.yml`), up to its tenth attempt, after 10, 20, 30… and at most 60
  minutes. That covers about nine hours, and the nightly run starts over. It is left alone when:
  - any job really failed or was cancelled by someone: failures are never retried;
  - its branch has a newer run, which the re-run would cancel.
- **A release needs a macOS run of its own commit** in which every macOS job succeeded
  ([roadmap item 78](../../roadmap/78-stable-release.md)), so no version reaches users untested on macOS.
- **A run takes two macOS runners instead of five**, with the same tests: `macos-e2e` runs the journeys and
  the Nix verification, `macos-dmg` the DMG with its specs, the platform checks and the integration tests.
  - Both start at once. macOS leaves the `check` matrix, so a macOS runner that never comes no longer
    holds up the Linux and Windows jobs. The checks' steps stay written once
    (`.github/actions/platform-checks`).
  - Every part reports even when an earlier one failed.

## Rejected

- **Another runner version.** `macos-26` jobs are reported lost in the same way, and `macos-14` is retired.
- **Our own Mac as a runner.** GitHub advises against self-hosted runners for public repositories.
- **macOS only at night.** Every pull request would merge without the macOS tests, not only those for
  which GitHub has no Mac.
- **Larger runners.** GitHub offers them to organizations on a paid plan only.
- **One macOS job.** It would take about 50 minutes, against 30 to 35 for a whole run today.

## Consequences

- A bug that only shows on macOS can reach `main` and be found hours later, or days when the shortage gets
  worse. Before merging a change that is about macOS, re-run its missing jobs until they ran.
- A run of `main` can stay red for hours and then turn green without anyone acting. While the re-run
  workflow waits it holds one of the 20 concurrent jobs.
- A run of `main` with a real failure keeps its missing macOS jobs missing until someone re-runs it or the
  next run starts.
- When the tenth attempt finds no runner either, someone re-runs the failed jobs later.
- Re-running one failed macOS part repeats the rest of its job, up to about 30 minutes.
- The macOS jobs run even when the Linux or Windows checks fail.
- A re-run tests the same merge commit. A pull request that needs a newer `main` must be updated instead.
