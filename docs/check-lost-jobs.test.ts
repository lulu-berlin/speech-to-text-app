// Jobs GitHub never gave a runner (ADR 0073). A pull request may merge without its macOS jobs then, and
// says so; everywhere else the required check is red, and .github/rerun-lost-jobs.sh re-runs a run whose
// only problem they are. Both scripts run here for real, the second against a `gh` stand-in that serves
// the shapes the API answered for CI runs 52012025105 and 52013853962. Run with `node --test docs/check-lost-jobs.test.ts` from the repository root.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import {
  chmodSync,
  existsSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  symlinkSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, join } from 'node:path';
import { test } from 'node:test';
import { assertJobOf, commandsOf, parseJobs, stepsOf, workflowPath } from './ci-workflow.ts';
import { repoRoot } from './run-check.ts';

const NOT_ACQUIRED =
  'The job was not acquired by Runner of type hosted even after multiple attempts';
const CAPACITY =
  'Due to capacity constraints, jobs targeting macOS arm64 runners may experience longer queue times.';

/** What the summary makes of a run: `jobs` holds each needed job's result. */
function summarize(
  event: string,
  code: string,
  jobs: Record<string, string>,
): { status: number | null; output: string; page: string } {
  const dir = mkdtempSync(join(tmpdir(), 'stt-job-results-'));
  try {
    const page = join(dir, 'summary.md');
    const result = spawnSync('bash', [join(repoRoot, '.github/check-job-results.sh')], {
      env: {
        ...process.env,
        EVENT: event,
        CODE: code,
        NEEDS: JSON.stringify(
          Object.fromEntries(
            Object.entries(jobs).map(([id, result]) => [id, { result, outputs: {} }]),
          ),
        ),
        GITHUB_STEP_SUMMARY: page,
      },
      encoding: 'utf8',
    });
    return {
      status: result.status,
      output: `${result.stdout}${result.stderr}`,
      page: existsSync(page) ? readFileSync(page, 'utf8') : '',
    };
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}
const EVENTS = ['pull_request', 'push', 'schedule', 'workflow_dispatch'];
const GREEN = {
  changes: 'success',
  e2e: 'success',
  'macos-e2e': 'success',
  'macos-dmg': 'success',
};

test('the required check is green when every job of a code run succeeded, and says nothing more', () => {
  for (const event of EVENTS) {
    const verdict = summarize(event, 'true', GREEN);
    assert.equal(verdict.status, 0, verdict.output);
    assert.doesNotMatch(verdict.output, /::warning/);
    assert.equal(verdict.page, '');
  }
});

test('a job that ran and did not succeed reddens the check, on macOS as anywhere', () => {
  for (const event of EVENTS) {
    for (const job of ['changes', 'e2e', 'macos-e2e', 'macos-dmg']) {
      for (const result of ['failure', 'cancelled', 'skipped', 'something-new']) {
        const verdict = summarize(event, 'true', { ...GREEN, [job]: result });
        assert.equal(verdict.status, 1, `${event}: ${job} ended ${result}`);
        assert.match(verdict.output, new RegExp(`${job}.*${result}`), 'the log names the job');
      }
    }
  }
});

test('a pull request may merge without macOS jobs that got no runner, and says so', () => {
  const one = summarize('pull_request', 'true', { ...GREEN, 'macos-e2e': 'abandoned' });
  assert.equal(one.status, 0, one.output);
  assert.match(one.output, /^::warning title=Not tested on macOS::.*macos-e2e/m);
  assert.match(one.page, /Not tested on macOS/);
  assert.match(one.page, /macos-e2e/);
  assert.doesNotMatch(one.page, /macos-dmg/, 'only the missing job is named');

  const both = summarize('pull_request', 'true', {
    ...GREEN,
    'macos-e2e': 'abandoned',
    'macos-dmg': 'abandoned',
  });
  assert.equal(both.status, 0, both.output);
  assert.match(both.page, /macos-dmg/);
});

test('a missing macOS job does not excuse a failure beside it', () => {
  for (const other of [{ e2e: 'failure' }, { 'macos-dmg': 'failure' }]) {
    const verdict = summarize('pull_request', 'true', {
      ...GREEN,
      'macos-e2e': 'abandoned',
      ...other,
    });
    assert.equal(verdict.status, 1, verdict.output);
  }
});

test('outside a pull request, and for any other system, a job without a runner reddens the check', () => {
  for (const event of ['push', 'schedule', 'workflow_dispatch', '']) {
    assert.equal(
      summarize(event, 'true', { ...GREEN, 'macos-e2e': 'abandoned' }).status,
      1,
      `${event}: main keeps asking for the macOS result`,
    );
  }
  for (const job of ['changes', 'e2e']) {
    assert.equal(
      summarize('pull_request', 'true', { ...GREEN, [job]: 'abandoned' }).status,
      1,
      job,
    );
  }
});

test('a documentation-only run stays green with its heavy jobs skipped, and only then', () => {
  const docs = { ...GREEN, e2e: 'skipped', 'macos-e2e': 'skipped', 'macos-dmg': 'skipped' };
  assert.equal(summarize('pull_request', 'false', docs).status, 0);
  assert.equal(summarize('pull_request', 'false', { ...docs, 'docs-check': 'failure' }).status, 1);
  assert.equal(
    summarize('pull_request', '', { ...docs, changes: 'failure' }).status,
    1,
    'the change decision itself failed',
  );
  assert.equal(
    summarize('pull_request', '', { ...docs, changes: 'abandoned' }).status,
    1,
    'the decision never ran',
  );
  assert.equal(summarize('pull_request', 'true', {}).status, 1, 'no results prove nothing');
});

test('the workflow hands the event, the change decision and every job result to that script', () => {
  const ci = assertJobOf(parseJobs(readFileSync(workflowPath, 'utf8')), 'ci');
  const step = stepsOf(ci).find((text) => commandsOf(text).includes('check-job-results.sh'));
  assert.ok(step, 'CI (all checks) runs the script');
  assert.match(step, /EVENT: \$\{\{ github\.event_name \}\}/);
  assert.match(step, /CODE: \$\{\{ needs\.changes\.outputs\.code \}\}/);
  assert.match(step, /NEEDS: \$\{\{ toJSON\(needs\) \}\}/);
});

// The script knows a macOS job by its id.
test('the macOS jobs of a run, and only they, are called macos-…', () => {
  const jobs = parseJobs(readFileSync(workflowPath, 'utf8'));
  for (const id of assertJobOf(jobs, 'ci').needs) {
    assert.equal(
      id.startsWith('macos-'),
      /runs-on: .*macos|os: \[.*macos/.test(assertJobOf(jobs, id).raw.join('\n')),
      id,
    );
  }
});

interface Job {
  name: string;
  conclusion: string;
  steps?: number;
  annotations?: string[];
}
interface Scenario {
  /** The jobs of attempt 1, 2, …; a re-run moves on to the next. */
  attempts: Job[][];
  firstAttempt?: number;
  newestRun?: number;
  /** Someone starts the next attempt by hand while the script waits. */
  startedByHand?: boolean;
  /** How many requests for the jobs fail before one is answered. */
  failingJobRequests?: number;
}

const ok = (name: string): Job => ({ name, conclusion: 'success', steps: 5 });
const lost = (name: string): Job => ({
  name,
  conclusion: 'cancelled',
  steps: 0,
  annotations: [NOT_ACQUIRED, CAPACITY],
});
const summary = (conclusion: string): Job => ({ name: 'CI (all checks)', conclusion, steps: 3 });

// Answers the script's `gh` calls from scenario.json; `run rerun` is logged and starts the next attempt.
const FAKE_GH = `#!/usr/bin/env node
import { appendFileSync, readFileSync, writeFileSync } from 'node:fs';
const dir = process.env.FAKE_GH_DIR;
const scenario = JSON.parse(readFileSync(dir + '/scenario.json', 'utf8'));
const index = Number(readFileSync(dir + '/index', 'utf8'));
const args = process.argv.slice(2);
const jobs = scenario.attempts[index];
const answer = (value) => { console.log(JSON.stringify(value)); process.exit(0); };
if (args[0] === 'run' && args[1] === 'rerun') {
  appendFileSync(dir + '/reruns', args.slice(2).join(' ') + '\\n');
  if (index + 1 >= scenario.attempts.length) { console.error('no further attempt'); process.exit(1); }
  writeFileSync(dir + '/index', String(index + 1));
  process.exit(0);
}
const path = args[1] ?? '';
if (path.endsWith('/actions/runs/100')) {
  appendFileSync(dir + '/run-requests', '.');
  const byHand = scenario.startedByHand && readFileSync(dir + '/run-requests', 'utf8').length > 1;
  answer({
    id: 100, status: byHand ? 'queued' : 'completed',
    run_attempt: (scenario.firstAttempt ?? 1) + index + (byHand ? 1 : 0),
    conclusion: byHand ? null
      : jobs.every((job) => ['success', 'skipped'].includes(job.conclusion)) ? 'success' : 'failure',
    head_branch: 'feature/a b', workflow_id: 7,
  });
}
if (path.includes('/actions/runs/100/jobs')) {
  appendFileSync(dir + '/job-requests', '.');
  if (readFileSync(dir + '/job-requests', 'utf8').length <= (scenario.failingJobRequests ?? 0)) {
    console.log('{"message":"Server Error"}');
    process.exit(1);
  }
}
if (path.includes('/actions/runs/100/jobs')) answer({ jobs: jobs.map((job, id) => ({
  id: index * 100 + id, name: job.name, conclusion: job.conclusion, steps: Array(job.steps ?? 0).fill({}),
})) });
const annotations = /\\/check-runs\\/(\\d+)\\/annotations/.exec(path);
if (annotations) answer((jobs[Number(annotations[1]) % 100].annotations ?? []).map((message) => ({ message })));
if (path.includes('/actions/workflows/7/runs?') && path.includes('branch=feature%2Fa%20b')) {
  answer({ workflow_runs: [{ id: scenario.newestRun ?? 100 }] });
}
console.error('unexpected gh call: ' + args.join(' '));
process.exit(1);
`;

/** Runs the script as GitHub does: again for every attempt that ends, a re-run's included. */
function rerun(
  scenario: Scenario,
  override: { PATH?: string; WAIT_SECONDS?: string | undefined } = {},
): { status: number | null; output: string; reruns: string[] } {
  const dir = mkdtempSync(join(tmpdir(), 'stt-lost-jobs-'));
  try {
    writeFileSync(join(dir, 'scenario.json'), JSON.stringify(scenario));
    writeFileSync(join(dir, 'index'), '0');
    writeFileSync(join(dir, 'gh.mjs'), FAKE_GH);
    chmodSync(join(dir, 'gh.mjs'), 0o755);
    symlinkSync('gh.mjs', join(dir, 'gh'));
    const log = join(dir, 'reruns');
    const reruns = (): string[] =>
      existsSync(log) ? readFileSync(log, 'utf8').trim().split('\n') : [];
    let output = '';
    for (;;) {
      const before = reruns().length;
      const result = spawnSync('bash', [join(repoRoot, '.github/rerun-lost-jobs.sh'), '100'], {
        env: {
          ...process.env,
          FAKE_GH_DIR: dir,
          GH_REPO: 'owner/repo',
          WAIT_SECONDS: '0',
          RETRY_SECONDS: '0',
          ...override,
          PATH: [dir, override.PATH, process.env['PATH']].filter(Boolean).join(delimiter),
        },
        encoding: 'utf8',
        timeout: 30_000,
      });
      output += `${result.stdout}${result.stderr}`;
      const started = reruns().length - before;
      assert.ok(started <= 1, `one attempt starts at most one more: ${output}`);
      if (started === 0) return { status: result.status, output, reruns: reruns() };
    }
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

test('a run whose only problem is a job without a runner is re-run until it is green', () => {
  const result = rerun({
    attempts: [
      [ok('Linux (e2e)'), lost('macOS (e2e)'), summary('failure')],
      [ok('Linux (e2e)'), lost('macOS (e2e)'), summary('failure')],
      [ok('Linux (e2e)'), ok('macOS (e2e)'), summary('success')],
    ],
  });
  assert.equal(result.status, 0, result.output);
  assert.deepEqual(result.reruns, ['100 --failed', '100 --failed']);
});

test('jobs skipped because the job they wait for got no runner are no failure of their own', () => {
  const result = rerun({
    attempts: [
      [lost('check (macos-15)'), { name: 'Linux (Nix build)', conclusion: 'skipped' }],
      [ok('check (macos-15)'), ok('Linux (Nix build)')],
    ],
  });
  assert.equal(result.status, 0, result.output);
  assert.equal(result.reruns.length, 1);
});

test('a real failure is never retried, alone or beside a lost job', () => {
  const failed: Job = { name: 'Windows (e2e)', conclusion: 'failure', steps: 9 };
  for (const attempt of [[failed], [failed, lost('macOS (e2e)')]]) {
    const result = rerun({ attempts: [attempt] });
    assert.equal(result.status, 0, result.output);
    assert.deepEqual(result.reruns, []);
    assert.match(result.output, /Windows \(e2e\)/, 'the log names the job that failed');
  }
});

test('a failure that appears in a re-run ends the re-runs', () => {
  const result = rerun({
    attempts: [
      [lost('macOS (e2e)')],
      [{ name: 'macOS (e2e)', conclusion: 'failure', steps: 9 }],
      [ok('macOS (e2e)')],
    ],
  });
  assert.equal(result.reruns.length, 1, result.output);
});

test('a run someone cancelled stays cancelled, its queued jobs included', () => {
  const result = rerun({
    attempts: [
      [
        lost('macOS (e2e)'),
        {
          name: 'macOS (Nix build + devenv)',
          conclusion: 'cancelled',
          steps: 0,
          annotations: ['The run was canceled by @lulu-berlin.', CAPACITY],
        },
      ],
    ],
  });
  assert.equal(result.status, 0, result.output);
  assert.deepEqual(result.reruns, []);
});

test('an outdated run is left alone: re-running it would cancel the newer one', () => {
  const result = rerun({ newestRun: 101, attempts: [[lost('macOS (e2e)')]] });
  assert.equal(result.status, 0, result.output);
  assert.deepEqual(result.reruns, []);
});

test('an attempt someone started by hand during the wait is not started twice', () => {
  const attempts = [[lost('macOS (e2e)')], [ok('macOS (e2e)')]];
  const result = rerun({ startedByHand: true, attempts });
  assert.equal(result.status, 0, result.output);
  assert.deepEqual(result.reruns, []);
});

test('a run without a lost job is left alone, whatever its result', () => {
  for (const jobs of [[], [ok('Linux (e2e)'), summary('failure')]]) {
    const result = rerun({ attempts: [[...jobs, summary('failure')]] });
    assert.equal(result.status, 0, result.output);
    assert.deepEqual(result.reruns, []);
  }
});

test('a request that fails is repeated, and one that keeps failing never leads to a re-run', () => {
  const attempts = [[lost('macOS (e2e)')], [ok('macOS (e2e)')]];
  assert.equal(rerun({ attempts, failingJobRequests: 2 }).reruns.length, 1);

  const broken = rerun({ attempts, failingJobRequests: 99 });
  assert.notEqual(broken.status, 0, 'the workflow goes red instead of guessing');
  assert.deepEqual(broken.reruns, []);
});

test('the re-runs stop at the tenth attempt', () => {
  const attempts = Array.from({ length: 14 }, () => [lost('macOS (e2e)')]);
  assert.equal(rerun({ attempts }).reruns.length, 9, 'attempts 2 to 10');
  assert.equal(
    rerun({ attempts, firstAttempt: 10 }).reruns.length,
    0,
    'counted over the whole run',
  );
});

test('the waits grow to an hour and fit in the time the re-run job has', () => {
  const waits = (firstAttempt: number): number => {
    const dir = mkdtempSync(join(tmpdir(), 'stt-lost-waits-'));
    try {
      writeFileSync(join(dir, 'sleep'), '#!/bin/sh\nexit 0\n');
      chmodSync(join(dir, 'sleep'), 0o755);
      const attempts = [[lost('macOS (e2e)')], [ok('macOS (e2e)')]];
      const { output } = rerun({ attempts, firstAttempt }, { PATH: dir, WAIT_SECONDS: undefined });
      return Number(/waiting (\d+) s/.exec(output)?.[1]);
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  };
  assert.deepEqual([1, 2, 3, 6, 7, 9].map(waits), [600, 1200, 1800, 3600, 3600, 3600]);
  const text = readFileSync(join(repoRoot, '.github/workflows/rerun-lost-jobs.yml'), 'utf8');
  assert.ok(Number(/timeout-minutes: (\d+)/.exec(text)?.[1]) > 60 + 5);
});

test('only runs that no pull request owns are re-run: a pull request does not wait for a Mac', () => {
  const text = readFileSync(join(repoRoot, '.github/workflows/rerun-lost-jobs.yml'), 'utf8');
  assert.match(text, /workflow_run\.event != 'pull_request'/);
  assert.match(text, /workflow_run\.conclusion != 'success'/);
});

test('the re-run workflow follows CI, may write only to Actions, and never runs a branch’s code', () => {
  const text = readFileSync(join(repoRoot, '.github/workflows/rerun-lost-jobs.yml'), 'utf8');
  const ciName = /^name: (.+)$/m.exec(readFileSync(workflowPath, 'utf8'))?.[1];
  assert.ok(text.includes(`workflows: [${ciName}]`), 'it follows the workflow by its name');
  assert.match(text, /types: \[completed\]/);
  assert.deepEqual(
    [...text.matchAll(/^\s+([a-z-]+): write$/gm)].map((match) => match[1]),
    ['actions'],
  );
  assert.doesNotMatch(text, /^\s+ref:/m, 'checkout takes the default branch, not the run’s');
  assert.match(text, /bash \.github\/rerun-lost-jobs\.sh "\$RUN_ID"/);
});
