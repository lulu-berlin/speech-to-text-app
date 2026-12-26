# 113 — Split a segment where the speaker changes

Status: draft
Depends on: [83](../docs/specs/diarization-accuracy.md) (done; the scoring harness, the baseline and the speaker rule this
builds on)
Blocks: —

## Goal

When two people speak inside one whisper segment, the transcript shows each of them with their own words and
times instead of giving the whole segment to one of them. Meetings gain the most.

## Evidence

- **A segment has exactly one speaker**: diarization labels whole whisper segments
  (`backend/src/main/kotlin/stt/diarization/SpeakerIds.kt`), so a speaker change inside one cannot be shown.
- **It costs about half of the error in meetings** (item 83, 2026-12-26): on six AMI meetings the app gives
  12.01% of the scored speech to the wrong speaker, and 5.80% would remain with the best single speaker for
  every segment. 42.54% of their segments hold more than one speaker, short interjections included.
- **It costs little elsewhere**: on item 83's nine recordings that were not held out, the same floor is 0.20%.
- **Meetings also get too many speakers**: item 83's speaker rule raised the over-splits on those six meetings
  from 8 to 18. Splitting alone does not cure it (16 in the trial below).
- **A trial shows what is possible** (2026-12-26, throwaway Kotlin over the app's own fbank and embeddings;
  confusion, over-merges, over-splits; each row at its best threshold on these same recordings, so optimistic):

  | Approach | Item 83's 9 recordings | Six AMI meetings |
  | --- | --- | --- |
  | Item 83, whole segments | 1.40%, 3, 5 | 12.02%, 1, 18 |
  | CAM++ on 3 s windows, segments split | 2.19%, 2, 14 | 7.78%, 1, 21 |
  | `pyannote/segmentation-3.0` + CAM++, whole segments | 1.49%, 2, 6 | 9.80%, 0, 15 |
  | **`pyannote/segmentation-3.0` + CAM++, segments split** | 1.96%, 2, 7 | **4.69%, 0, 16** |
  | The same, chunks not overlapping | 2.34%, 5, 2 | 5.17%, 0, 17 |
  | `pyannote/segmentation-3.0` + ERes2Net, segments split | 1.71%, 2, 0 | 3.76%, 0, 15 |

  pyannote ran on 10 s chunks every 5 s; each local speaker's speech, where it speaks alone, got one embedding,
  clustered with item 83's speaker rule. Segments were cut at the exact change, not at a word.
- **It makes some conversations worse**: three of the nine recordings, all with hand-corrected labels, got between
  one and four percentage points more confusion. Their labels cannot show a change inside a segment, so part of it
  may be the reference's error — `[inference]`, to be checked by listening.
- **It costs runtime**: with CAM++ 62 s against 27 s on two recordings (2.3 times). ERes2Net was slower still.
- **The model is small and free to ship**: 6 MB, MIT licence, exported to ONNX by sherpa-onnx.
- **The size of the problem on the user's machine is open**: the six meetings were transcribed on a CPU, and
  one recording gave 32 segments there against 55 on the user's machine.
- **The app cannot split a segment by hand either**: while labelling item 83's recordings, the user moved text
  into the neighbouring segment instead, which left the times wrong.
- **whisper-cli is run for segment times only** (`backend/src/main/kotlin/stt/transcribe/WhisperCommand.kt`,
  `-oj`): splitting a segment's text needs the time of each word.

## Proposal

1. **Measure first**: the share of mixed segments on meetings transcribed on the user's machine, and the score
   each approach below could reach at best, with item 83's harness.
2. **Find the speaker changes** with `pyannote/segmentation-3.0` beside CAM++, on ONNX Runtime in the app's own
   code. Then try to keep item 83's result where a segment has one speaker, and to reduce the extra speakers.
3. **Split the segment** at the word nearest to the change, before the segments are stored.
4. **Check on new recordings**: item 83's four held-out recordings and the six meetings have been seen, so new
   ones are held out.
5. **Then decide on ERes2Net**: its gain on top against its runtime, and its failure of the LibriSpeech control
   (item 83).

## Open questions

- **Before or after the Rust backend**: [104](104-rust-backend-diarization.md) ports the diarization as it is.
  Doing this first enlarges that port; doing it after means building it in Rust.
- **Splitting by hand**: whether the transcript view also gets a "split here" action, here or in its own item.
- **Word times**: how accurate whisper-cli's are, and what they cost in runtime.
- **Interjections**: whether an "mm-hm" inside someone else's sentence gets its own segment.
- **Runtime budget and target**, fixed with the user before any approach is tried.

## Test list

Draft — written with the user at the consultation, as `- [ ]` behavioral lines.

## Approval log

- 2026-12-26: filed from item 83's measurements at the user's request ("make it its own item"). Not yet
  discussed.
