# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

A Java 21 CLI for the recruitment challenge FV-SEC001 (brief in `CHALLENGE.md`). It streams the ~1 GB `ad_data.csv`, totals per `campaign_id`, and writes `top10_ctr.csv` and `top10_cpa.csv`.

What belongs in each document (state each fact once and link to it from elsewhere):
- `README.md`: for the reviewer, kept short. The solution in brief, results, tests, setup, how to run.
- `SOLUTION.md`: how it works and why, the measurements behind the choices, and every input and output assumption. Update it with any behavior change.
- `PROMPTS.md`: the user's AI prompts, **raw and unedited**. Never rephrase or reformat it; append verbatim text only when the user asks.

## Commands

The build needs JDK 21. If `java` on PATH is older, point `JAVA_HOME` at a JDK 21 first (Git Bash):

```bash
export JAVA_HOME="/path/to/jdk-21"
mvn package                                    # compile, run all tests, build target/ad-aggregator.jar
mvn test -Dtest=AdAggregatorTest               # one class
mvn test -Dtest=AdAggregatorTest#aggregatesReadmeExample   # one method
mvn test -Dtest=PerformanceTest -Dperf=true    # opt-in single-thread throughput check
"$JAVA_HOME/bin/java" -Xmx16m -XX:+UseSerialGC -jar target/ad-aggregator.jar --input ad_data.csv --output results/ [--threads N]   # --input also takes a .gz file or - (stdin)
powershell -ExecutionPolicy Bypass -File benchmarks/run-benchmark.ps1 -Java "$JAVA_HOME/bin/java.exe" > benchmarks/benchmark.log   # Windows
bash benchmarks/run-benchmark.sh --java "$JAVA_HOME/bin/java" > benchmarks/benchmark-$(uname -s).log           # macOS/Linux
```

## Code map

Package `vn.flinters.adagg`: `Main` → `AdAggregator` (header check, `ChunkSplitter`, one `ChunkAggregator` with its own `RowParser` per thread) → `SharedCampaignTable` → `Rankings`/`TopK` for each `OutputReport` → `CsvReportWriter.writeAll`. `Column` defines the input layout. SOLUTION.md sections 2 and 3 describe each part.

## Rules that are easy to break

- **Malformed input fails fast** (exit code 3, no output). The user chose this: never change it to skipping rows. The reported row must be the first in the file whatever the timing (`AdAggregatorTest.reportsTheFirstMalformedRowInFileOrderWhateverTheThreadTiming`).
- Exit code 1 is only for bad arguments. An unexpected `RuntimeException` or `Error`, including OOM, is exit code 4.
- The result must be identical for any `--threads`, buffer size or local campaign limit, and for file, stream and gzip input (`AdAggregatorTest.resultIsIdenticalRegardlessOfThreadCountAndBufferSize`, `matchesAnIndependentReferenceOnRandomFiles`).
- Money is `long` micro-USD, and rankings compare exact ratios. Never use floating point or rounded values for either: almost every CTR in the real data rounds to the same value.
- Memory holds each campaign once. Do not reintroduce per-worker full tables, a `String`-keyed copy of the results, or a sort of all campaigns; ranking goes through `TopK` over `AggregationResult.campaigns()`.
- **Hot path:** keep the per-byte work in `RowParser.parseRow`, which runs once per row. Never put a per-byte loop in `ChunkAggregator.call()`: it runs once per thread, so the JIT can only compile it through on-stack replacement, which measured about 2× slower cold. Keep one pass per line and one loop per field, allocate nothing per row (`RowParserTest.doesNotAllocatePerRowForKnownNonAsciiCampaigns`), and validate UTF-8 strictly only on a campaign's first insert. Run `PerformanceTest` after touching `RowParser` or `ChunkAggregator`.
- Keep `ChunkAggregator.DEFAULT_BUFFER_SIZE` (128 KiB) well below 512 KiB. A larger buffer is a G1 humongous object, breaks `-Xmx16m` with 12 threads, and doubles native memory through NIO's temporary direct buffer.
- Each worker opens its own `FileChannel`, because interrupting a thread closes the channel it reads.
- Write reports only through `CsvReportWriter.writeAll` (temporary files, then atomic renames), and never create those files with `Files.createTempFile`: it makes them `0600` on POSIX and the rename keeps that (`CsvReportWriterTest.reportsGetTheDefaultPermissionsForNewFiles`, POSIX only).
- The JVM options (`-Xmx16m -XX:+UseSerialGC`) belong in the README and in the Dockerfile's `ENV JDK_JAVA_OPTIONS`, never in code or in `ENTRYPOINT`, where an environment variable could not override them.
- Keep types package-private unless an outside caller needs them (`package-info.java`).
- `results/` holds the committed reports. Regenerate it after any change to the output, and keep it byte-identical to the program's output (LF, enforced by `.gitattributes`).
- Keep `benchmarks/run-benchmark.sh` compatible with bash 3.2, the version macOS ships.
- `ad_data.csv` (1 GB) is git-ignored and must never be committed.
