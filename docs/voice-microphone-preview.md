# Phase 9.2: local microphone preview

The development-only fixture route `/voice-preview` requests microphone access
only after a click. A 16 kHz mono Web Audio worklet captures at most 480,000
frames. The browser converts them to the Phase 9.1 canonical WAV format and
plays through an object URL. No audio is uploaded, persisted or sent to Kafka.
Capture is cancelled on hidden tab or component unmount; the user can discard
it explicitly. The worklet produces silent output to avoid microphone feedback.
The preview requires a secure context (loopback on supported browsers) and a
browser that supports a 16 kHz AudioContext and AudioWorklet. Unsupported input,
permission denial or setup failure leaves the text workflow available.

The route returns not-found outside development fixture mode. No protected
Voice or Assistant route is enabled. This is not speech recognition, provider
integration or permanent-target resource acceptance. Browser microphone and
playback verification is required on the actual Windows host.
