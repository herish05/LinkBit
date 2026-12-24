# Development guide

## Everyday commands

```sh
cargo build                      # engine and command-line tool
cargo test                       # engine tests
pnpm test                        # UI unit tests
pnpm dev                         # desktop app
cd apps/android && ./gradlew :core:test :app:assembleDebug
```

The Kotlin interop tests start `target/debug/mdlink`, so run `cargo build` first. On a computer with 8 GB of memory do not run Gradle and a full Rust build together.

## UI in a browser

```sh
cargo run -p mdlink-cli -- --dir /tmp/a --dev-bridge 1421   # prints a URL containing a secret
pnpm --filter desktop dev                                   # then open http://localhost:1420/?bridge=<that URL>
```

This drives a real engine. The bridge code is left out of production UI builds.

## Rename or recolour

Edit `packages/design-tokens/brand.json`, then:

```sh
python3 scripts/gen_tokens.py
python3 scripts/icon.py && (cd apps/desktop && pnpm tauri icon src-tauri/icons/icon.svg)
```

Also change `productName`, `title` and `identifier` in `tauri.conf.json`, the title in `apps/desktop/index.html`, and `applicationId` in the Android build. Changing an identifier after release makes it a different app.

## Changing the protocol

Change `wire.rs`, `Wire.kt` and `COMMUNICATION_PROTOCOL.md` together. If hashing or framing changes, update `scripts/make_vectors.py` and regenerate the vectors. That script is deliberately independent of both engines.

## Conventions

- Errors carry a stable `code` and a sentence that says what to do.
- The UI shows only what the engine reports. No placeholder devices, no invented progress.
- Never hold a lock across `await`, and never overwrite a user's file.
