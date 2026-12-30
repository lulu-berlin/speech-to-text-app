# 0074 — Segments are split where the speaker changes, by whisper's word times and a speaker-change model

Status: accepted, extends [0003](0003-kotlin-diarization-campplus-onnx.md) and [0072](0072-automatic-speakers-by-distance-and-speech.md) · Date: 2026-12-30

## Context

A whisper segment has exactly one speaker, so a change of speaker inside it cannot be shown. In six AMI meetings 15.7% of
the words are under the wrong person, and part of that remains however well the speakers are found. The app also finds five
to eight speakers in those meetings, where there are four.

Splitting a segment's text needs the time of every word. whisper-cli's plain token times are not good enough: splitting by
them made the transcript worse. Its `-dtw` times are (97% of the words within 0.5 s), but `-dtw` works only with flash
attention off, and only when it names the kind of the model that runs. With the wrong name whisper-cli transcribes nothing.

## Decision

- **Segments are split at the words where the speaker changes**, preferably after a sentence. Short replies get their own
  segment. Existing transcripts stay as they are.
- **`pyannote/segmentation-3.0` finds who speaks when** (6 MB, MIT licence, on ONNX Runtime). CAM++ still says who the
  voices are.
- **Every transcription runs with flash attention off**, also with the speakers off.
- **The app reads the model's kind from the header of the model file** and passes it to `-dtw`. A model whose kind it cannot
  tell runs without `-dtw`, and its segments stay whole.
- **The word times are stored** and kept after the split, so an interrupted speaker step can start again with the same
  result.

## Measurements

Words under the wrong person, in the trial of roadmap item [113](../../roadmap/113-split-segments-at-speaker-changes.md)
(throwaway code, on recordings its settings were chosen on; the item measures the app's own code and then new recordings):

| | Six AMI meetings | Ten conversations |
| --- | --- | --- |
| The rule of ADR 0072 | 15.7% | 2.5% |
| Trial | 5.4% | 2.1% |
| Trial, settings chosen on the other 15 recordings | 5.3% | 2.5% |

- The speaker step took 1.4 times as long with 8 audio samples side by side, 1.8 times with 4.
- With flash attention off, whisper was stuck on repeated lines for 111 s instead of 329 s in the meetings (two hours).
  Five minutes of audio took 123 s instead of 113 s on the user's laptop.

## Consequences

- The app ships a third model. It must be pinned like the other two.
- Three of the ten conversations got worse in the trial, although the ten together got better.
- A replacement for whisper-cli (item [99](../../roadmap/99-rust-native-whisper.md)) must give word times too, and the Rust
  backend ports the split, so item 113 comes before its transcription and diarization phases.
- ADR 0072's speaker rule stays in force until item 113 is done; the item records which of its values change.
