# Ad Performance Aggregator (Java 21)

A command-line program that streams the ~1 GB `ad_data.csv` and writes the 10 campaigns with the highest CTR and the 10 with the lowest CPA. Written for the FV-SEC001 challenge; the original brief is in [CHALLENGE.md](CHALLENGE.md).

- On the development machine (see [Performance](#performance)) it processes **26.8 M rows (1.04 GB) in about 0.65 s** on 12 threads, or 2.4 s on one thread. The OS peak working set is about **51–53 MB**, roughly 32 MB of which is the bare JVM. The live heap is only a few MB, so it runs with `-Xmx16m -XX:+UseSerialGC`.
- Memory grows with the number of distinct campaigns, never with the number of rows, and holds each campaign once: a million campaigns fit in a 256 MB heap.
- Reads a plain CSV in parallel; also reads a gzip-compressed CSV or standard input, sequentially.
- Results are **exact**: spend is summed as integer micro-USD, and rankings compare exact ratios.
- **Fails fast** on malformed input, giving the byte offset and reason of the first bad row in the file, and writes no partial output. Both reports go to temporary files first and are renamed into place only after both writes succeed.

Every input and output assumption, and the design rationale, is in **[SOLUTION.md](SOLUTION.md)**.

## Setup

Requirements:
- JDK 21 or newer.
- Maven 3.8 or newer.

Runtime dependencies: none, only the Java standard library. Test dependency: JUnit 5 (`junit-jupiter` 5.11).

Unzip the dataset into the repository root:

```bash
unzip ad_data.csv.zip
```

## Build and test

```bash
mvn package               # compiles, runs all tests, builds target/ad-aggregator.jar
mvn test                  # tests only
mvn test -Dtest=RankingsTest                        # one test class
mvn test -Dtest=AdAggregatorTest#aggregatesReadmeExample   # one test method
mvn test -Dtest=PerformanceTest -Dperf=true                # opt-in throughput check (see below)
```

`PerformanceTest` is skipped unless `-Dperf=true` is given, because timing depends on the machine. It generates 5 M rows, runs the program three times in a fresh JVM on one thread, and fails if the best run is slower than `-Dperf.maxNanosPerRow` (default 170 ns per row, about 1.5× the development machine's 113 ns). On another machine, set the limit from a run of a known-good commit. It exists because a change that makes the parser twice as slow still passes every functional test.

## Run

```bash
java -Xmx16m -XX:+UseSerialGC -jar target/ad-aggregator.jar --input ad_data.csv --output results/
```

The two JVM options are recommended but optional. They are JVM options rather than something hard-coded, so they can be changed without rebuilding.
- `-Xmx16m`: the program needs only a few MB of heap. Without a cap, the JVM picks a max heap of a quarter of RAM and sizes its GC structures to match.
- `-XX:+UseSerialGC`: G1, the default, keeps about 50 MB of native bookkeeping even for a 16 MB heap, while Serial GC needs about 0.1 MB. It is also slightly faster for this single-pass batch job, which allocates almost nothing.
- Together they cut committed (private) memory from about 352 MB (JVM defaults) or about 112 MB (`-Xmx16m` with G1) to about **60 MB**. Run time stays the same or improves: 0.65–0.70 s, against 0.70–0.78 s for the other two.

| Option | Required | Description |
|--------|----------|-------------|
| `--input <file>` | yes | CSV to aggregate. A gzip-compressed file is recognized by its content, whatever its name. `-` reads standard input. |
| `--output <dir>` | yes | Directory for `top10_ctr.csv` and `top10_cpa.csv`. Created if missing. |
| `--threads <n>` | no | Number of worker threads, 1 to 64. Defaults to the number of available processors, capped at 64. Gzip files and standard input are always read by one thread. |

A plain file is split into byte ranges that are read in parallel. A gzip file or a pipe can't be split, so it is read sequentially; for the 1 GB file that takes about 5.8 s from `ad_data.csv.gz` and 2.9 s from plain standard input, with the same results:

```bash
java -Xmx16m -XX:+UseSerialGC -jar target/ad-aggregator.jar --input ad_data.csv.gz --output results/
some-producer | java -Xmx16m -XX:+UseSerialGC -jar target/ad-aggregator.jar --input - --output results/
```

Example output:

```
Processed 26,843,544 rows for 50 campaigns in 0.68 s (threads: 12)
Wrote results\top10_ctr.csv
Wrote results\top10_cpa.csv
Peak JVM heap used: 5.0 MB
```

Exit codes:

| Code | Meaning |
|------|---------|
| `0` | Success |
| `1` | Bad arguments, or the input file is missing |
| `2` | I/O error |
| `3` | Malformed input, or a campaign total that overflows. Nothing is written. |
| `4` | Internal failure: a bug, or a resource limit such as `OutOfMemoryError`. The stack trace goes to stderr. Nothing is written. |

### Docker

```bash
docker build -t ad-aggregator .
docker run --rm -v "$PWD:/data" ad-aggregator        # reads /data/ad_data.csv, writes /data/results/
```

The image sets `JDK_JAVA_OPTIONS="-Xmx16m -XX:+UseSerialGC"`, so the JVM prints a `NOTE: Picked up JDK_JAVA_OPTIONS: ...` line to stderr. To change the options, override them at run time, for example `docker run -e JDK_JAVA_OPTIONS="-Xmx64m -XX:+UseG1GC" ...`. The build stage runs the full test suite. The image is about 320 MB (JRE 21). Tested with Docker Desktop 20.10 on Windows (WSL2 VM: 6 CPUs, 2 GB RAM). The container output is byte-for-byte identical to `results/`.

| Where the CSV lives | Processing time |
|---------------------|-----------------|
| Windows folder bind-mounted (`-v E:/...:/src`) | ~8 s |
| Docker named volume, file not in the VM's page cache | 3.4–4.8 s |
| Docker named volume, file cached | 1.30–1.67 s |

The program itself is the same in every row; the difference is file I/O. The 2 GB VM cannot always keep the 1 GB file cached, so in-container times vary from run to run. On Docker Desktop for Windows or macOS, bind-mounted host folders are slow, so for a fair benchmark put the data in a named volume:

```bash
docker volume create adagg-data
docker run --rm -v "$PWD:/src:ro" -v adagg-data:/data --entrypoint cp ad-aggregator /src/ad_data.csv /data/
docker run --rm -v adagg-data:/data ad-aggregator
```

## Results

The generated files are committed in [`results/`](results):
- [`top10_ctr.csv`](results/top10_ctr.csv)
- [`top10_cpa.csv`](results/top10_cpa.csv)

Both files were checked against an independent `awk` aggregation of the full CSV, and both match exactly.

## Performance

These numbers belong to one machine and one commit: an AMD Ryzen 5 PRO 4650G (6 cores, 12 threads), 15.4 GB RAM, Windows 10, Amazon Corretto 21.0.5, with a warm file cache. They will differ elsewhere and may go stale as the code changes. The full log, [`benchmarks/benchmark.log`](benchmarks/benchmark.log), starts with the commit and date it measured. To measure your own machine, run `benchmarks/run-benchmark.ps1`; to check for a regression, use `PerformanceTest` (see [Build and test](#build-and-test)).

| Scenario | Processing time | Process wall time | OS peak working set | Peak private (committed) | Peak JVM heap |
|----------|-----------------|-------------------|---------------------|--------------------------|---------------|
| 12 threads, `-Xmx16m -XX:+UseSerialGC` (recommended) | 0.65–0.70 s | 0.79–0.83 s | 51–53 MB | ~60 MB | 5 MB |
| 12 threads, `-Xmx16m` (G1) | 0.70–0.78 s | 0.82–0.93 s | 50–54 MB | ~112 MB | 6 MB |
| 12 threads, JVM defaults | 0.77–0.78 s | 0.90–0.92 s | 55–57 MB | ~352 MB | 10 MB |
| 4 threads, recommended | 0.74 s | 0.89 s | ~53 MB | ~59 MB | 6 MB |
| 1 thread, recommended | 2.38 s | 2.54 s | ~55 MB | ~64 MB | 4 MB |

- "Processing time" is the time the program reports itself, from reading to writing the results. "Process wall time" adds JVM startup.
- Working set means the memory pages the process actually touched. Private bytes means what it committed (reserved and backed), even if never touched.

**Where the working set goes** (recommended options, measured with Native Memory Tracking and a JVM that does nothing):

| Part | Approx. size |
|---|---|
| Bare JVM (prints a line and exits) | ~32 MB |
| C2 JIT compiler arenas while compiling the parser (temporary) | ~14 MB peak |
| Java heap: capped at 16 MB, ~5 MB used | ≤ 16 MB |
| Read buffers: 128 KiB per thread, plus the same again in native memory for NIO's temporary direct buffer | ~3 MB with 12 threads |
| Serial GC bookkeeping | ~0.1 MB |
| Application data: 50 campaigns in one shared table, plus each worker's small private table | < 0.1 MB |

Memory use does not grow with the number of rows. It grows with the number of distinct campaigns, about 190 bytes each at peak. A synthetic file with 5 M rows and 993,317 campaigns:

| Version | Smallest heap that works | Peak heap | Time (12 threads) |
|---|---|---|---|
| Before: a full table per worker, copied to a map and a sorted list | `-Xmx1g` (`OutOfMemoryError` at 256 MB) | 957 MB | 7.1 s |
| Now: one shared table, workers drain small private tables into it, ranking reads it lazily | `-Xmx128m` (slow; 2.1 s at `-Xmx256m`) | 192 MB | 2.1–2.2 s |

The numbers in the table at the top of this section come from two rounds of profiling:

| Change | Peak working set | 12 threads | 1 thread |
|---|---|---|---|
| Original version (1 MiB buffer, G1) | 83–91 MB | ~1.2 s | ~5.6 s |
| Read buffer 1 MiB → 128 KiB | 61–71 MB | ~1.1 s | ~5.1 s |
| Parser restructured, `-XX:+UseSerialGC` | 51–53 MB | 0.65–0.70 s | 2.4 s |

- **Read buffer:** a 1 MiB array is a "humongous" object in G1 and takes up two whole heap regions, so 12 threads failed with `OutOfMemoryError` under `-Xmx16m`. `FileChannel.read` into a heap buffer also copies through a per-thread temporary direct buffer of the same size.
- **Parser:** the cold run was about twice as slow as a warm run. The per-byte newline scan lived in a loop that runs once per thread, so it could only be optimized by on-stack replacement, and C2 deoptimized it mid-run. The rewrite moves the scan into a method called once per row and parses each line in one pass. That halved the CPU time per row (~190 ns → ~90 ns) and the JIT's compile memory (~28 MB → ~14 MB peak). Details are in [SOLUTION.md](SOLUTION.md).

## How it works

1. **Validate the header**, then **split** the data into one byte range per thread, with each boundary moved to just after a newline. (A gzip file or standard input is not split: one thread reads it to the end through the same parser.)
2. **Parse in parallel**: each worker opens its own `FileChannel` and reads its range into a reusable 128 KiB buffer.
   - `RowParser` scans each line once, finding the newline and comma positions together, then validates and converts each field in a single loop.
   - It works directly on bytes, with no per-row `String` or object allocation.
   - It accumulates into a small private byte-keyed hash table of `long` totals.
3. **Merge** as it goes: a worker drains its private table into one shared table, split into 64 independently locked stripes, when the private table holds 4,096 campaigns and at the end of its range. This is exact integer addition, so the result is the same for any thread count.
4. **Rank** with a bounded heap (`TopK`, a `PriorityQueue` capped at 10, O(n log k)), reading the shared table without copying or sorting it. It compares exact ratios by cross-multiplication, and ties go by `campaign_id`.
5. **Write** the CSVs, rounding HALF_UP: spend and CPA to 2 decimals, CTR to 4.

If a chunk hits a malformed row, later chunks are cancelled and earlier ones finish, so the error reported is always the first one in the file.

Notable decisions, explained in [SOLUTION.md](SOLUTION.md):
- spend held at 6-decimal precision (micro-USD);
- fail-fast instead of skipping malformed rows;
- an empty CPA cell for zero conversions;
- exact ranking even when the rounded CTRs are all identical (`0.0275`).

## Project layout

```
src/main/java/vn/flinters/adagg/
  Main, CliOptions            CLI entry point and argument parsing
  OutputReport                the reports: file names, selection, top-N
  Column                      the input columns: header and field positions
  AdAggregator                header check, gzip/stdin detection, chunking, thread pool, first-error reporting
  ChunkSplitter               newline-aligned byte ranges
  ChunkAggregator             buffered read loop for one chunk or stream
  RowParser                   single-pass byte-level row parser and validator
  CampaignTable, CampaignStats  allocation-free accumulation
  SharedCampaignTable         the one merged table, lock-striped
  CampaignTotals, AggregationResult  results
  TopK, Rankings              bounded-heap top-k, CTR and CPA ordering
  CsvReportWriter             output formatting
src/test/java/...             227 JUnit tests: parsing, malformed rows, first-error determinism, dates, numeric limits, UTF-8 ids, hash collisions, per-row allocation, chunk boundaries, stream and gzip input, randomized comparisons with reference implementations, rankings, heap, report writing, CLI and exit codes; plus the opt-in PerformanceTest
```

## AI assistance

This solution was developed with Claude Code. The prompts are in [PROMPTS.md](PROMPTS.md).
