# yaacc-libs

The shared Sendspin and multiroom player code of YAACC and of [yaasp](https://github.com/tobexyz/yaasp), a Sendspin player for old Android devices.

| module | contents |
|---|---|
| `multiroom` | the playback engine (chunk scheduling, drift control, sinks) and the audio codecs (PCM, FLAC, Opus, Vorbis) |
| `sendspin` | the Sendspin protocol: secure channel, handshake, session, pairing, the client roles (player, display, colour, visualizer) |

Status: the code is extracted **with its history** from the `yaacc-code` repository (branch `feat/sendspin-group-manager`) and made to build and test on
its own at `minSdk 19`. Until the first release the work is on feature branches. Whether the library stays shared or whether `yaacc-code` and `yaasp` keep
language-level specific copies is decided by lint at `minSdk 19` (see the `yaasp` repository, `.claude/specs/2026-12-08-old-android-player/decisions.md`, D9).

## Build and test

```
export ANDROID_HOME=...            # an Android SDK with platform 35
./gradlew :multiroom:testDebugUnitTest :sendspin:testDebugUnitTest   # JVM tests
./gradlew :multiroom:lintDebug :sendspin:lintDebug                   # lint at minSdk 19: a call that needs a newer API is an error
```

The code is Java 8 source level; `java.util.function`, `java.util.Base64` and similar come from core library desugaring in the app that uses the library. Where a
platform call needs a newer Android than 4.4 the code keeps a fallback (`AudioTrackSink`, `MediaCodecDecoder`) and tests the pure parts on the JVM.
The library has no logger of its own: `de.yaacc.logging.LibLog` is silent until the app sets a sink (`LibLog.setSink`).

The tests of the rig (a Sendspin reference player in Docker) skip themselves when it is not running.

Licensed under the GNU General Public License v3.
