# 0073 — A CI job without a runner reddens the run and is re-run by itself

Status: accepted · Date: 2026-12-26

## Context

GitHub is short of macOS runners. In this repository's CI runs from 2026-11-19 to 2026-12-26, 44 of 309
macOS jobs (14%) never got a runner; of 974 Linux and Windows jobs, none. GitHub gives such a job up after
about 15 minutes. That did two kinds of harm:

- **Pull requests waited** until someone noticed and re-ran the job.
- **`CI (all checks)` was green without the job**, 11 times. GitHub reports the job to the workflow as
  `abandoned`, a result it does not document, and the check looked only for `failure` and `cancelled`.
  It is the one check branch protection requires, so an untested change could be merged.

## Decision

- **`CI (all checks)` is green only when every job succeeded** (`.github/check-job-results.sh`). A
  documentation-only pull request may skip its heavy jobs; any other result is red, a new one included.
- **A run that lacked nothing but runners is re-run by itself** (`.github/workflows/rerun-lost-jobs.yml`),
  up to its fifth attempt, after 10, 20, 30 and 40 minutes. It is left alone when:
  - any job really failed or was cancelled by someone: failures are never retried;
  - its branch has a newer run, which the re-run would cancel;
  - its pull request is closed.
- **A run takes two macOS runners instead of five**, with the same tests: `macos-e2e` runs the journeys and
  the Nix verification, `macos-dmg` the DMG with its specs, the platform checks and the integration tests.
  - Both start at once. macOS leaves the `check` matrix, so a macOS runner that never comes no longer
    holds up the Linux and Windows jobs. The checks' steps stay written once
    (`.github/actions/platform-checks`).
  - Every part reports even when an earlier one failed.

## Rejected

- **Another runner version.** `macos-26` jobs are reported lost in the same way, and `macos-14` is retired.
- **Our own Mac as a runner.** GitHub advises against self-hosted runners for public repositories.
- **macOS only at night.** Pull requests would merge without the macOS tests.
- **One macOS job.** It would take about 50 minutes, against 30 to 35 for a whole run today.

## Consequences

- A run can stay red for a few hours and then turn green without anyone acting.
- The re-run workflow works from `main` only, so it covers pull requests once it is merged. While it waits
  it holds one of the 20 concurrent jobs.
- When the fifth attempt finds no runner either, someone re-runs the failed jobs later.
- Re-running one failed macOS part repeats the rest of its job, up to about 30 minutes.
- The macOS jobs run even when the Linux or Windows checks fail.
- A re-run tests the same merge commit. A pull request that needs a newer `main` must be updated instead.
