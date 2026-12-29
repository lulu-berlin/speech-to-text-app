# 83 — Diarization accuracy: fewer wrongly merged and wrongly split speakers in automatic detection

Status: done (roadmap item 83, approved 2026-12-26)
Depends on: [73](speaker-reassignment.md) (reassigning speakers: the reference labels
are made by correcting the app's output, which needs moving segments between speakers as well as
merging)
Blocks: —

## Goal

The speakers the app detects on its own match the people who actually spoke more often: distinct
speakers collapse under one id less often (over-merging) **and** one speaker is spread over several
ids less often (over-splitting). Both are measured on a labelled set of the user's real recordings
against today's pipeline, and only changes the measurement supports are adopted.

## Evidence

- **User report 2026-10-14**: diarization sometimes puts distinct speakers under one id and
  sometimes splits one speaker across ids; re-running reproduces the same result for the same input.
- **Today's pipeline** (one decision per stage, all hard-coded):
  - one CAM++ embedding per whisper segment (`diarization/Embeddings.kt:22-39`, ADR 0003), taken
    over one window per segment: shorter than 2 s zero-padded with the segment centered, longer than
    20 s cut to the centered 20 s (`diarization/EmbeddingWindows.kt:4,7,24`);
  - segments shorter than 0.5 s are not clustered and are later rescued to the nearest speaker
    centroid (`diarization/SpeakerIds.kt:10-13,36,51-54`);
  - average-linkage (UPGMA) clustering on cosine distance (`diarization/Clustering.kt:20`, ADR 0037);
  - the speaker count: one speaker when the last merge is below `SPEAKER_DISTANCE_THRESHOLD = 0.5448`
    (`Clustering.kt:11,33`, ADR 0032), otherwise the largest gap among the last `maxSpeakers` merge
    heights (`Clustering.kt:35,41-44`, ADR 0027).
- **The threshold was calibrated on studio speech**: 18 LibriSpeech clips of 6 readers (ADR 0032),
  not on recordings like the user's.
- **A segment has exactly one speaker.** Clustering labels whole whisper segments, so a speaker change
  inside one segment cannot be represented: that segment's speech is attributed to one person, which
  looks like over-merging. whisper-cli runs without word-level or maximum-length options
  (`transcribe/WhisperCommand.kt:18`), so a segment can span a turn change — `[inference]`, to be
  measured on the labelled set.
- **Long segments are judged by their middle**: past 20 s only the centered 20 s are embedded, so a
  second speaker outside that window is invisible to clustering.
- **Short segments get weak embeddings**: a 0.5–2 s segment is mostly zero padding inside its 2 s
  window, a plausible source of wrong assignments in both directions — `[inference]`, to be measured.
- **Diagnostics exist**: `diarization/SpeakerSummary.kt` logs each speaker's segment count and
  within-speaker cosine similarity, useful for explaining a score but not a score itself.
- **Fixed-count mode** (per upload) is today's workaround when the automatic count is wrong.
- **The embedding model is one of a family**: today's CAM++ export comes from sherpa-onnx's
  speaker-recognition release (`nix/models.nix:14-17`), which also carries 3D-Speaker's ERes2Net,
  WeSpeaker's ResNet and NeMo's TitaNet exports, each under its own licence
  (<https://github.com/k2-fsa/sherpa-onnx/releases/tag/speaker-recongition-models>). The models'
  cosine distances differ, so each needs its own threshold, and only those sharing CAM++'s Kaldi
  fbank front-end are drop-ins for `Embeddings.kt` — `[inference]`, to be checked per model.
- **Speaker-segmentation models exist**: `pyannote/segmentation-3.0` (MIT licence; gated on Hugging
  Face, also exported to ONNX by sherpa-onnx) detects speaker changes and overlapped speech in the
  audio itself, independent of whisper's segments
  (<https://k2-fsa.github.io/sherpa/onnx/speaker-diarization/models.html>). It is the model-level
  answer to "one speaker per whisper segment".
- This work was the second half of item 73 until 2026-10-29; there its only success measure
  ("separates the speakers in a measured share of the cases that fail today") covered
  over-merging, and the named metric (cluster purity) cannot see over-splitting.

## Decided (carried over from item 73's consultation, 2026-10-28)

- **The user's recordings stay local**: only the metric definitions, aggregate scores and
  synthetic/licensed clips are committed; the LibriSpeech fixtures remain the controls.
- **The levers are decided by the measured scores** on that set, not in advance.

## Decided (consultation, 2026-10-29)

- **The labelled set lives in `.devenv/state/stt-eval/`** (the user): already git-ignored by
  `.devenv*`, inside the checkout the agents' sandbox can read; no new ignore rule. Moved on 2026-12-26 to
  `workspaces/recordings/` in the main checkout (the user), so that it outlives this item's worktree.
- **Success is both directions down, with a bounded regression** (the user): over-merge and
  over-split counts both go down (or one stays equal), speaker confusion improves, and no recording
  gets worse by more than a tolerance. The target and the tolerance are fixed from the baseline,
  with the user, before any lever is tried.
- **Speaker changes inside one whisper segment: measure first** (the user): the baseline reports how
  often a segment spans two reference speakers, and the segmentation model is compared from the start
  (below). Whether to split stored segments is decided after those numbers, possibly as its own item;
  until then this item does not change stored segments.
- **Runtime budget: up to +50%** diarization time on the labelled set (the user).
- **The per-task sensitivity control is decided after the measurement** (the user): only if the
  automatic rule cannot be fixed well enough.
- **New tasks only** (the user): existing tasks keep their speakers; a re-diarize action would be
  a separate item.
- **After 1.0** (the user): not a release gate of item 78.
- **e2e: a two-speaker journey test** (the user, ADR 0046): the journey's two-speaker clip (item 09's
  fixture: LibriSpeech speakers 1089, 1188, 1089 back to back, `e2e/lib/fixtures.ts:150`) comes out
  as exactly two speakers with their three turns.
- **Python is allowed for the exploration only, and removed once the results are in** (the user):
  model comparisons, segmentation trials and fine-tuning may use Python. The code lives in the
  git-ignored `.devenv/state/stt-eval/` (item 75's guard skips `.devenv`, so the docs checks stay
  green), is never committed, and is deleted when the results are recorded. The app, its build and
  its tests stay Python-free (AGENTS.md, ADR 0063); whatever is adopted runs in Kotlin on ONNX
  Runtime (ADR 0003), and the final numbers come from the Kotlin harness on the shipped pipeline.
  This exception to ADR 0063 is recorded in this item's ADR.
- **The exploration's Python environment is a Nix shell file in `.devenv/state/stt-eval/`** (the
  user): never committed, entered by whoever runs the scripts; `devenv.nix` stays untouched.
- **Fine-tuning runs on the user's machine** (the user): the agent prepares the scripts and the exact
  commands, the user runs them (GPU) and reports the results and where the exported ONNX file is.
- **A model fine-tuned on the user's recordings is a local override only** (the user): used by the
  user's own install through `STT_SPEAKER_MODEL`, never committed, pinned or published. Everyone else
  gets the best published model the comparison finds.
- **The comparison is broad, and pyannote is in it from the start** (the user): embedding models from
  each family in the release — 3D-Speaker, WeSpeaker and NeMo, including NeMo's different front-end —
  but not necessarily every export; `pyannote/segmentation-3.0` is compared from the first trials.
- **The reference labels are the app's output, corrected** (the user, 2026-10-30): the user corrects
  each recording's diarization in the transcript view (merge, reassign, rename), a Kotlin tool in the
  backend's test sources exports it to one `speaker start end` line per turn, and the user then
  splits each mixed segment by hand in the exported file at the speaker change. The labels keep the
  changes inside whisper segments, so the mixed-segment share and the segmentation model stay
  measurable. The number of recordings and the held-out part are chosen with the user when the set
  is built.

## Decided (workspace checkpoints, 2026-11-06)

- **The metric definitions** (the user, cycle 1): time in whole milliseconds. Not scored: ±250 ms
  around every reference turn boundary (NIST md-eval's collar) and reference time with no speaker or
  more than one. *Scored time* is the rest; *attributed time* the scored time with exactly one
  hypothesis speaker. **Speaker confusion** = attributed time whose hypothesis speaker is not the
  one the optimal one-to-one speaker mapping (Hungarian, maximal overlap) gives its reference
  speaker, over scored time; missed speech and false alarms are not reported (whisper's segments
  decide the speech, and this item does not change them). **Purity** = per hypothesis speaker its
  largest overlap with one reference speaker, summed, over attributed time (falls with
  over-merging); **coverage** the same per reference speaker (falls with over-splitting).
  **Over-merge count** of a recording: each reference speaker's majority hypothesis speaker; per
  hypothesis speaker, the number of reference speakers that have it, minus one, summed.
  **Over-split count**: the same the other way round. Majority ties go to the first speaker in label
  order. **The aggregate over recordings is pooled** (cycle 5, as md-eval pools): their times and
  counts summed, then divided, so each recording weighs by its time; a recording with no attributed
  time is left out (it scores confusion 0, purity 1, coverage 1 on its own).
- **The labelled set is 12 recordings, 4 of them held out** (the user, cycle 2; 13 and public
  recordings since 2026-12-25, below): the held-out four
  are never used to calibrate a threshold, learn an adaptation or fine-tune a model.
- **Each recording reaches the harness as three files keyed by its name** (the user, 2026-11-06;
  superseded 2026-12-24 by `turns.json` and `ref.srt`, below): the
  audio, `<name>.segments.tsv` (the app's unedited segmentation, `start<TAB>end<TAB>text`) and
  `<name>.ref.tsv` (the corrected turns, `speaker<TAB>start<TAB>end[<TAB>text]`; seconds with three
  decimals). Overlapped speech is two lines over the same interval. The harness reads only that
  directory, so it runs on any machine without the labelling database and needs no task ids; the
  export command writes both text files.

## Decided (workspace checkpoint, 2026-12-24)

- **The runtime is the embedding's and the clustering's** (the user): decoding and loading the model
  are not in it, in the baseline and in every compared configuration, so the +50% budget applies to
  that time.
- **A recording's label file is the corrected task's turns, saved from the app** (the user): the audio
  and `<name>.turns.json`, the answer of `GET /api/tasks/{id}/turns`, whose segments a speaker
  correction never changes and whose turns are the reference. `<name>.ref.srt`, the app's SRT download
  split by hand, replaces those turns when a speaker changes inside a segment, which the app cannot
  split; overlapped speech is two cues over the same interval. They replace the `.tsv` files, so the
  labelling machine needs neither this branch nor an export command. `held-out.txt` in the same
  directory names the held-out recordings.

## Decided (workspace checkpoint, 2026-12-25)

- **The labelled set is 13 public recordings, 4 of them held out** (the user), instead of 12 of the
  user's own: he has none for most of the cases. Three are meetings of the AMI corpus (CC BY 4.0) with
  its published word-level labels as reference; the user corrected the other ten in the app. The
  results may therefore not fully carry over to his own audio. The held-out four — a meeting recorded
  with a table microphone, a two-person conversation, a group and a single speaker — were chosen
  before any score of theirs was seen.
- **Speaker changes at an edited segment are left out of the reference** (the user): where a speaker
  changes inside a segment, the user moved the text into the neighbouring segment, so the change's
  time is unknown. The segments on both sides of such a change are not scored (46 edited segments in
  5 recordings, about 10 minutes, 4% of the audio). They are still diarized. These changes are
  therefore missing from the mixed-segment share, so whether splitting segments would help is judged
  on the AMI meetings only.
- **A label that is not a person** (music, noise) is left out of the reference too.

## Baseline (2026-12-25)

`gradle evalBaseline` at f0e11b13 with the shipped configuration: CAM++ (sha256 `357a834f…`), speakers
auto, at most 8, distance threshold 0.5448, segments under 500 ms not clustered, ONNX Runtime's default
threads.

| Set | Scored s | Confusion | Purity | Coverage | Over-merges | Over-splits |
| --- | --- | --- | --- | --- | --- | --- |
| all 13 | 11904.050 | 9.41% | 90.93% | 98.83% | 15 | 10 |
| the 9 not held out | 7419.585 | 8.31% | 91.53% | 99.31% | 9 | 8 |

- **Mixed segments**: 325 of 2827 (11.50%), 1459.800 of 13376.560 s (10.91%). Only the three AMI
  meetings measure this: 323 of 868 (37.2%), 1451.620 of 2893.580 s (50.2%), short interjections
  included.
- **Runtime**: 284.408 s for all 13 and 148.106 s for the 9, in the agents' sandbox on the CPU. It
  varies with the machine's load: over three runs of the same code the 9 took 126 to 183 s, so one run
  per configuration cannot decide the +50% budget.
- **The floor of one speaker per segment** on the 9: 0.20% confusion (14.8 of 7419.6 s) when every
  segment has its best single reference speaker, computed outside the harness. Splitting segments could
  therefore gain little on this score.

## Target (the user, 2026-12-25, fixed before any lever was tried)

- **The 9 recordings not held out**: confusion at most 2%, ideally 1%; over-merges at most 4;
  over-splits at most 8. If the levers stall above 2%, the best result goes to the user, who decides.
- **The held-out 4**, scored only for the final choice: confusion at most 3% passes, between 3% and
  5.6% the user decides, above 5.6% is not adopted; over-merges at most 3; over-splits at most 2. Their
  baseline is 11.22% confusion, 6 over-merges and 2 over-splits.
- **Every one of the 13**: confusion at most 1 percentage point above its baseline.
- **Runtime**: at most +50%, baseline and changed configuration run back to back, three times each,
  comparing the fastest runs.

## Compared configurations (2026-12-25/26)

Each embedding model with the new speaker rule (cycles of 2026-12-25) on the 9 recordings not held out, at
its own best distance threshold and at least 6 s of speech per speaker. Trial runs around d35ef0d6 through the
app's own fbank and clustering; no Python was needed.

| Embedding model | Confusion | Over-merges | Over-splits |
| --- | --- | --- | --- |
| CAM++ English (shipped) | 1.40% | 3 | 5 |
| 3D-Speaker ERes2Net English | 0.90% | 1 | 6 |
| 3D-Speaker ERes2Net base, Chinese | 1.33% | 2 | 10 |
| 3D-Speaker ERes2NetV2, Chinese | 1.91% | 3 | 9 |
| 3D-Speaker CAM++, Chinese and English | 2.05% | 4 | 8 |
| 3D-Speaker CAM++, Chinese | 3.47% | 0 | 12 |
| WeSpeaker ResNet34 | 4.20% | 2 | 15 |
| WeSpeaker CAM++ | 4.22% | 2 | 18 |

- **Not measured**: NeMo's models (another front-end), WeSpeaker's three largest (its family did poorly),
  and adapting or fine-tuning a model. The user dropped them on 2026-12-26: another embedding model gains
  little while a segment has one speaker (below).
- **Two models combined** gave 0.84% at best; a second pass moving each segment to its nearest speaker
  gave nothing.
- **ERes2Net is not adopted.** At 0.60 it misjudges 16 of the 616 LibriSpeech pairs (CAM++ 5), three of them
  whole clips (CAM++ none), and no threshold brings it below 11. On six further AMI meetings (2026-12-26;
  ES2002a, ES2011a, IS1000a, IS1008a, TS3004a, TS3005a, no speaker in common with the labelled set) the rule
  fixed before the run was: less confusion and no more over-merges, otherwise CAM++ stays.

| Six AMI meetings, 3956.880 s scored | Confusion | Over-merges | Over-splits | Runtime |
| --- | --- | --- | --- | --- |
| Baseline (f0e11b13) | 22.48% | 8 | 8 | |
| CAM++ 0.5448, new speaker rule | 12.01% | 1 | 18 | 78.5 s |
| ERes2Net 0.60, new speaker rule | 11.27% | 2 | 22 | 179.2 s |

- **On those meetings one speaker per segment costs 5.80% confusion** even with the best speaker for every
  segment, about half of the 12.01%. The 0.20% floor of the 9 recordings does not carry over to meetings.
  Their segments come from whisper on the sandbox's CPU and may be longer than the user's.
- **Splitting segments is its own item** (the user, 2026-12-26): [113](../../roadmap/113-split-segments-at-speaker-changes.md).
- **Where the rest of the error comes from** (trial runs at 051cefac, CAM++, confusion):

  | One speaker per segment | The 9 recordings | Six AMI meetings |
  | --- | --- | --- |
  | Shipped rule | 1.40% | 12.02% |
  | The best threshold for each recording | 1.13% | 10.93% |
  | Told who the speakers are (nearest centroid of their other segments) | 0.74% | 9.14% |
  | The same with ERes2Net | 0.65% | 8.62% |
  | The best speaker for every segment | 0.21% | 6.17% |

  Clustering only longer segments, weighting them by length, centering the embeddings and smoothing over time
  gave at best 1.45% and 11.16%. Neither the grouping nor the embedding model holds the meetings back most, but
  the one speaker per segment. `pyannote/segmentation-3.0` with split segments reaches 4.69% there: item 113.

## Final check (2026-12-26)

The new speaker rule with CAM++ at 2613b13b against the baseline f0e11b13, all 13 recordings, run alternately
three times each; the scores were the same in every run. No setting was changed after it; the review corrected
the rule at the speaker limit (below).

| Set | Confusion | Purity | Coverage | Over-merges | Over-splits |
| --- | --- | --- | --- | --- | --- |
| all 13 | 9.41% → 2.07% | 90.93% → 99.09% | 98.83% → 97.96% | 15 → 3 | 10 → 13 |
| the 9 not held out | 8.31% → 1.40% | 91.53% → 99.02% | 99.31% → 98.72% | 9 → 3 | 8 → 6 |
| the held-out 4 | 11.22% → 3.16% | 89.95% → 99.22% | 98.03% → 96.71% | 6 → 0 | 2 → 7 |

- **The 9**: every limit met.
- **The held-out 4**: over-merges pass; confusion is between 3% and 5.6%, so the user decides;
  **over-splits miss their limit** (7, at most 2).
- **Every recording**: at most 0.71 percentage points worse, within the tolerance.
- **Runtime**: fastest run 144.841 s → 146.116 s, +0.9%.
- The held-out 4 have now been seen, and the six AMI meetings were used for the trials above: a further change
  needs new held-out recordings.
- **Adopted** (the user, 2026-12-26): it counts as an improvement although the splits are less accurate, and the
  search for better accuracy goes on in item 113.

### After the review (2026-12-26)

The review found that voices with too little speech were joined into one speaker when there were more of them than
the speaker limit. The cycle that fixed it also stopped such voices from taking a speaker's place together. Both were
rescored once at 8edfe909, as a regression check:

- **The reviewed bug's fix alone** changes no score of the one recording that moved.
- **With both**, one held-out meeting goes from 8.79% to 9.14% confusion, 1.5 s of speech. The other 12 recordings and
  the six AMI meetings keep their scores.
- **The held-out 4**: 3.20% confusion, 99.18% purity, 96.67% coverage, 0 over-merges, 7 over-splits. **All 13**: 2.08%,
  99.08%, 97.94%, 3 and 13. No verdict above changes.
- **The user kept both**, knowing these numbers: the rule follows ADR 0072, and dropping it for this score would be
  choosing by the held-out recordings.
- **Runtime** was not measured again with the three alternating runs. On that meeting, single runs took 8.5 s before
  the review's fixes and 8.8 to 9.8 s after them, on a loaded machine.

## Proposal

1. **A labelled local set and a scoring harness.** The user's recordings with reference speaker
   labels (who spoke from when to when) stay local, in a git-ignored location inside the repository,
   and are never committed. A scoring tool in the backend's test sources (Kotlin; no Python, ADR 0063)
   scores a diarization against the reference: diarization error rate's speaker-confusion part (with
   a collar around turn boundaries), purity (how wrongly merged) and coverage (how wrongly split), and
   per recording the over-merge and over-split counts. Only the metric definitions, synthetic clips
   and the aggregate scores are committed.
2. **A baseline**: today's pipeline scored on the set, recorded before anything changes.
3. **Levers, each measured against the baseline**, adopted only when the numbers support them:
   - the count rule: the threshold and the gap window recalibrated on the set;
   - short segments: the window minimum and its padding, the 0.5 s clustering cutoff, the rescue
     rule;
   - long segments: several windows across the segment instead of the centered 20 s, so its
     embedding represents all of it;
   - speaker changes inside one segment: measured in the baseline; acting on them is decided after it
     (see Decided);
   - clustering: a re-assignment pass after the cut (each segment to its nearest speaker centroid),
     or another linkage;
   - **another embedding model**: the candidates from the same ONNX family, each scored with its
     own recalibrated threshold; adoption needs a licence that permits redistribution, a size and a
     runtime within the budget, a front-end `Embeddings.kt` can run, and a pin in `nix/models.nix`
     and `versions.json` (a new model supersedes ADR 0003's choice);
   - **a speaker-segmentation model** (`pyannote/segmentation-3.0`) that finds speaker changes
     inside whisper segments, compared from the first trials (see Decided);
   - **adapting one model to the recordings**: first without retraining (embedding centering,
     whitening or LDA/PLDA, a few parameters learned from embeddings, applied in Kotlin); then, if
     the numbers point there, fine-tuning the model's weights in the exploration, exported back to
     ONNX. Fine-tuning needs held-out recordings it never trained on, and a model trained on the
     user's recordings is a local override only (see Decided).
4. **Runtime**: diarization time on the set recorded for every adopted change, within +50%.
5. **An ADR** records the metrics, the baseline, the chosen configuration and the before/after.

## Open questions

None. (All settled 2026-10-29/30, see "Decided (consultation, 2026-10-29)".)

## Test list (approved; behaviors only)

- [x] The scoring harness scores a diarization against reference labels — speaker confusion, purity,
      coverage, over-merge and over-split counts — matching hand-derived scores on a synthetic case
- [x] Today's pipeline is scored on the labelled local set: the aggregate baseline, including the
      share of whisper segments that span two reference speakers, is recorded, and no recording or
      label file is tracked
- [x] Each compared configuration — embedding models of the 3D-Speaker and WeSpeaker families with their
      own calibrated thresholds, and the segmentation model — is scored on the same set with the same
      metrics, and its aggregate scores are recorded, with the runtime of those that came close. NeMo's
      models and adapting one model were dropped by the user on 2026-12-26
- [x] The adopted configuration, run by the app's own Kotlin pipeline, improves the labelled set by
      the agreed target in both directions (over-merging and over-splitting) and makes no recording
      worse beyond the agreed tolerance. Except the held-out over-splits (7, at most 2) and confusion
      (3.16%, 3.20% after the review; at most 3%), which the user accepted on 2026-12-26
- [x] ~~A locally fine-tuned model, when one is produced, runs as the user's `STT_SPEAKER_MODEL`
      override and is scored on recordings it was not trained on; it is never tracked or published~~
      Dropped by the user on 2026-12-26: no model was fine-tuned
- [x] The LibriSpeech controls keep the separation they have today: at the shipped threshold at most 5 of the
      616 pairs of clips and excerpts are misjudged, none among the whole clips and the 5 s excerpts
- [x] Diarization runtime on the labelled set stays within +50% of the baseline (+0.9%)
- [x] (e2e, ADR 0046) The journey's two-speaker clip comes out as exactly two speakers with their
      three turns (`e2e/tests/09-merge.spec.ts`)
- [x] When the results are recorded, no Python file is tracked and the exploration's Python is
      deleted from `.devenv/state/stt-eval/` (none was written)
- [x] (must not break) Fixed-count mode, rename, merge and reassign, and the existing diarization suites
      stay green
- [x] (discovered, cycle 1) Reference time where two speakers overlap is not scored
- [x] (discovered, cycle 1) A speaker with no attributed time has no majority speaker and counts
      towards neither over-merge nor over-split
- [x] (discovered, cycle 1) A recording with no attributed time scores confusion 0, purity 1 and
      coverage 1, and weighs nothing in the aggregate
- [x] (discovered, cycle 1) The export tool writes one `speaker start end` line per turn of a
      corrected task, as the transcript view shows it (merges resolved, stored names)
- [x] (discovered, cycle 1) A reference file parses back into labelled turns, speaker names with
      spaces included
- [x] (discovered, cycle 3) A malformed reference line (fewer than three fields, a time that is not a
      number, an end not after its start) fails naming its line number
- [x] (discovered, cycle 7) The share of whisper segments that span two reference speakers is counted,
      by segment count, by duration and as extra speakers per segment
- [x] (discovered, 2026-12-24) The baseline report gives one row per recording and the pooled
      aggregate, including the mixed-segment share and the diarization runtime; a recording with a
      missing file fails naming the file, and a held-out recording is marked and left out of
      calibration runs
- [x] (discovered, 2026-12-24) The baseline runner scores a labels directory with the app's own FFmpeg
      decoding, embedding and clustering (speakers auto, `maxSpeakers` 8): LibriSpeech 1089/1188/1089
      joined comes out without an error. A malformed line fails naming its file and line, two audio
      files for one recording fail, and the printed report names its commit and configuration
- [x] (discovered, 2026-12-24) A recording given as its audio and `<name>.turns.json` is scored against
      the corrected speakers in that file, or against `<name>.ref.srt` when there is one. A malformed SRT
      block fails naming the file and line, and a `turns.json` that is broken or has no speakers fails
      naming the file. Replaces the `.tsv` files and the export of the items above
- [x] (discovered, 2026-12-25) In auto mode the speakers are the clusters at least the distance threshold
      apart: two similar voices and a very different one come out as three speakers, where the largest
      jump between merge heights gave two. More clusters than the speaker limit are joined, the closest
      first, until it fits. The largest-jump rule and its test ("the larger gap lower in the tree is
      ignored") are deleted, with the user's approval
- [x] (discovered, 2026-12-25) In auto mode a voice with too little speech is no speaker, and its segments
      go to the nearest one: a speaker needs 6 s, or a tenth of all speech in a short recording. Such a
      voice takes no place under the speaker limit, and the printed report names the minimum
- [x] (discovered, review of 2026-12-26) When no voice has enough speech and there are more voices than the
      speaker limit, all of them count and are joined down to the limit, the closest first: twelve voices
      of 3 s each with at most 8 speakers give eight, not one. Voices with too little speech that these
      joins put together take no speaker's place either

## Acceptance criteria

- The baseline, every compared configuration and the adopted one are measured on the labelled set in
  both directions; the adopted configuration meets the agreed target and runs in the app's Kotlin
  pipeline; an ADR records the numbers, the choice and the exploration-only Python exception.
- No recording, label file, Python file or model trained on the user's recordings is committed or
  published.
- All test-list items ticked and green; user approved the diff.

## Approval log

- 2026-10-29: filed as a draft by the root agent at the user's request, from the detection half of
  item 73 (moved here) and the review of the pipeline's limits (one speaker per whisper segment, the
  centered 20 s window, padded short windows, a studio-calibrated threshold). Not yet discussed.
- 2026-10-29/30: consultation with the user: labelled set in `.devenv/state/stt-eval/`; success is
  both directions down with a tolerance fixed from the baseline; +50% runtime; mixed segments
  measured first; sensitivity control after the measurement; new tasks only; after 1.0; a
  two-speaker e2e; a broad model comparison with pyannote from the start; adaptation and fine-tuning
  as levers, fine-tuning on the user's machine with a local-only result; exploration-only Python in
  a Nix shell in the ignored directory, deleted after the results; reference labels by correcting
  the app's output, exported and hand-split at mixed segments (so the item depends on item 73's
  split). Test list approved as written; status set to spec-approved.
- 2026-12-26: the user adopted the speaker rule although the held-out over-splits miss their limit, dropped
  NeMo's models, adapting and fine-tuning from the test list, and moved splitting segments to item 113.
  [ADR 0072](../decisions/0072-automatic-speakers-by-distance-and-speech.md) records the decision. Status
  set to in-review.
- 2026-12-26: the root agent's review at 71dbcc93 requested changes: a bug in the speaker limit, recording names
  in item 113, and two documents to complete. Done in one cycle, one refactor and the document corrections; the
  user chose the related fix, the closest-voices test and the refactor, and kept the changed held-out score. At
  8edfe909: `gradle check` 487 tests, 0 failed, 1 skipped; `gradle integrationTest` 0 failed; `pnpm --dir docs
  test` green. Status set to in-review.
- 2026-12-26: the root agent's second review at 1bc790d5 approved the item; the user approved the pull request's
  preparation. Status set to done.
