# Virtual BetterDriver

BetterDriver for sim racing. Plan and decisions: Confluence "Virtual BetterDriver" (space B). Work:
Jira project FBBD, label `VirtualBD`, epic FBBD-488; name the issue in commits and code comments, as
BetterDriver does.

- `betterdriver/` is the BetterDriver repo as a git submodule, included with `includeBuild`; only its
  Kotlin Multiplatform core is built (`betterdriver.coreOnly`, set in `settings.gradle.kts`). Never
  change BetterDriver code here: a core change is a pull request to FlappedEar/BetterDriver, then a
  submodule bump.
- `iracing`: iRacing's irsdk layout (.ibt files, live shared memory via JNA). No BetterDriver code.
- `bridge`: iRacing samples as BetterDriver import points, channels and VBO files.
- `cli`: `vbd live-vars`, `vbd vars <file.ibt>`, `vbd to-vbo <file.ibt>`.

Build: `./gradlew test` (JDK 17 toolchain, like BetterDriver's core). Clone with `--recurse-submodules`.
