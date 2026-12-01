# Virtual BetterDriver

BetterDriver for sim racing: a Windows app that reads live telemetry from iRacing (then ACC and
Assetto Corsa) and gives BetterDriver's spoken cues, built on BetterDriver's shared core.

Plan: Confluence "Virtual BetterDriver" (space B). Work is tracked in Jira project FBBD, label
`VirtualBD`, epic FBBD-488.

## Modules

| Module | Holds |
| --- | --- |
| `iracing` | iRacing's irsdk data: .ibt files and live shared memory (Windows, JNA) |
| `bridge` | iRacing samples as BetterDriver import points and VBO files |
| `cli` | Command-line tools: live variable list, .ibt to VBO |
| `betterdriver/` | BetterDriver, as a git submodule; its Kotlin Multiplatform core is built with this build |

## Build

JDK 17 (the toolchain) and 21. Clone with `git clone --recurse-submodules`.

```
./gradlew test                 # unit tests
./gradlew :cli:installDist     # cli/build/install/vbd/bin/vbd(.bat)
```

On the sim PC, the CI artifact `VirtualBetterDriver-windows` needs no Java: `VirtualBetterDriver.exe` is the app
and `vbd.exe` next to it is the command line (run it from a terminal). `vbd live-vars` while iRacing is on track lists the live variables, and
`vbd to-vbo <file.ibt>` makes a VBO that BetterDriver imports (Sessions, Import).

On first launch the app opens in a compact driving view. Drag its title bar to position it.
The pin keeps it above other windows, the speaker toggles coaching audio, and the arrows switch
the same window between the compact view and the full session and coach controls. The lap clock
gives way to a spoken cue for eight seconds. The delta compares the last two completed laps.
