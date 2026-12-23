# Security Policy

SpaceJump can see your screen and act on your phone, so security matters.

## Reporting a vulnerability

**Don't open a public issue for security problems.**

Report it privately through GitHub instead:
**[Report a vulnerability](https://github.com/ManiraM-1/spacejump/security/advisories/new)**
(the **Security** tab → **Report a vulnerability**).

Please include what the problem is, the steps to reproduce it, and which build you tested.
You'll get a reply within 7 days. Please give a fix time to ship before you talk about the
problem publicly.

## Supported versions

Only the [latest build](https://github.com/ManiraM-1/spacejump/releases/latest) gets fixes.
Please update before reporting.

## What SpaceJump sends, and where

- **Microphone.** During a voice session, SpaceJump sends speech to the Android speech
  recognizer. Depending on the recognizer, speech may be processed online. On compatible
  Android 13+ devices, Android filters speaker echo locally first. SpaceJump does not save
  microphone recordings to disk or send raw audio to OpenRouter.
- **AI requests.** SpaceJump can send transcripts, alternate guesses, on-screen items and
  screenshots to OpenRouter and the selected model provider. Keep private information
  out of bug reports, including transcripts and screenshots.
- **Between sessions**, the enabled Accessibility service checks app identities locally
  to detect excluded apps. It does not start microphone capture for these checks.
- **Your OpenRouter key** is encrypted with the Android Keystore on your phone and is only
  sent to OpenRouter.
- SpaceJump has **no servers, accounts, analytics or tracking** of its own.

## Safety features

- SpaceJump checks sensitive actions locally and offers **Cancel** during the countdown
  before sending, posting or deleting. Echo cancellation can miss playback. It cannot
  verify who spoke. Stop the session before leaving the phone unattended.
- The agent cannot change its own Accessibility settings through screen actions.
  SpaceJump uses Android's dedicated switch-off API when it detects an excluded app
  or you turn off access before paying. Only you can turn access back on.
- Detection can be late or incomplete. Handle payments yourself and never dictate PINs.
- A session ends after 5 idle minutes. A task has a limit of 30 moves and 20 rounds.
- Say "stop" or use **Stop** on the pill to stop a task. Use **Stop** in the notification
  or on the home screen to end the session and release microphone capture.

## Things that are out of scope

- Apps that deliberately block screen reading, such as many banking apps. SpaceJump can't see
  or act inside them.
- Mistakes the AI model makes in deciding what to tap. Please report those as normal bugs, with
  a redacted excerpt from the session log.
