# Contributing to SpaceJump

Thanks for wanting to help. Bug reports, ideas, fixes and new features are all welcome.

## Ways to help

- **Report a bug:** open an issue with the **Bug report** form. Include your phone model,
  Android version, the model you used and the **Session log** from the app. Most bugs can't
  be fixed without it.
- **Suggest a feature:** open an issue with the **Feature request** form.
- **Ask a question:** use [Discussions](https://github.com/ManiraM-1/spacejump/discussions)
  instead of an issue.
- **Send a fix or feature:** open a pull request, as described below.

## Set up the project

1. Install [Android Studio](https://developer.android.com/studio).
2. Fork this repository and clone your fork.
3. Open the folder in Android Studio and let Gradle sync.
4. Connect an Android 11+ phone with **USB debugging** on, and press **Run**.
5. On the phone, turn on SpaceJump in Accessibility settings and save an
   [OpenRouter](https://openrouter.ai/keys) key in the app.

Run the unit tests with:

```bash
./gradlew testDebugUnitTest
```

## Where things are

| Folder | What's in it |
|---|---|
| `agent/` | The pilot loop, the sensitive-step guard, quick commands |
| `model/` | Moves, the JSON stream parser, the prompt, the OpenRouter planner |
| `phone/` | Reading the screen and acting on it through Accessibility |
| `speech/` | Speech recognition, native echo cancellation and microphone fallback |
| `service/` | The Accessibility service that runs a session |
| `ui/` | The main screen and the status pill |

All of it is under `app/src/main/java/com/spacejump/app/`.

## Testing voice changes

Run `NativeEchoTest` and `SessionActivityTest` with the rest of the unit suite. They cover
audio consumption, delayed replies and idle timing. Check actual speaker pickup on a phone.

1. With a short display timeout, speak longer than the timeout. Check that the screen stays
   on, then goes back to normal after you stop speaking.
2. Play a spoken video through the speaker. Listen for unwanted replies, then say "scroll
   down" and interrupt a spoken answer. Try English and Telugu. Avoid sensitive content.
3. Check **Settings → Help → Session log**. `NativeEchoInput` attaches Android's echo
   canceler to one recorder per session. `PipeProgress` checks that the recognizer reads
   the supplied audio. A successful read doesn't measure how much echo was removed.
   On unsupported devices, check that the standard microphone still accepts commands.
4. End the session or open an excluded app. Check that the microphone indicator clears
   and the screen can time out. Re-enable Accessibility manually after leaving the app.

## Pull requests

1. Create a branch from `main` with a short name, such as `fix-swipe-on-samsung`.
2. Keep each pull request to one change. Small pull requests get reviewed faster.
3. Make sure `./gradlew testDebugUnitTest assembleDebug` passes.
4. If you change the move format or parser, add a test in `MovesTest.kt`.
5. Test on a real phone, and say in the pull request which phone and Android version you used.
6. Fill in the pull request template.

## Ground rules

- **Safety first.** Keep the cancellable countdown for sending, posting and deleting.
  Preserve the payment safeguards and automatic switch-off for excluded apps.
- **Privacy.** Don't add analytics, tracking or any network calls other than to the model
  provider the user chose.
- **No secrets in code.** API keys and signing keys never go into the repository.
- Be kind. See the [Code of Conduct](CODE_OF_CONDUCT.md).

By contributing, you agree that your contributions are licensed under the
[Apache License 2.0](LICENSE).
