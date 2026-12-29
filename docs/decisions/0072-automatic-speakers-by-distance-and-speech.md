# 0072 — Automatic speakers: a fixed distance, and enough speech

Status: accepted, amends [0027](0027-auto-speaker-count-allows-one-speaker.md) and [0032](0032-speaker-distance-threshold-for-campplus.md) · Date: 2026-12-26

## Context

In auto mode the app merged different people into one speaker, and sometimes split one person into several.
Roadmap item 83 measured both on 13 public recordings with reference labels (198 minutes of scored speech), 4 of
them held out. The user corrected ten of them; three are meetings of the AMI corpus with its published labels.

The metrics, in whole milliseconds and pooled over the recordings:

- **Confusion**: the share of scored speech given to the wrong speaker, under the best one-to-one matching of
  speakers. 250 ms around every speaker change and overlapped speech are not scored.
- **Over-merges**: people who share their main speaker with someone else. **Over-splits**: the reverse.
- **Purity** falls with over-merging, **coverage** with over-splitting.

The rule of ADR 0027 caused most of the error. It cut the merge tree at its largest gap, and with two similar voices
and a very different one, the largest gap lies above the merge of the two similar ones. CAM++ told most of these
voices apart.

## Decision

- **The speakers are the clusters left after every merge below the distance threshold.** The largest-gap rule is
  deleted. The threshold stays at 0.5448 (ADR 0032): on the recordings every value from 0.525 to 0.575 met the target.
- **A speaker needs 6 s of speech**, or a tenth of all clustered speech when that is less. The segments of a smaller
  cluster go to the nearest speaker, like the short segments. When no cluster has that much, all of them count.
- **More speakers than the upload's limit** are joined, the closest first, until they fit. Which clusters count is
  decided once, before these joins:
  - When no cluster has enough speech, all of them are joined down to the limit: twelve voices of 3 s each give eight
    speakers at a limit of 8.
  - Otherwise a cluster with too little speech takes no place under the limit, not even when the joins put several of
    them together.
- A fixed speaker count works as before.
- **CAM++ stays** (ADR 0003). 3D-Speaker's ERes2Net had less confusion on the recordings, but it misjudged 16 of the
  616 LibriSpeech pairs of ADR 0032 against 5, merged more speakers on six further AMI meetings (2 against 1), and took
  twice the time.

## Measurements

Before is the rule of ADR 0027 (f0e11b13), after is this one (8edfe909), both with CAM++:

| Recordings | Confusion | Purity | Coverage | Over-merges | Over-splits |
| --- | --- | --- | --- | --- | --- |
| all 13 | 9.41% → 2.08% | 90.93% → 99.08% | 98.83% → 97.94% | 15 → 3 | 10 → 13 |
| the 9 used for tuning | 8.31% → 1.40% | 91.53% → 99.02% | 99.31% → 98.72% | 9 → 3 | 8 → 6 |
| the 4 held out | 11.22% → 3.20% | 89.95% → 99.18% | 98.03% → 96.67% | 6 → 0 | 2 → 7 |
| six further AMI meetings | 22.48% → 12.01% | 77.49% → 90.18% | 94.02% → 88.57% | 8 → 1 | 8 → 18 |

No recording of the 13 got more than 0.71 percentage points worse. The embedding and clustering time rose by 0.9%,
measured at 2613b13b.

At 2613b13b the held-out confusion was 3.16%. There, clusters with too little speech could still take a speaker's place
together. The review of item 83 led to that being fixed, which moved 1.5 s of one held-out meeting to a wrong speaker and
changed no other recording. The fix was kept because it is the rule decided here; no setting was chosen by a held-out
score.

## Consequences

- **Meetings get more extra speakers than before.** The held-out over-splits miss the limit of 2 set beforehand. The
  user accepted that: an extra speaker is merged in one step, but wrongly merged people are separated segment by
  segment.
- **The held-out confusion missed its limit too**: 3.16% at the final check and 3.20% now, against at most 3% set
  beforehand. Between 3% and 5.6% the decision was the user's, who accepted it both times.
- Someone with a single short sentence is given to another speaker, unless the recording is short.
- Most of the error left in meetings comes from giving a whole whisper segment to one speaker. Roadmap item 113 takes
  that up.
- The recordings are public ones, so the numbers may not carry over fully to the user's own audio.
- The recordings, their labels and the per-recording scores stay in the git-ignored `workspaces/recordings/`.
  `gradle evalBaseline` scores such a directory with the app's own pipeline.
- Item 83 allowed Python for its exploration, as an exception to
  [ADR 0063](0063-app-is-the-behavioral-reference.md). It was not needed: every measurement ran in Kotlin.
