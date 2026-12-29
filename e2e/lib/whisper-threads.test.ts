import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
  otherPrograms,
  parseProcessorTimes,
  report,
  threadCounts,
  timeWhisper,
  type Timing,
} from './whisper-threads.ts';

test('the thread counts go from whisper’s own default down to one', () => {
  assert.deepEqual(threadCounts(4), [4, 3, 2, 1]);
  assert.deepEqual(threadCounts(2), [2, 1], 'never more threads than cores');
  assert.deepEqual(threadCounts(16), [4, 3, 2, 1], 'whisper-cli takes four at most by itself');
});

/** A machine that logs what is asked of it; each whisper run takes [msPerRun]. */
function fakeMachine(msPerRun: number, whisper?: (threads: number) => number | null) {
  const log: string[] = [];
  let now = 0;
  return {
    log,
    now: () => now,
    occupyCore: () => {
      log.push('occupy');
      return () => log.push('release');
    },
    whisper: (threads: number) => {
      log.push(String(threads));
      now += msPerRun;
      return whisper === undefined ? msPerRun : whisper(threads);
    },
  };
}

test('every round times each thread count alone and beside a busy core', () => {
  const machine = fakeMachine(1_000);
  const timings = timeWhisper(machine, [2, 1], { rounds: 2, budgetMs: 60_000 });
  const round = ['2', '1', 'occupy', '2', '1', 'release'];
  assert.deepEqual(machine.log, [...round, ...round], 'a machine that changes hits every count');
  assert.deepEqual(timings.slice(0, 4), [
    { threads: 2, busyCore: false, ms: 1_000 },
    { threads: 1, busyCore: false, ms: 1_000 },
    { threads: 2, busyCore: true, ms: 1_000 },
    { threads: 1, busyCore: true, ms: 1_000 },
  ]);
});

test('the busy core is given back when whisper fails', () => {
  let runs = 0;
  const machine = fakeMachine(1_000, () => {
    runs += 1;
    if (runs === 3) throw new Error('whisper-cli ended with 1');
    return 1_000;
  });
  assert.throws(
    () => timeWhisper(machine, [2, 1], { rounds: 1, budgetMs: 60_000 }),
    /ended with 1/,
  );
  assert.equal(machine.log.at(-1), 'release');
});

test('a slow machine stops at the budget and keeps what it measured', () => {
  const machine = fakeMachine(20_000);
  const timings = timeWhisper(machine, [4, 3, 2, 1], { rounds: 3, budgetMs: 100_000 });
  assert.equal(timings.length, 5, 'the run that starts at 100 s is not started');
  assert.equal(machine.log.at(-1), 'release');
});

const machineName = { model: 'AMD EPYC 7763 64-Core Processor', cores: 4, limitMs: 60_000 };

test('the report gives the median and every time, for both cases', () => {
  const timing = (threads: number, busyCore: boolean, ...times: (number | null)[]): Timing[] =>
    times.map((ms) => ({ threads, busyCore, ms }));
  const text = report(
    machineName,
    [
      ...timing(4, false, 1_250, 1_100, 9_000),
      ...timing(4, true, 14_000, null, null),
      ...timing(3, false, 1_300),
    ],
    [],
  );
  assert.match(text, /AMD EPYC 7763 64-Core Processor, 4 logical cores/);
  assert.match(
    text,
    /^\| 4 \(whisper’s default\) \| 1\.3 s \(1\.3, 1\.1, 9\.0\) \| over 60 s \(14\.0, over 60, over 60\) \|$/m,
    'the times keep their order, and a stopped run counts as slower than any other',
  );
  assert.match(text, /^\| 3 \| 1\.3 s \(1\.3\) \| not measured \|$/m, 'the budget ended there');
});

test('the report names the other programs, or says that none stood out', () => {
  assert.match(report(machineName, [], []), /No other program used/);
  assert.match(
    report(machineName, [], [{ name: 'MsMpEng.exe', cores: 0.834 }]),
    /MsMpEng\.exe 0\.83/,
  );
  assert.doesNotMatch(report(machineName, [], null), /program/, 'not measured on this platform');
});

// `Get-CimInstance Win32_Process | Select-Object ProcessId,Name,KernelModeTime,UserModeTime |
// ConvertTo-Json -Compress`: processor time in units of 100 ns.
const cim = (...rows: [number, string, number, number][]): string =>
  JSON.stringify(
    rows.map(([ProcessId, Name, KernelModeTime, UserModeTime]) => ({
      ProcessId,
      Name,
      KernelModeTime,
      UserModeTime,
    })),
  );

test('processor time is read as Windows reports it', () => {
  assert.deepEqual(parseProcessorTimes(cim([4120, 'MsMpEng.exe', 10_000_000, 25_000_000])), [
    { pid: 4120, name: 'MsMpEng.exe', ms: 3_500 },
  ]);
});

test('other programs are listed by the cores they used meanwhile, the busiest first', () => {
  const second = 10_000_000;
  const before = parseProcessorTimes(
    cim(
      [0, 'System Idle Process', 900 * second, 0],
      [10, 'svchost.exe', 5 * second, 0],
      [11, 'svchost.exe', 7 * second, 0],
      [20, 'MsMpEng.exe', 100 * second, 50 * second],
      [30, 'explorer.exe', 40 * second, 0],
      [40, 'finished.exe', 500 * second, 0],
    ),
  );
  const after = parseProcessorTimes(
    cim(
      [0, 'System Idle Process', 930 * second, 0],
      [10, 'svchost.exe', 6 * second, 0],
      [11, 'svchost.exe', 8 * second, 0],
      [20, 'MsMpEng.exe', 104 * second, 54 * second],
      [30, 'explorer.exe', 40 * second, 0],
      // Started meanwhile, one of them with the pid of a program that ended.
      [40, 'TiWorker.exe', 4 * second, 0],
      [50, 'node.exe', 9 * second, 0],
    ),
  );
  assert.deepEqual(otherPrograms(before, after, { elapsedMs: 10_000, ownPid: 50 }), [
    { name: 'MsMpEng.exe', cores: 0.8 },
    { name: 'TiWorker.exe', cores: 0.4 },
    { name: 'svchost.exe', cores: 0.2 },
  ]);
});
