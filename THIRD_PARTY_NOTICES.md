# Third-party notices

FoldGPT depends on independent open-source projects. The host's GPL-3.0-or-later license does not replace the licenses and notices of those components.

| Component | Source and attribution |
| --- | --- |
| Termux:VA, Mesa for Android Container, and libEGL | The Android MediaCodec service and probe are built from [lfdevs/termux-va](https://github.com/lfdevs/termux-va/tree/8b3bb8dc87c6f018817da731d5642c644a13d39d). The private Debian driver uses [lfdevs/mesa-for-android-container](https://github.com/lfdevs/mesa-for-android-container/tree/406c855703729224ee9eb2cbe9334f687167f99d) and Debian libegl1. Source identities, notices and relevant daemon/probe source are packaged under `assets/termux-va/upstream/`. |
| Twig folder illustrations | Nine unchanged upstream vectors by vale and Twig contributors. [Source and attribution](android/app/src/main/assets/upstream/twig-folders/NOTICE.md) and [GPL-3.0](android/app/src/main/assets/upstream/twig-folders/LICENSE) are included with the artwork. |
| Termux:X11 | Modified committed source in [`vendor/termux-x11`](vendor/termux-x11), based on revision `9df8b767645aa0d0a2f2576767449df55b41962f`; retain its [GPL v3 license](vendor/termux-x11/LICENSE) and nested notices |
| PRoot | Committed source in [`vendor/proot`](vendor/proot), based on revision `7266fb3e8516535682f5a9c8f3a7e70f6506eddb`; retain its [copyright and license notices](vendor/proot/COPYING) and source headers |
| OpenAI Codex / Termux Packages | Termux community CLI and dependency distribution; versions and hashes in [packages.lock.json](runtime/termux/packages.lock.json), [Termux packaging recipes](https://github.com/termux/termux-packages). Prefix relocation only in this project. Codex [Apache-2.0 license](docs/licenses/codex-LICENSE) and [NOTICE](docs/licenses/codex-NOTICE) retained; each dependency keeps its own installed notices. |
| dsh-Go phone control | Ported modules and their upstream notices are recorded under [third-party/dsh-go-phone](third-party/dsh-go-phone) |
| Duck Detector Refactoring Live Updates | Notification presentation and permission handling adapted from [Duck Detector Refactoring](https://github.com/eltavine/Duck-Detector-Refactoring) at `ba8ea3c496a5348c977e87ce565c870a565fb5ee`; Copyright 2026 Duck Apps Contributor, [Apache-2.0 license](third-party/duck-detector-live-updates/LICENSE). Codex uses framework APIs and indeterminate agent-task progress. |
| Apache Commons components | Installer dependencies resolved by Gradle; Apache License 2.0. Keep each artifact's LICENSE and NOTICE when preparing a binary distribution |
| desugar_jdk_libs NIO | Java API backports from [google/desugar_jdk_libs](https://github.com/google/desugar_jdk_libs), resolved as `desugar_jdk_libs_nio:2.1.5`; GPL-2.0 with the Classpath Exception |
| Other toolchain and runtime components | Each prepared-source/build manifest identifies its own upstream inputs and licenses. Preserve those notices with its source and any separately built artifacts |

Vendored Termux:X11 includes dependency-specific licenses, including [Android shared-memory support](vendor/termux-x11/lorie/src/main/cpp/lorie/shm/LICENSE) and [bzip2](vendor/termux-x11/lorie/src/main/cpp/bzip2/LICENSE). Consult the full source trees and build manifests before packaging; this table is an entry point, not a complete binary bill of materials.

The native full APK excludes the proprietary desktop client. The desktop bundle previously offered for 1.0.0.28 has been withdrawn. The proprietary client remains subject to its own terms and is not covered by the repository license. ChatGPT and OpenAI are marks of OpenAI; Samsung, Galaxy, and Knox are marks of Samsung. FoldGPT is independent and has no endorsement or certification from either company. See [LEGAL.md](LEGAL.md) for distribution scope.
