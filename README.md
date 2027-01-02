# Vehicoule

A library for your music, video and books, on Android and Mac. Your files stay on your device and online content comes from
plugins you choose. No account, no server.

Nothing to install yet: the engine is being built.

- [What it does](docs/SCOPE.md)
- [How it is built](docs/ARCHITECTURE.md)
- [How it looks](docs/UI.md), with [drawings](docs/design) to open in a browser
- [Order of work](docs/PLAN.md)

## Build

Needs macOS on Apple silicon, [Nix](https://nixos.org/download) and the Android SDK, with its path in `local.properties`
(`sdk.dir=...`). Then, from `nix develop`:

```sh
./gradlew ktfmtFormat check                          # format, compile, test
./gradlew :api:updateKotlinAbi                       # accept a change of the border between screens and engine
./gradlew :android:assembleRelease                   # the app for a phone
./gradlew :desktop:run                               # the Mac app, on the regular JVM
./gradlew :desktop:createGraalvmNativeDistributable  # the real Mac app, in desktop/build/compose/binaries/main/graalvm-app
```

The Mac app started with `--check` tests that the database, plugin engine, tags, covers and playback (silent) work there, and that the
library of the media keys is there. With `--speed`, it measures the library and the player: close the app first, as it plays a few of your
songs. On a phone with the release app, `sh scripts/measure.sh <serial>` measures the start, the smoothness of the page you open and
scroll when it asks, and the memory, then runs the same checks and measures inside the app.
