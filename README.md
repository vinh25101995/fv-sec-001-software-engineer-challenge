# Ad Performance Aggregator (Java 21)

A command-line program for the FV-SEC001 challenge ([original repository](https://github.com/flinters-vietnam/recruitment/tree/main/fv-sec-001-software-engineer-challenge); a copy of the brief is in [CHALLENGE.md](CHALLENGE.md)). It reads the ~1 GB `ad_data.csv`, totals impressions, clicks, spend and conversions per campaign, and writes the 10 campaigns with the highest CTR and the 10 with the lowest CPA.

## Solution

- **Parallel streaming:** the file is split into newline-aligned byte ranges, one per thread. Each thread parses its range straight from bytes, without creating objects per row, into a small table of campaign totals. A gzip file or standard input is read by one thread.
- **Memory grows with campaigns, not rows:** the threads merge into one shared table, and each top 10 comes from a bounded heap, so nothing is copied or sorted.
- **Exact results:** spend is summed as integer micro-USD, and rankings compare exact ratios, with ties broken by `campaign_id`. This matters here: 46 of the 50 campaigns, including the whole CTR top 10, print the same CTR, `0.0275`.
- **Fails fast on bad input:** the first malformed row in the file stops the run with its byte offset and the reason, and nothing is written. Skipping it would silently give wrong totals.
- **Safe output:** both reports go to temporary files and are renamed into place only when both have been written.

Libraries: only the Java standard library at run time, and JUnit 5 for the tests.

[SOLUTION.md](SOLUTION.md) explains the design and the measurements behind it, and lists every input and output assumption.

## Results

The reports are in [`results/top10_ctr.csv`](results/top10_ctr.csv) and [`results/top10_cpa.csv`](results/top10_cpa.csv). Both match an independent `awk` aggregation of the full file exactly.

Performance on the 1 GB file (26,843,544 rows, 50 campaigns), with the recommended JVM options:

| Threads | Processing time | Process wall time | Peak memory (OS working set) | Peak JVM heap |
|---|---|---|---|---|
| 12 (default on this machine) | 0.62–0.66 s | 0.75–0.91 s | 51–52 MB | 5 MB |
| 1 | 2.38 s | 2.53 s | ~57 MB | 6 MB |

- Processing time is what the program reports, from reading to writing the results; process wall time adds JVM startup.
- About 32 MB of the working set is the bare JVM. Memory does not grow with the number of rows.
- Measured on 2026-12-13 at commit `51465e0`, with the file in the OS cache: AMD Ryzen 5 PRO 4650G (6 cores, 12 threads), 15.4 GB RAM, Windows 10, Amazon Corretto 21.0.5. Other machines will give other numbers.
- The full log is [`benchmarks/benchmark.log`](benchmarks/benchmark.log). [SOLUTION.md §5](SOLUTION.md#5-memory-and-speed) breaks the memory down and compares JVM options.

## Tests

`mvn test` runs 229 JUnit tests. On Windows 227 pass and 2 are skipped; in a Linux container 228 pass and 1 is skipped. The skipped ones are the file-permission test, which needs a POSIX file system, and `PerformanceTest`, which runs only on request.

| Area | Tests | What they check |
|---|---|---|
| Parsing (`RowParserTest`) | 77 | Every field rule, calendar dates, numeric limits, the last row with and without a newline, ids with equal hashes, no allocation per row |
| End to end (`AdAggregatorTest`) | 69 | The challenge's example rows, line endings, BOM, headers, malformed rows and their offsets, overflow, the same result for any thread count and buffer size, random files against an independent reference, the first error in file order whatever the timing, gzip and standard input |
| Ranking (`RankingsTest`, `TopKTest`) | 18 | CTR and CPA order, ties, exclusions, exact comparison when the rounded values tie, random data against a full sort |
| Totals and reports (`CampaignTotalsTest`, `CsvReportWriterTest`) | 24 | Rounding, empty CPA, replacing both files atomically, file permissions |
| Command line (`MainTest`, `CliOptionsTest`) | 16 | Arguments, standard input, exit codes 1 to 4, no output after an error |
| Building blocks (`CampaignTableTest`, `ChunkSplitterTest`, `ChunkAggregatorTest`, `MalformedRowExceptionTest`) | 24 | Hash table growth and collisions, range boundaries, interruption, error message length |
| `PerformanceTest` (opt-in) | 1 | Single-thread speed: 104 ns per row on this machine, against a limit of 170 |

`PerformanceTest` exists because a change that makes the parser twice as slow would still pass every other test. On another machine, set the limit with `-Dperf.maxNanosPerRow` from a run of a known-good commit.

## Setup

Requirements: JDK 21 or newer and Maven 3.8 or newer, or just Docker.
- macOS: `brew install --cask temurin@21` and `brew install maven`. With several JDKs installed, run `export JAVA_HOME=$(/usr/libexec/java_home -v 21)`.
- Linux: on Ubuntu 24.04, `sudo apt install openjdk-21-jdk maven`. Older distributions may lack JDK 21 or ship an older Maven; check `java -version` and `mvn -v`, or use [SDKMAN!](https://sdkman.io).

The dataset is not in this repository (it is 1 GB). Download `ad_data.csv.zip` from the original repository into the repository root and unzip it:

```bash
curl -L -o ad_data.csv.zip https://github.com/flinters-vietnam/recruitment/raw/main/fv-sec-001-software-engineer-challenge/ad_data.csv.zip
unzip ad_data.csv.zip
```

```powershell
# Windows PowerShell
curl.exe -L -o ad_data.csv.zip https://github.com/flinters-vietnam/recruitment/raw/main/fv-sec-001-software-engineer-challenge/ad_data.csv.zip
tar -xf ad_data.csv.zip
```

The zip is stored with Git LFS, so the `raw.githubusercontent.com` link, or a clone without Git LFS, gives a 134-byte pointer file instead. The real zip is 346 MB, with SHA-256 `18264bc95be8ce8fb49c219f9ea3f385071fa0f942387982ad89a55f97d90deb`.

## Build and run

```bash
mvn package     # compiles, runs the tests and builds target/ad-aggregator.jar
java -Xmx16m -XX:+UseSerialGC -jar target/ad-aggregator.jar --input ad_data.csv --output results/
```

| Option | Description |
|--------|-------------|
| `--input <file>` | Required. The CSV to read. A gzip file is recognized by its content, whatever its name, and `-` reads standard input. |
| `--output <dir>` | Required. The directory for `top10_ctr.csv` and `top10_cpa.csv`, created if missing. |
| `--threads <n>` | Optional, 1 to 64. Defaults to the number of processors, up to 64. Gzip files and standard input always use one thread. |

The JVM options are recommended but optional: the program needs only a few MB of heap, and Serial GC avoids the ~50 MB of native memory that G1 keeps. A gzip file or standard input is read by one thread, which takes about 5.8 s and 2.9 s respectively for the 1 GB file.

The program prints a summary:

```
Processed 26,843,544 rows for 50 campaigns in 0.64 s (threads: 12)
Wrote results\top10_ctr.csv
Wrote results\top10_cpa.csv
Peak JVM heap used: 5.1 MB
```

| Exit code | Meaning |
|------|---------|
| `0` | Success |
| `1` | Bad arguments, or the input file is missing |
| `2` | I/O error |
| `3` | Malformed input, or a campaign total that overflows. Nothing is written. |
| `4` | Internal failure, such as a bug or `OutOfMemoryError`. The stack trace goes to stderr, and nothing is written. |

To run one test class or method, or the performance test:

```bash
mvn test -Dtest=RankingsTest
mvn test -Dtest=AdAggregatorTest#aggregatesReadmeExample
mvn test -Dtest=PerformanceTest -Dperf=true
```

### Docker

```bash
docker build -t ad-aggregator .                  # also runs the tests
docker run --rm -v "$PWD:/data" ad-aggregator    # reads /data/ad_data.csv, writes /data/results/
```

- The reports the container writes are byte-identical to `results/`.
- The image sets `JDK_JAVA_OPTIONS="-Xmx16m -XX:+UseSerialGC"`, so the JVM prints a `NOTE: Picked up JDK_JAVA_OPTIONS` line. Override it with `-e JDK_JAVA_OPTIONS=...`.
- Docker Desktop on Windows and macOS runs containers in a VM, so a bind-mounted folder is slow: about 8.3 s for the 1 GB file, against 0.85–1.04 s from a Docker named volume once the file is cached.
- On Linux, add `--user "$(id -u):$(id -g)"` so the reports belong to you rather than to root. On SELinux systems such as Fedora and RHEL, add `:z` to the mount (`-v "$PWD:/data:z"`).

### Benchmark

```bash
powershell -ExecutionPolicy Bypass -File benchmarks/run-benchmark.ps1 > benchmarks/benchmark.log   # Windows
bash benchmarks/run-benchmark.sh > benchmarks/benchmark-$(uname -s).log                            # macOS, Linux
```

Both scripts run the same scenarios and record the time and peak memory of each run. The bash script reads peak memory (RSS) from `/usr/bin/time`; on Linux, install GNU `time` for it. It runs on the bash 3.2 that macOS ships, and it was tested on Linux, but not yet on a real Mac.

## AI assistance

This solution was developed with Claude Code and reviewed with the Claude app. The prompts are in [PROMPTS.md](PROMPTS.md).
