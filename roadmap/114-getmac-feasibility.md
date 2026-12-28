# 114 — GetMac feasibility: can the macOS CI jobs run on GetMac's Macs?

Status: spec-approved
Depends on: —
Blocks: —

## Goal

Know, from real runs, whether GetMac's free plan for open-source projects can run this project's two
macOS CI jobs: whether every test passes there, whether jobs start quickly, whether the free minutes are
enough, and whether the access it needs is acceptable. That is enough to decide whether to adopt it. This
item does not switch the CI over.

## Evidence

Checked on 2026-12-28.

- **The problem**: on 2026-12-27 and 28, 12 of 22 requests for a GitHub macOS runner got none
  ([ADR 0073](../docs/decisions/0073-ci-jobs-without-a-runner.md)).
- **What we need**: `macos-e2e` takes 24–27 minutes and `macos-dmg` 16–19 on GitHub, about 43 together.
  The 51 CI runs of the last 30 days would have used at most about 2,200 minutes.
- **What GetMac offers** ([open source plan](https://getmac.io/docs/billing/open-source-plan)): 2,000
  minutes a month and two Macs at once, for one public repository, granted by hand for 12 months. The
  README must show its badge. Its [free plan](https://getmac.io/docs/billing/free-plan) has 100 minutes a
  month and one Mac at a time, without an application.
- **The machines**: a new virtual machine for each job on M4 hardware in Lithuania, 4 cores and 8 GB
  ([overview by a third party](https://cirunners.org/runners/getmac/)). Metal in the guest is not
  documented.
- **The images** ([labels](https://getmac.io/docs/runner-images/workflow-labels)): macOS 26
  (`getmac-tahoe`), 27 and 15 (`getmac-sequoia`). We test on 15 today.
- **The access**: its GitHub App [`getmac-runners`](https://github.com/apps/getmac-runners) asks for
  `administration: write` and `actions: write`. GitHub requires the first to register a runner for a
  repository, but it also allows changing branch protection, collaborators and deploy keys, and deleting
  the repository with its releases, which hold our models and tools.
- **Who has that access**: Innospike, UAB, a company in Lithuania, under EU law. The
  [terms](https://getmac.io/terms-of-service) (2026-11-16) promise single-use machines, no use of customer
  data beyond the service and notice of an incident within 48 hours. They say that there is no ISO 27001 or
  SOC 2 certificate, and limit liability to what was paid, except for gross negligence and intent. They do
  not mention the app's access to a customer's GitHub repository. The app exists since April 2025 and
  other public repositories use it. No report of an incident was found, which does not prove that there
  was none.
- **The cost**: nothing. The free plan needs no payment details and the open-source plan has none attached.
  When the minutes run out, jobs wait; more minutes cost money only if someone buys them.
- **When nothing is free**: a job waits instead of being given up after 15 minutes, also when the minutes
  have run out; GetMac cancels it after 24 hours. ADR 0073's rule for missing Macs would not apply.
- **Another project's experience** ([nsgo-dev/nsgo#5454](https://github.com/nsgo-dev/nsgo/pull/5454),
  2026-12-22): two jobs passed in two trial runs, each started within 40 seconds, and one took 3.8 minutes
  instead of 9.5. Four days later the macOS 15 job went back to GitHub, because GetMac's image shipped an
  Actions runner GitHub had retired. The macOS 26 job stayed.

## Proposal

1. **A separate trial repository.** The user creates a public copy of this repository and installs the
   GetMac app on the copy only, so the app never gets access to this one. The copy is deleted afterwards.
2. **A spike branch that never merges**, prepared by the agent and pushed to the copy by the user. It
   holds the two macOS jobs with the same steps on a GetMac label, a short probe job, and nothing else.
3. **Within the free plan's 100 minutes**, in this order, so that a failure stops the trial early:
   - the probe: what the machine is, and whether Metal and a desktop session work;
   - each macOS job once in full, about 45–60 minutes in all, as the copy starts without caches;
   - 20 one-minute probes over at least five days, at different hours, to measure how long a job waits.
4. **An ADR with the recommendation**: adopt, adopt for some of the runs only, or not. If it is to adopt,
   a draft roadmap item for the switch, including the time limit for a job that gets no Mac. The ADR
   compares two ways to adopt it:
   - **In a permanent copy**: `main` is copied there after each merge and the macOS jobs run there. The app
     never gets access to this repository. Pull requests are not tested on a Mac before the merge, which
     ADR 0073 already allows when GitHub has none. Whether GetMac grants the open-source plan to a copy
     has to be asked.
   - **In this repository**: simpler, and it covers pull requests, but the app gets admin access. That
     needs the safeguards below.

### Safeguards if the app gets access to this repository

- It is installed for this repository only.
- A backup of the repository and its release files is kept outside GitHub, because the app could delete
  both.
- The macOS files we publish are built on GitHub's machines, never on GetMac's.
- The user checks the repository's collaborators, deploy keys and branch protection after installing it and
  at every release.

### What counts as a pass (approved 2026-12-28)

- Both jobs are green with the same tests as on GitHub, none newly skipped, and transcription uses Metal.
- At least 19 of the 20 probes start within 5 minutes, and none waits longer than 15.
- A month like the last one fits in 2,000 minutes, or fits once named runs are left out.

## Decided (consultation, 2026-12-28)

- **Admin access** (the user): acceptable only with confidence that it is not abused. Nothing can prove
  that, so the ADR compares the permanent copy, which does not need the access, with the safeguards above.
- **The badge** (the user): fine in the README.
- **The macOS version** (the user): 26 on GetMac; the nightly run on GitHub keeps covering 15.
- **The cost** (the user): it must be free. No plan or minutes are bought.
- **If it fails** (the user): what comes next is decided then.

## Open questions

None. (All settled 2026-12-28, see "Decided (consultation, 2026-12-28)".)

## Test list (approved 2026-12-28; behaviors and measurements)

- [ ] (access) The permissions the app asks for at installation are recorded, and it is installed on the
      copy only
- [ ] (access) After the trial, the copy's collaborators, deploy keys, branch protection and webhooks are
      unchanged, and the user's GitHub security log shows no action of the app beyond managing runners
- [ ] (access) GetMac's answer is recorded on whether its open-source plan accepts a permanent copy that
      exists only for CI
- [ ] (machine) The probe records the macOS and Actions runner versions, cores, memory and free disk, and
      whether a Metal device and a logged-in desktop session exist
- [ ] (tests) The browser and TUI journeys and the Nix checks of `macos-e2e` pass on GetMac with the same
      tests as on GitHub, and the log shows transcription through Metal
- [ ] (tests) The DMG build, the packaged-app specs in a real window, the platform checks and the
      integration tests of `macos-dmg` pass on GetMac with the same tests as on GitHub
- [ ] (measure) Each job's duration on GetMac is recorded beside GitHub's, with the minutes GetMac counted
- [ ] (measure) 20 probes over at least five days, at different hours: the median and longest wait, and how
      many never started
- [ ] (failure) What a job does when no Mac is free is recorded, by starting two at once on the free plan's
      single Mac, together with how a pull request could stop waiting for it
- [ ] (budget) The minutes of a month like the last one are projected against 2,000, with the runs to leave
      out if they do not fit
- [ ] (must not break) This repository's CI, required check and settings are unchanged by the trial
- [ ] (write-up) The ADR with the measurements and the recommendation is on `main`; a draft roadmap item
      exists if it is to adopt; the copy is deleted and the app uninstalled, or the ADR says why not

## e2e stance

Exempt from ADR 0046's per-feature e2e test: a research item adds no app feature.

## Acceptance criteria

- The ADR answers the Goal, and every number in it names the run it comes from.
- All test-list items ticked; user approved the diff.

## Approval log

- 2026-12-28: filed as a draft by the root agent at the user's request, after comparing GitLab, Codeberg,
  Azure DevOps, Namespace, MacStadium and Codemagic as ways out of GitHub's macOS runner shortage.
- 2026-12-28 (consultation, the user): the decisions above.
- 2026-12-28: the user approved the pass criteria and the test list, with the question to GetMac about a
  permanent copy added (12 items); status set to spec-approved.
