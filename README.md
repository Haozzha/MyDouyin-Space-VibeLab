# MyDouyin Space for PICO VibeLab

This repository is the standalone Android export of [MyDouyin Space](https://github.com/Haozzha/MyDouyin-Space).
Source commit: [`2ed31807a2b327228ef49f7faebef7b80c6d5aab`](https://github.com/Haozzha/MyDouyin-Space/commit/2ed31807a2b327228ef49f7faebef7b80c6d5aab).

## Build

Use JDK 17 and Android SDK Platform 35. Set `ANDROID_HOME` to the SDK directory.
Run from this repository root:

```bash
./gradlew assembleRelease
```

The unsigned APK is `app/build/outputs/apk/release/app-release-unsigned.apk`.
PICO VibeLab signs the release. No signing key is required in this repository.
The cloud build uses Gradle 8.13 and AGP 8.13.2. It does not run Go or Node.js.

## Update

Make changes in the [development repository](https://github.com/Haozzha/MyDouyin-Space), then commit them.
Run `node scripts/export-pico-vibelab.mjs --out /path/to/new/export` there.
The exporter builds the ARM64 Go core with the Android NDK and verifies JNI exports and 16 KB ELF alignment.
`SOURCE_PROVENANCE.json` records the source commit and packaged library SHA-256.
See [the export guide](https://github.com/Haozzha/MyDouyin-Space/blob/2ed31807a2b327228ef49f7faebef7b80c6d5aab/space/vibelab/README.md) for requirements.

## Attribution

MyDouyin Space is derived from [margbug01/MyDouyin](https://github.com/margbug01/MyDouyin).
See [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
