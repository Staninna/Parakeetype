# Parakeetype: droid fork

A personal fork of theScrabi/Parakeetype, maintained as a droid app: modified the Android way and
shipped as signed GitHub releases. The full conventions and workflows (change, sync, upstream PR, build,
release) live in the droid skill: load it with `/droid` before any branch, sync, signing or release
work. The skill comes from the claude.ai account; when it isn't available, the ground rules below
are enough to work safely.

**Read `AGENTS.md` before touching code.** It is upstream's guide to this app (architecture, build,
tests, privacy constraints) and wins over these rules on everything except branches, releases and
signing keys.

## This repo

- `origin` is the fork (Staninna/Parakeetype), `upstream` is the original (theScrabi/Parakeetype).
- `my-main` holds all fork work and is the GitHub default branch. `main` mirrors `upstream/main`.
- Install mode: replace. The fork keeps upstream's application ID (`org.schabi.parakeetype`).
- Release build: `:app:assembleRelease`, JDK 21. `.github/workflows/release.yml` is the only release
  path; any other release workflow `AGENTS.md` or the docs mention belongs to upstream.

## Ground rules

- **Commit to `my-main`**, directly or through a short-lived branch merged into it. Upstream reaches
  `my-main` by merge. `my-main` is published, so its history only grows: merge, never rebase.
- **`main` only fast-forwards from `upstream/main`.** If it has diverged, stop and ask.
- **A push to `my-main` is a release.** CI tags it `v<versionName>-fork.<n>` and publishes signed
  APKs to users. Push only when the user asks and the work is verified. Pushes that only touch the
  `paths-ignore` list in `release.yml` (docs, `*.md`) or carry `[skip ci]` don't release.
- **Cloud sessions** (no `~/code/android-apps/release-keys` folder) have no signing keys, but CI
  signs releases with the secrets on GitHub, so they work like the laptop: commit on `my-main` and
  push it when the work is verified (the user allows this, for subagents too). If the environment
  has no Android SDK, install one in `/opt/android-sdk` with the command-line tools from
  `dl.google.com` and build there; if that's impossible, say so and don't push. If the commit email
  isn't a noreply address, stop and ask.
- **Verify before committing:** build the debug variant and run the unit tests. Before pushing, also
  build the minified release task above: R8 problems only show up there.
- **Tags:** only `-fork.<n>` tags, so they never clash with upstream's. Pushed tags stay where they
  are; a failed release is fixed by pushing a fix to `my-main`.
- **Signing keys are hands-off.** The key lives outside the repo; only the droid scripts
  (`signing-key.sh`, `build-signed.sh`) touch it. Never read, print or create keystores (`*.jks`,
  `*.keystore`, `keystore.properties`) or anything in the release-keys folder.
- **Commit identity:** the GitHub noreply address in the repo's local git config. Before committing,
  confirm `git config --local user.email` ends in `@users.noreply.github.com`.
- **Small, focused changes** in the app's own style and architecture.

## Fork additions

`AGENTS.md` stays exactly as upstream has it; the fork's own code is described here. Keep fork
code in fork-owned files and leave only one-line hooks in upstream files, so syncs stay clean.

| Where | What |
|---|---|
| `bubble/` | Optional floating dictation bubble over other keyboards (accessibility service). `BubbleAccessibilityService` decides when to show it and runs a segmented `RecognitionSession`; `FieldFinder` finds the keyboard and the focused field (structure and focus only, never field text); `BubbleWindow` is the overlay window (docking, keyboard push-up, drag; touches beside the visible shape go to the app beneath); `BubbleUi` draws one shape that flows from button to recorder to tick (`BubbleShape` is its outline, `VoiceLine` the line that waves with the voice), and every animation in it must end at rest, so an idle bubble draws no frames; `DictationWriter` writes the sentences of one dictation and takes them back when the cross is tapped, but only while the text before the cursor is still exactly what it wrote (pure, unit-tested); `FieldEditors` are its ways into a field, best first: typing through the accessibility input connection (`FieldInput`, Android 13+), `ACTION_SET_TEXT`, clipboard + `ACTION_PASTE`; `MediaPause` takes exclusive transient audio focus while dictating, so playing music pauses and resumes afterwards; `TextSplice` and `BubblePlacement` hold more pure logic (unit-tested); `BubbleSetupItem` is the home-screen row. |
| `src/debug/`, `BubbleAccessibilityService.testVoice` | Debug builds only: `TestVoiceReceiver` plays a recording into the bubble, so an emulator without a microphone can dictate. Its doc comment has the `adb` command. |
| `notes/`, `audio/AudioFileDecoder.kt` | Optional voice note transcription. `VoiceNoteListenerService` (notification access) spots incoming WhatsApp voice messages and drops every other app's notification before reading it; `VoiceNotes` matches the message to its file in WhatsApp's Voice Notes folder by time and length (pure, unit-tested) and skips a note rather than guess between two fitting files; `VoiceNoteStore` remembers what was handled. The file is read with `MANAGE_EXTERNAL_STORAGE` (WhatsApp's `.nomedia` hides it from MediaStore) and decoded by `AudioFileDecoder` at its own sample rate. `VoiceNoteAudio` resamples it to 16 kHz (windowed sinc), removes rumble, evens out the level and cuts it into pieces of at most 25 s at pauses; `VoiceNoteTranscriber` runs each piece one-shot through the engine (hook: `InferenceRepository.speechEngine`), without the dictation VAD or streaming, which lose words on poor audio. Logs hold counts only, never names or text. `VoiceNotesSetupItem` is the home-screen row and also asks for notification permission; once set up, a tap opens `VoiceNotesActivity`, the test screen: it lists the newest WhatsApp voice notes to play and transcribe, opens `VoiceNoteTestDialog` (records an Ogg Opus note in the app), and is the share target for audio (`ACTION_SEND audio/*`, copied to the cache and transcribed at once). All of these go through `transcribeVoiceNoteFile`, like received notes; `messengerVoiceNotesFolder` is the shared folder lookup. Notifications posted by adb's shell (`com.android.shell`) count as test voice notes read from Parakeetype's own media folder: `devtools/voice-note-test.sh` runs the whole flow on a phone, and `devtools/voice-note-bench.sh` measures word error rates on degraded recordings (`VoiceNoteBenchTest`). |
| `res/values*/strings_bubble.xml`, `res/values*/strings_voice_notes.xml` | All fork strings. The bubble's are in all 25 locales; voice notes only in English and Dutch. Never add fork strings to upstream's `strings.xml`. |
| `ime/KeepScreenOn.kt` | Keeps the screen on while the keyboard dictates (hook in `ParakeetypeInputMethodService`). The voice-input sheet does the same in `VoiceInputActivity`. |
| `res/xml/fork_data_extraction_rules.xml` | Backup rules (hook: `android:dataExtractionRules` in the manifest; upstream's `data_extraction_rules.xml` is unused). Seedvault backs up everything except `models/` (an app backup over 3 GiB is dropped whole), `crash/` and `voice_notes.xml`. minSdk is 31, so `backup_rules.xml` is never read. |
| `inference/EngineThreads.kt`, `ParakeetEngine` constructor | Faster decoding: the encoder and preprocessor run on the performance cores (at most 4, at least 2; `EngineThreads`, same detection as SmolChat's `CpuInfo`) with ONNX `ALL_OPT` graph optimisations, the decoder and joiner on one thread each (they run per token on tiny tensors). Upstream used 2 threads and `BASIC_OPT` everywhere. `EngineSpeedBenchTest` (`PARAKEETYPE_BENCH_AUDIO=<folder of 16 kHz WAVs>`, optional `PARAKEETYPE_BENCH_CONFIGS=4:ALL_OPT,2:BASIC_OPT`) times configurations on the real model and prints the transcripts. |
| `RecognitionSession.Listener.onEndpointed`, `KeyboardViewModel.onEndOfSpeechDetected` | A `HapticFeedbackConstants.CONFIRM` tick when end-of-speech detection stops instant mode or the voice-input sheet on its own. |
