# yaacc-libs

The shared Sendspin and multiroom player code of YAACC and of [yaasp](https://github.com/tobexyz/yaasp), a Sendspin player for old Android devices.

| module | contents |
|---|---|
| `multiroom` | the playback engine (chunk scheduling, drift control, sinks) and the audio codecs (PCM, FLAC, Opus, Vorbis) |
| `sendspin` | the Sendspin protocol: secure channel, handshake, session, pairing, the client roles (player, display, colour, visualizer) |

Status: the code is extracted **with its history** from the `yaacc-code` repository (branch `feat/sendspin-group-manager`) and made to build and test on
its own at `minSdk 19`. Until the first release the work is on feature branches. Whether the library stays shared or whether `yaacc-code` and `yaasp` keep
language-level specific copies is decided by lint at `minSdk 19` (see the `yaasp` repository, `.claude/specs/2026-12-08-old-android-player/decisions.md`, D9).

Licensed under the GNU General Public License v3.
