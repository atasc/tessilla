# Tessilla performance on Linux

These measurements compare revision `1f04e3a` with the optimized working tree. Both builds used
Tessilla 0.40.10, Oracle JDK 27.0.1.0.2 and JavaFX 27.0.1.1 on an Intel Core i9-11900K running
Ubuntu 26.10 x86-64.

## Restoring a workspace

With one local terminal, 500 saved hosts and 25 SSH tabs waiting for confirmation, the median
time to the application's `Tessilla started` message fell from **2.12 s to 1.62 s**. The process
used **66 MiB less memory** two seconds later.

| Median over seven launches | Before | After |
|---|---:|---:|
| Startup with the saved workspace | 2,115 ms | 1,623 ms |
| Process CPU time from launch to the sample | 15.22 s | 6.43 s |
| Proportional set size (PSS) | 486.6 MiB | 420.8 MiB |
| Resident set size (RSS) | 572.2 MiB | 506.5 MiB |

Both launchers came from freshly extracted Debian packages with working AOT caches. The runs
alternated between builds under Xvfb with temporary home directories, update checks disabled
and synthetic profiles. The test checked that all 26 tabs were saved again on exit. No remote
connection was confirmed. The startup message marks the end of window and session setup. It
does not measure time to the first rendered frame or to a remote shell.

CPU time sums work across the application's threads, so it can exceed elapsed time. PSS divides
shared pages among the processes using them. RSS counts those pages in full. These snapshots
exclude child processes and give no measure of peak or long-running memory use. Background load
varied during the test. The individual workspace launches ranged from 1.75 to 7.18 s before the
changes and from 1.43 to 6.44 s afterwards.

For a single local terminal, the first series coincided with CPU saturation. Individual startups
varied from 0.80 to 3.90 s across builds. Repeating seven launches per build under steadier load
gave medians of **862 ms before and 844 ms after**. That small difference falls within normal
run-to-run variation. Median CPU time to the same sample fell from 2.50 to 1.78 s and PSS from
266.0 to 263.2 MiB.

## Terminal, file manager and SSH

| Work per pass | Before | After | Java allocation before | Java allocation after |
|---|---:|---:|---:|---:|
| Filter 64 MiB of plain terminal text | 144 ms | 22 ms | 64.2 MiB | 64.2 MiB |
| Filter 64 MiB of coloured terminal text | 219 ms | 54 ms | 128.2 MiB | 64.2 MiB |
| Refresh 5,000 files with 1,000 selected | 914 ms | 11 ms | 32.8 MiB | 1.6 MiB |
| Read 500 profiles and restore 25 SSH session titles | 31 ms | 7 ms | 26.8 MiB | 1.2 MiB |

These are component measurements. Each workload used five fresh JVMs per build in alternating
order. The table shows the median of each process's median over five passes after the first pass.
Times include the Java work described below. Allocation counts bytes allocated during the pass,
including objects already collected by the end. Live memory and native allocations are separate.

- **Terminal output.** A synthetic source sent 80-byte lines through `ProgramOutput` to a null
  output stream. The coloured lines included two ANSI colour sequences. The filter skips runs
  of ordinary ASCII and avoids making strings for colour and cursor commands. It still tracks
  UTF-8 characters and control sequences across reads. The allocation counter covers all JVM
  threads here, including the thread reading the source. Rendering and SSH traffic are excluded.
  Plain-text timings ranged from 89 to 193 ms before the changes and from 21 to 69 ms afterwards.
- **File refresh.** A headless JavaFX table received new file sizes with the same names. The test
  checked the indices of all 1,000 selected files after sorting. The table now restores them in
  one operation and counts selected files without copying the selection. Folder synchronization
  also recounts once after Select all or Select none and checks each choice against the sorted
  preview by path and by full entry equality.
- **Session titles.** Startup already reads the profiles for terminal colours. Reusing them for
  the titles reduced reads of the local JSON file from 26 to 1. Each pane keeps its own confirmation,
  and the connection still reads the latest profile. Allocation for both this and the file table
  was measured on the JavaFX thread. No SSH login or file transfer was timed.

## JVM and packaging

Gradle, the IDE argument file and the launchers use `-XX:CICompilerCount=2`. This limits the
compiler threads to two on a machine where HotSpot previously allowed twelve. The JVM can still
use both C1 and C2. The maximum heap stays at 768 MiB to accommodate large vaults. The G1 settings
for returning memory after bursts of output are unchanged.

Linux packages continue to use Project Leyden. The release workflow builds the Debian and RPM
packages from one trained app image. The launcher, runtime, JAR order and JAR timestamps must
match the cache. To check a freshly built Debian package after extraction, run the following
on Linux with Xvfb and xauth installed.

```sh
./gradlew packageDeb
packaging/check-deb-aot.sh build/distributions/tessilla_0.40.11_amd64.deb
```

The [check](../packaging/check-deb-aot.sh) runs the extracted launcher in a temporary home.
It requires AOT for that process and checks that the JVM reports `source: shared objects file`
for `TessillaApp`, `WorkspaceView` and `ProgramOutput`. The normal launcher still permits fallback.
Starting a separate extracted copy with the cache removed also succeeded and loaded
`TessillaApp` from its JAR. A second package built with `-PnoAotCache` started normally and
the check correctly reported the missing cache. The check runs independently of GitHub Actions.

Both local builds logged the same warning during recording. HotSpot skipped Bouncy Castle's
`ParameterisedDRBG` class. It completed the cache in both cases. The optimized package contained
a 67.7 MiB archive, and all 25 JAR timestamps matched the training timestamp after extraction.
