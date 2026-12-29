// On some of GitHub's Windows machines whisper runs about ten times slower, while everything else there
// keeps its usual speed (docs/known-issues.md). This measures whether its threads are the reason. By
// default whisper takes every core of a four-core machine, and in our Windows build the threads wait for
// each other in a busy loop, so one core taken by another program would stall them all. Then a thread
// less must help, on a healthy machine too once one of its cores is kept busy. `../whisper-threads.ts`
// runs it.

/** The threads whisper-cli takes by itself on a machine with [cores] logical cores. */
const defaultThreads = (cores: number): number => Math.min(4, cores);

/**
 * The thread counts to time: whisper's own, down to one. A single thread waits for nobody, so it shows
 * how fast the machine itself is.
 */
export function threadCounts(cores: number): number[] {
  const most = defaultThreads(cores);
  return Array.from({ length: most }, (_, i) => most - i);
}

/** One whisper run; [ms] is null when it was stopped at the time limit. */
export interface Timing {
  threads: number;
  busyCore: boolean;
  ms: number | null;
}

export interface Machine {
  /** Transcribes the clip with [threads]; the time it took, or null when it was stopped at the limit. */
  whisper(threads: number): number | null;
  /** Keeps one core busy until the returned function is called. */
  occupyCore(): () => void;
  now(): number;
}

/**
 * Times whisper with each of [counts], alone and beside a busy core. Every round goes through all of
 * them, so a machine that gets slower or faster meanwhile does not favour one. No run starts after
 * [budgetMs]: a slow machine gives fewer rounds.
 */
export function timeWhisper(
  machine: Machine,
  counts: number[],
  { rounds, budgetMs }: { rounds: number; budgetMs: number },
): Timing[] {
  const timings: Timing[] = [];
  const end = machine.now() + budgetMs;
  for (let round = 0; round < rounds; round++) {
    for (const busyCore of [false, true]) {
      const release = busyCore ? machine.occupyCore() : () => {};
      try {
        for (const threads of counts) {
          if (machine.now() >= end) return timings;
          timings.push({ threads, busyCore, ms: machine.whisper(threads) });
        }
      } finally {
        release();
      }
    }
  }
  return timings;
}

/** The processor time a process has used since it started. */
export interface ProcessorTime {
  pid: number;
  name: string;
  ms: number;
}

/** Reads `Win32_Process` rows as JSON; Windows counts processor time in units of 100 ns. */
export function parseProcessorTimes(output: string): ProcessorTime[] {
  const rows = JSON.parse(output) as {
    ProcessId: number;
    Name: string;
    KernelModeTime: number;
    UserModeTime: number;
  }[];
  return rows.map((row) => ({
    pid: row.ProcessId,
    name: row.Name,
    ms: (row.KernelModeTime + row.UserModeTime) / 10_000,
  }));
}

export interface ProgramUse {
  name: string;
  /** The cores it kept busy on average. */
  cores: number;
}

const IDLE_PID = 0;
const LEAST_CORES = 0.01;

/**
 * The five busiest programs between two listings, by name. Programs that ended before the second one are
 * not in it: whisper itself, and anything else short-lived.
 */
export function otherPrograms(
  before: ProcessorTime[],
  after: ProcessorTime[],
  { elapsedMs, ownPid }: { elapsedMs: number; ownPid: number },
): ProgramUse[] {
  const earlier = new Map(before.map((row) => [row.pid, row]));
  const used = new Map<string, number>();
  for (const { pid, name, ms } of after) {
    if (pid === IDLE_PID || pid === ownPid) continue;
    const start = earlier.get(pid);
    // Windows reuses pids: a different name is a program that started meanwhile.
    const since = start?.name === name ? start.ms : 0;
    used.set(name, (used.get(name) ?? 0) + ms - since);
  }
  return [...used]
    .map(([name, ms]) => ({ name, cores: ms / elapsedMs }))
    .filter(({ cores }) => cores >= LEAST_CORES)
    .sort((a, b) => b.cores - a.cores)
    .slice(0, 5);
}

/** The result as Markdown, for the log and the run's page. [programs] is null where it is not measured. */
export function report(
  { model, cores, limitMs }: { model: string; cores: number; limitMs: number },
  timings: Timing[],
  programs: ProgramUse[] | null,
): string {
  const time = (ms: number | null): string =>
    ms === null ? `over ${limitMs / 1000}` : (ms / 1000).toFixed(1);
  const cell = (threads: number, busyCore: boolean): string => {
    const all = timings
      .filter((timing) => timing.threads === threads && timing.busyCore === busyCore)
      .map(({ ms }) => ms);
    if (all.length === 0) return 'not measured';
    const sorted = [...all].sort((a, b) => (a ?? Infinity) - (b ?? Infinity));
    const median = sorted[Math.floor(sorted.length / 2)] ?? null;
    return `${time(median)} s (${all.map(time).join(', ')})`;
  };
  const lines = [
    '### Whisper’s threads on this machine',
    '',
    `${model}, ${cores} logical cores. The median time for the 11-second test clip, and every run:`,
    '',
    '| Threads | Alone | With one core kept busy |',
    '| --- | --- | --- |',
    ...threadCounts(cores).map((threads) => {
      const label = threads === defaultThreads(cores) ? `${threads} (whisper’s default)` : threads;
      return `| ${label} | ${cell(threads, false)} | ${cell(threads, true)} |`;
    }),
  ];
  if (programs !== null) {
    lines.push(
      '',
      programs.length === 0
        ? `No other program used ${LEAST_CORES} cores or more meanwhile.`
        : `Other programs meanwhile, in cores: ${programs
            .map(({ name, cores }) => `${name} ${cores.toFixed(2)}`)
            .join(', ')}.`,
    );
  }
  return lines.join('\n');
}
