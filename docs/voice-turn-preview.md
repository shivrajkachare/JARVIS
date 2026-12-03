# Phase 9.5 — simulated voice turn

Development-only `/voice-preview` extends the already validated recording page.
After recording, three explicit clicks demonstrate transcript, chat reply and
response playback. Both text values are fixed fixtures. The WAV is prerecorded
synthetic speech generated with eSpeak, not Piper. It is a public static asset
containing no user data. The microphone audio is never uploaded or analyzed.
Discard and new recording reset the simulated turn. No new dependencies.

This is UI workflow validation only. Real Whisper and Piper inference were
previously deferred for RAM. No Java/Voice transport, authentication, real chat
submission, Kafka event, production access or permanent-host acceptance is added.
The existing fixture route remains restricted to non-production fixture mode.
