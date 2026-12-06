# Video tour with voice-over: options and recommendation

Context (1.1.59): Help > "Tour & privacy" opens a sheet with the existing
spotlight tour (`features/walkthrough/SpotlightTourOverlay.kt`, steps in
`SpotlightState.kt`) and the welcome & privacy note. The request was to explore
an interactive video tour with voice-over narration. No video was built; this
note compares the options. Sizes and effort are estimates.

Today: the release APK is about 17 MB, the app is English only (no `values-xx`
resources), and it has no media player or text-to-speech dependency.

## Options

| | A. MP4 bundled in the APK (TTS or recorded voice) | B. Hosted video (YouTube unlisted, Drive or a CDN) | C. Narrate the live spotlight tour (on-device TTS) |
|---|---|---|---|
| What the user sees | A recorded screen video played inside the app | The same video, streamed | The real app, with each spotlight step read aloud |
| APK size | +10 to 25 MB per language for 2 to 3 min at 720p H.264, plus about 1 to 2 MB for a Media3 player. Roughly doubles the APK | About 0 (open it in the browser or YouTube app); about 1 to 2 MB if played in-app with Media3 | About 0: `android.speech.tts.TextToSpeech` is part of Android |
| Works offline | Yes | No | Yes, if the phone has a TTS voice installed (most do) |
| Languages | One file per language; each one adds 10 to 25 MB | One upload or audio track per language | Any language the phone's TTS supports, once the step texts are translated as string resources |
| Staying in sync with the UI | Poor. Every UI change (like the 1.1.58 redesign) makes the video stale until it is re-recorded | Poor, the same as A, though it can be replaced without an app release | Good. It narrates the current screens, so only the step texts need upkeep, and they live next to the code |
| Privacy | Fine | YouTube embeds bring Google tracking cookies; a plain link to the YouTube app or a self-hosted file avoids that in the app | Fine. On-device TTS sends nothing out (the Google engine can use network voices; the local voice is the fallback) |
| Interactivity | None (passive video) | None | Yes: the user taps through real screens, as today |
| Effort | 3 to 5 days: script, screen recording, TTS or voice recording, editing, player screen. Then about 1 day for every UI change and every language | 2 to 4 days for the first video. Re-record on UI changes. Hosting setup is small | 2 to 3 days: a TTS helper, a mute or replay control on the overlay, voice text per step, and tests. About an hour per new step |

Pre-rendering TTS into the MP4 (option A with a synthetic voice) has the same
size and sync costs as a recorded voice, but sounds worse than a human voice.

## Recommendation

1. Build **C**: add voice-over to the existing spotlight tour with on-device
   TextToSpeech. Include a speaker toggle, and keep it off when the phone is on
   silent. It adds nothing to the APK, works offline, stays in sync with the
   UI, and is the only option that stays interactive. Languages come almost for
   free once the step texts move to string resources.
2. If a "watch the demo" video is still wanted, mainly for the Play Store
   listing or the website, use **B**: one short video hosted outside the app
   and linked from the Tour & privacy sheet (opened in the YouTube app or the
   browser, not embedded). Treat it as marketing that may lag the UI, not as
   the in-app tour.
3. Avoid **A**: it roughly doubles the APK for every language and goes stale
   with every UI release.
