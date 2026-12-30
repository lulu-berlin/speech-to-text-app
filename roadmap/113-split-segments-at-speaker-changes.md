# 113 — Split a segment where the speaker changes

Status: spec-approved
Depends on: [83](../docs/specs/diarization-accuracy.md) (done; the scoring harness, the baseline and the speaker rule this
builds on)
Blocks: [103](103-rust-backend-transcription.md), [104](104-rust-backend-diarization.md)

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
- **Counted in words, the problem looks smaller, and it varies a lot between meetings** (2026-12-29, throwaway code,
  the transcribed words matched against AMI's published words). The scores above count time, short interjections
  included, and whisper leaves most of those out, so splitting has no words to move:

  | | Three meetings, user's machine | Six other meetings, sandbox CPU |
  | --- | --- | --- |
  | Segments with more than one speaker, by time | 37.2% | 42.5% |
  | Segments with words of more than one speaker | 4.8% (29 of 604) | 16.0% (172 of 1076) |
  | Words of someone other than the segment's main speaker | 1.4% (75 of 5314) | 7.5% (850 of 11391) |
  | Others' words inside segments that whisper wrote down | 23% | 41% |

  About three quarters of the words could be matched.
- **The meeting makes that difference, not the machine** (2026-12-29): the user transcribed the three of the six meetings
  with the most misplaced words again on their laptop.

  | The same three meetings | User's laptop | Sandbox CPU |
  | --- | --- | --- |
  | Words of someone other than the segment's main speaker | 10.1% (626 of 6183) | 12.0% (740 of 6152) |
  | Segments with words of more than one speaker | 21.4% (131 of 613) | 25.8% (142 of 550) |

  Counting only words whose neighbour matches too gives 8.7% and 10.6%. Single meetings range from 3.5% to 19.0% on the
  laptop. These three were picked as the worst; all nine meetings together, the laptop's version where there is one,
  give 4.8% (811 of 16736).
- **Shorter segments would not be enough for meetings**: on the laptop, 406 of those 626 words are in segments under 10 s.
- **In the user's conversations it is smaller still**: while labelling item 83's ten other recordings, the user moved
  the words of a second speaker to the segment before or after, and the app kept whisper's text from before. 23 of 1959
  segments (1.2%) held words of two or more speakers, and 215 of 32423 words (0.7%) were under the wrong person. It counts
  only what the user noticed. **Most of it sits in a few very long segments**: the 36 segments of 25 s or more hold 137
  of the 215 words, in six of them. These places, with the right speaker for every word, can test a split by words.
  - **It is a lower bound**: the user could not move the words of a segment with too many changes. pyannote with CAM++,
    given the labelled voices, found 16 of the 23 known segments and a second voice of 0.8 s or more in 53 others. Even
    if all of those were mixed, in proportion to the time, and the missed ones too, it would be about 2% of the words.
  - **Most of the 53 look like whisper's early segment starts, not mixed text**: in 35 the other voice is only at the
    very beginning (median 1.45 s), and the text reads as one person's. A split must therefore go by the words' own
    times, never by the segment's start and end, or it cuts sentences that have one speaker.
- **Word times are good enough only from `-dtw`** (2026-12-29, whisper-cli 1.9.5, three 5-minute excerpts, start of
  each matched word against AMI's):

  | whisper-cli | Median error | Within 0.5 s | Words with the wrong person, split at the true changes | The same, not split |
  | --- | --- | --- | --- | --- |
  | `-ojf`, flash attention on | 0.39 s | 56% | 6.5% | 3.8% |
  | `-ojf -nfa -dtw large.v3.turbo` | 0.18 s | 94% | 1.6% | 2.3% |

  With the plain token times, splitting makes the transcript worse. `-ojf` alone changes neither text nor runtime.
  `-dtw` needs flash attention off, which changes the text; the runs took 0.85 to 1.6 times as long.
- **Flash attention off may also get whisper stuck less** (the defect is in [known-issues.md](../docs/known-issues.md)).
  In the two word-time excerpts where it got stuck, lines repeated three times or more covered 242 s with it on and 64 s
  with it off, and 31 s and 0 s. In four of the app's own chunks picked because whisper had been stuck in them, run with
  the app's prompt on the sandbox CPU (2026-12-29):

  | Four chunks, 1124 s | Stuck | AMI's words found |
  | --- | --- | --- |
  | Flash attention on, as the app runs it | 217 s | 64% (987 of 1542) |
  | Off | 26 s | 70% (1080 of 1542) |

  It took 5% longer. **Not proven**: chunks picked for being stuck improve with almost any change. Two of the four were
  not stuck on the user's laptop with it on, and one that was stuck there was not stuck here.
- **Whole meetings confirm it** (2026-12-29): the six AMI meetings again, all chunks, with `-nfa -dtw large.v3.turbo`, the
  app's prompts and the language given, on the sandbox CPU. The first 300 s of one meeting are left out: the app's
  transcript is in a wrong language there.

  | Six meetings | Flash attention on, the app's transcripts | Off, with `-dtw` |
  | --- | --- | --- |
  | Stuck, of about 7270 s | 329 s | 111 s, less in each of the four meetings that had any |
  | AMI's words found | 71.5% | 72.6% |
  | Words of someone other than the segment's main speaker | 7.5% | 8.5% |
  | Segments of 10 s or more | 165 of 1443 | 197 of 1190 |

  Its segments are longer, so without a split the setting would misplace slightly more words.
- **It costs 9% on the user's laptop** (2026-12-29, 5 minutes of a meeting on its integrated GPU over Vulkan): 123 s
  instead of 113 s. With `-dtw`, whisper-cli prints only some of its segments to the console, but its JSON file has all of
  them, in order (29 runs). The app reads the JSON and the progress lines, not the printed segments.
- **The word times would do**: 96.9% of the 11512 matched words start within 0.5 s of AMI's. Given to whoever AMI has
  speaking at that time, 0.5% would be with the wrong person. That is the best a split could reach.
- **Baseline in words** (2026-12-29): the share of transcribed words under the wrong person with item 83's speaker rule,
  under the best one-to-one matching of speakers to people, on transcripts made before this item:

  | | Under the wrong person | Of these, unavoidable with whole segments |
  | --- | --- | --- |
  | Six AMI meetings, user's machine | 13.4% (1535 of 11497) | 6.1% |
  | Six AMI meetings, sandbox CPU | 14.3% (1617 of 11332) | 7.5% |
  | The user's ten conversations | 2.5% (796 of 32413) | 0.7% |

  The other half of the meetings' error is whole segments given to the wrong or to an extra speaker: every meeting has
  four people, and the rule finds five to eight.
- **The complete approach meets the target** (2026-12-30, throwaway code; words under the wrong person; both rows on new
  transcripts of all 16 recordings, made here with `-nfa -dtw`):

  | | Six AMI meetings | The user's ten conversations |
  | --- | --- | --- |
  | Item 83's rule | 15.7% | 2.5% |
  | **Complete approach** (see the Proposal) | **5.4%** | **2.1%** |
  | The same, each recording scored with settings chosen on the other 15 | 5.3% | 2.5% |
  | Without the voice of the whole sentence | 6.7% | 3.5% |
  | Its speakers, but segments not split | 11.5% | 3.8% |

  - It finds four speakers in each of the six meetings; item 83's rule finds five to eight.
  - The settings are not a lucky pick: 421 of 1152 combinations meet both targets.
  - **It is not better everywhere**: three of the ten conversations got worse, by 16, 45 and 76 words. The shortest one,
    with voices that sound alike, is fragile: with settings chosen on the others, all its speakers became one.
  - What is left in the meetings is mostly two people talking at once.
- **A low error alone would still cut sentences badly**: with one price for every change of speaker, 47 single words were cut
  off in the conversations, and 34 of the 103 cuts inside segments were at the end of a sentence. With a low price after a
  sentence and a high one inside a phrase, it is 11 words and 40 of 62 cuts, for 0.2 points in the meetings.
- **Cheaper variants cost too much accuracy**: windows that do not overlap, the voices of the windows taken from the sentences,
  or measured in every other window only, gave 5.6% to 8% in the meetings or missed the conversations' target.
- **Runtime: 1.4 times item 83's** (three recordings, 82 minutes, idle sandbox CPU): 64 s against 47 s with one thread per
  audio sample and 8 samples side by side, 86 s with 4. One sample after another, as the app embeds today, takes 164 s (3.5
  times).
- **The trial may be slightly too good on meetings**: `pyannote/segmentation-3.0` was
  [trained on AMI's training set](https://huggingface.co/pyannote/segmentation-3.0), among others. Three of the six
  meetings are in the training part of the corpus's usual split — `[inference]` that pyannote used that split. The
  other three improved as clearly, from about 14% to about 5%.
- **The app cannot split a segment by hand either**: while labelling item 83's recordings, the user moved text
  into the neighbouring segment instead, which left the times wrong.
- **whisper-cli is run for segment times only** (`backend/src/main/kotlin/stt/transcribe/WhisperCommand.kt`,
  `-oj`): splitting a segment's text needs the time of each word.

## Decided (consultation, 2026-12-28)

- **Worth building, with meetings as the main case** (the user, 2026-12-29): the app is a general-purpose tool, and
  transcribing meetings is a very relevant use.
- **Before the Rust backend** (the user): the scoring, the trial and the pipeline are Kotlin, and none of the Rust
  backend has been started. The price is a larger port in [104](104-rust-backend-diarization.md), and
  [99](99-rust-native-whisper.md)'s whisper must give word times too.
- **Short replies get their own segment** (the user, 2026-12-29): a "Yeah" or "No" inside someone else's sentence is
  split off whenever whisper wrote it down.
- **Existing transcripts stay as they are** (the user, 2026-12-29).
- **A fixed number of speakers splits too** (the user, 2026-12-29).
- **Target, in words under the wrong person** (the user, 2026-12-29, before the complete approach was tried): at most 6.5%
  in the six AMI meetings (13.4% today), and in the user's ten conversations no more than today's 2.5%.
- **Runtime** (the user, 2026-12-29): the speaker step may take up to 3 times as long as with item 83.
- **Splitting by hand is its own item** (the user): it changes the API, the web page, the terminal app and the window
  of item 70, while the automatic split is mostly the backend's.
- **The final check uses published recordings** (the user), because their labels show the changes inside segments and
  need no work: two AMI meetings of the corpus's test part with speakers not used so far, and about eight clips of 5 to
  12 minutes from the test part of [VoxConverse](https://github.com/joonson/voxconverse) (CC BY 4.0). The user
  transcribes them on their machine. They are scored once, for the final choice.

## Proposal

1. **whisper-cli runs with `-ojf -nfa -dtw <kind>`**, the kind read from the model file, and the start of every word is stored with its segment.
2. **Who speaks when**: `pyannote/segmentation-3.0` on ONNX Runtime, over windows of 10 s every 5 s. It tells up to three
   voices apart inside a window.
3. **Who they are**: CAM++ measures every voice of every window, where it speaks alone. The voices are grouped as in item 83,
   with a price for joining two voices heard as different people in the same window. A speaker needs 15 s of speech, or a
   tenth of the recording's when that is less.
4. **Who says each word**: the voices heard at that moment and the voice of the whole sentence count together. Changing the
   speaker is cheap after a sentence, dearer after a comma or a pause, and dear inside a phrase.
5. **Split** each segment where its words change speaker, in the transaction that stores the speakers.
6. **Audio samples are measured side by side**, within the thread count of the settings.
7. **CAM++ stays**: it meets the target, so ERes2Net's failed LibriSpeech control (item 83) need not be reopened.
8. **Check once on new recordings** (see Decided), after everything else is done.

Settings of the trial: grouping distance 0.55, price for the same window 0.5, voices of at least 1.5 s form the groups, price
for two voices of a window with one speaker 0.1, weight of the sentence's voice 3 (in full from 1 s), prices 0.3, 1 and 2.5.

Decided by the user on 2026-12-30:

- **Flash attention is off for every transcription**, also with the speakers off. whisper got stuck a third as long, for 9%
  more time on the user's laptop.
- **The word times stay in the database after the split.** A task interrupted in the speaker step can then start that step
  again and get the same result, and the item for splitting by hand can use them.
- **Other whisper models** (`STT_WHISPER_MODEL`): the app reads the model's kind from the file's header and names it to
  `-dtw`. A model whose kind it cannot tell runs without `-dtw`, and its segments stay whole. With the wrong name whisper-cli
  exits with 3 and transcribes nothing (tried 2026-12-30: tiny.en with `large.v3.turbo`). The header's sizes tell tiny.en
  and large-v3-turbo apart; the other kinds are still to be checked.

These decisions are [ADR 0074](../docs/decisions/0074-split-segments-at-speaker-changes.md).

## Open questions

None.

## Test list

Approved by the user on 2026-12-30.

Splitting:

- [ ] Two people inside one whisper segment: the transcript shows two segments, each with its own words, times and speaker.
- [ ] A segment with one speaker keeps whisper's text and times exactly.
- [ ] A "Yeah." inside someone else's sentences becomes its own segment, and the words around it keep their speaker.
- [ ] A split loses, repeats and reorders no word, and the parts stay inside the original segment's times.
- [ ] The cut goes to the end of the sentence when the change is heard a word before or after it.

Speakers:

- [ ] Two voices that sound alike but are heard in the same window become two speakers.
- [ ] Where two people talk at once, a sentence goes to the one whose voice it matches.
- [ ] With a fixed number of speakers, segments are split too, and there are exactly that many speakers.
- [ ] There are never more speakers than the upload's limit.

Edge and failure cases:

- [ ] Another whisper model whose kind the file shows gives word times too, and its segments are split.
- [ ] A model whose kind the file does not show still transcribes: its segments stay whole and get one speaker each.
- [ ] A word without a usable time takes the speaker of its neighbours.
- [ ] Text without spaces or sentence marks, such as Japanese, survives a split unchanged.
- [ ] A recording shorter than one window, and one in which no voice is found, still completes.

The task:

- [ ] A task interrupted in the speaker step gives the same transcript after the restart as without the interruption.
- [ ] Pause and cancel take effect during the new steps, and the progress never goes back.
- [ ] The speaker step uses no more threads than the settings allow.
- [ ] Transcripts from before the upgrade stay as they are.
- [ ] With the speakers off, nothing is split.
- [ ] Downloads, text edits, reassigning and merging speakers work on split segments.
- [ ] End to end: a recording whose speaker changes inside a segment shows both people with their own words on the page.

Measurements, with the app's own code:

- [ ] The scoring counts words under the wrong person; on a small made-up example every number is the hand-derived one.
- [ ] At most 6.5% in the six meetings and 2.5% in the ten conversations, in at most 3 times item 83's time.
- [ ] The final check on the new recordings, once, with the result recorded whatever it is.

## Approval log

- 2026-12-26: filed from item 83's measurements at the user's request ("make it its own item"). Not yet
  discussed.
- 2026-12-30: the user approved the test list, flash attention off for every transcription, and keeping the word times.
- 2026-12-30: the user agreed to read the model's kind from its file; no open question is left: `spec-approved`.
