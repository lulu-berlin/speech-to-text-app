// Times whisper with fewer threads and names what else the machine is doing; lib/whisper-threads.ts says
// why. `./gradlew whisperThreads` runs it with the managed whisper-cli and the pinned model and clip; the
// devenv shell has its own, so `node e2e/whisper-threads.ts` works there.
import { execFileSync, spawn, spawnSync } from 'node:child_process';
import { appendFileSync } from 'node:fs';
import { availableParallelism, cpus } from 'node:os';
import {
  otherPrograms,
  parseProcessorTimes,
  report,
  threadCounts,
  timeWhisper,
  type ProcessorTime,
} from './lib/whisper-threads.ts';

const LIMIT_MS = 60_000;
const BUDGET_MS = 240_000;

function required(name: string): string {
  const value = process.env[name];
  if (value === undefined || value === '') {
    console.error(`${name} is unset — run this through Gradle: ./gradlew whisperThreads`);
    process.exit(1);
  }
  return value;
}
const model = required('TEST_WHISPER_TINY_EN_MODEL');
const clip = required('TEST_JFK_WAV');

function whisper(threads: number): number | null {
  const started = performance.now();
  const run = spawnSync(
    'whisper-cli',
    ['-m', model, '-f', clip, '-l', 'en', '-t', String(threads), '--no-gpu', '--no-prints'],
    { timeout: LIMIT_MS, encoding: 'utf8', windowsHide: true },
  );
  const ms = performance.now() - started;
  if ((run.error as NodeJS.ErrnoException | undefined)?.code === 'ETIMEDOUT') return null;
  if (run.error !== undefined) throw run.error;
  if (run.status !== 0) throw new Error(`whisper-cli ended with ${run.status}: ${run.stderr}`);
  return ms;
}

function occupyCore(): () => void {
  // It ends by itself as well: when this script is killed, nobody else would stop it.
  const loop = `const end = Date.now() + ${BUDGET_MS + LIMIT_MS}; while (Date.now() < end);`;
  const busy = spawn(process.execPath, ['-e', loop], { stdio: 'ignore', windowsHide: true });
  // Everything here is synchronous, so this waits until the loop is running.
  Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 500);
  return () => busy.kill('SIGKILL');
}

function processorTimes(): ProcessorTime[] | null {
  if (process.platform !== 'win32') return null;
  const script =
    'Get-CimInstance Win32_Process | ' +
    'Select-Object ProcessId,Name,KernelModeTime,UserModeTime | ConvertTo-Json -Compress';
  return parseProcessorTimes(
    execFileSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', script], {
      encoding: 'utf8',
      windowsHide: true,
    }),
  );
}

const cores = availableParallelism();
const counts = threadCounts(cores);
// The first run also reads the model from the disk, so it does not count.
whisper(counts[0] ?? 1);

const before = processorTimes();
const started = performance.now();
const timings = timeWhisper({ whisper, occupyCore, now: () => performance.now() }, counts, {
  rounds: 3,
  budgetMs: BUDGET_MS,
});
const elapsedMs = performance.now() - started;
const after = processorTimes();

const text = report(
  { model: cpus()[0]?.model.trim() ?? 'Unknown processor', cores, limitMs: LIMIT_MS },
  timings,
  before === null || after === null
    ? null
    : otherPrograms(before, after, { elapsedMs, ownPid: process.pid }),
);
console.log(text);
const page = process.env.GITHUB_STEP_SUMMARY;
if (page !== undefined && page !== '') appendFileSync(page, `${text}\n`);
