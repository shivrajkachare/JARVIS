# Android offline preview foundation

This dependency-free JavaScript state model prepares the React Native + Expo UI. It is not an installed app or authenticated client. The seven navigation sections mirror the web workspace plus Jobs; only synthetic chat and sample task decisions are implemented here. Other sections are navigation placeholders. No task executes and no data leaves the process. No account, storage, microphone, network or platform permissions are used.

Run from the repository root: `node --test mobile/tests/preview-state.test.mjs`.

Next: select an Expo SDK compatible with the physical phone's Expo Go and a supported Node LTS, scaffold a TypeScript app without overwriting these files, and connect the model to accessible screens. Do not install or start the toolchain during concurrent backend builds. Expo Go is a preview only; production authentication requires a development build, registered public OAuth client with PKCE, trusted HTTPS, secure credential storage, and accepted Java policy boundaries. No server secrets or direct Kafka/database access belong in the app. Do not expose backend loopback services or weaken Windows firewall/TLS for mobile testing.
