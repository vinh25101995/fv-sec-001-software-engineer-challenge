# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

This is a solution to a recruitment challenge (FV-SEC001; the brief is in `CHALLENGE.md`). It is a Java 21 CLI that streams the ~1 GB `ad_data.csv`, aggregates totals per `campaign_id`, and writes `top10_ctr.csv` and `top10_cpa.csv`. `SOLUTION.md` is the authoritative list of input and output assumptions and design decisions: keep it in sync with any behavior change.

## Commands

The build needs JDK 21. If `java` on PATH is older, point `JAVA_HOME` at a JDK 21 first (Git Bash):

```bash
export JAVA_HOME="/path/to/jdk-21"
mvn package                                    # compile, run all tests, build target/ad-aggregator.jar
mvn test -Dtest=AdAggregatorTest               # one class
mvn test -Dtest=AdAggregatorTest#aggregatesReadmeExample   # one method
"$JAVA_HOME/bin/java" -Xmx16m -XX:+UseSerialGC -jar target/ad-aggregator.jar --input ad_data.csv --output results/ [--threads N]
powershell -ExecutionPolicy Bypass -File benchmarks/run-benchmark.ps1 -Java "$JAVA_HOME/bin/java.exe" > benchmarks/benchmark.log
```

## Architecture (package `vn.flinters.adagg`)

The pipeline is: `Main` → `AdAggregator.aggregate` → `Rankings` → `CsvReportWriter`.

- `AdAggregator` validates the header, then uses `ChunkSplitter` to cut the data section into newline-aligned byte ranges, one per thread. It runs one `ChunkAggregator` per range on a fixed pool and merges the results.
- `ChunkAggregator` is only the read loop. It uses positional `FileChannel` reads into one reusable buffer, hands each line to `RowParser.parseRow`, and carries lines that span buffer refills to the front of the buffer.
- `RowParser` is the hot path. It is created inside `call()` by the worker thread and parses straight from bytes, with no per-row allocation. It accumulates into `CampaignTable`, an open-addressing map keyed by byte slices with caller-supplied hashes, holding `CampaignStats` (mutable `long` totals with `Math.addExact`).
- Money is held as **`long` micro-USD (6 decimals)**, never as floating point. `CampaignTotals` is the immutable result. `ctr()` and `cpa()` return `Optional<BigDecimal>` and are used only for output formatting.
- `Rankings` uses `TopK`, a bounded `PriorityQueue` with the worst element at the root. Its comparators compare exact ratios by `BigInteger` cross-multiplication and break ties by `campaign_id`. In the real data every CTR rounds to 0.0275, so never rank on rounded values.

## Rules that are easy to break

- Malformed input **fails fast**. `MalformedRowException` (with byte offset, reason and row) gives exit code 3 and no output files. The user chose this deliberately: do not change it to skipping rows.
- Results are only written after aggregation fully succeeds, through `CsvReportWriter.writeAll` (temp files, then atomic renames). Do not write the reports directly to their targets.
- The aggregate result must be identical for any `--threads` or buffer size. `AdAggregatorTest.resultIsIdenticalRegardlessOfThreadCountAndBufferSize` guards this.
- Keep `ChunkAggregator.DEFAULT_BUFFER_SIZE` (128 KiB) well below 512 KiB. A larger buffer becomes a G1 humongous object, breaks `-Xmx16m` with 12 threads, and doubles native memory through the NIO temporary direct buffer. 1 MiB was measured to be no faster.
- Keep the per-byte work inside `RowParser.parseRow`, which is called once per row. **Never put a per-byte loop in `ChunkAggregator.call()`.** That method runs once per thread, so the JIT can only optimize such a loop through on-stack replacement, and that measured as a ~2× slower cold run plus mid-run deoptimization. Keep each line to one pass and each field to one loop, and run strict UTF-8 validation only on a campaign's first insert. `RowParserTest.doesNotAllocatePerRowForKnownNonAsciiCampaigns` guards the per-row allocation.
- The JVM options (`-Xmx16m -XX:+UseSerialGC`) live in the README and in the Dockerfile's `ENV JDK_JAVA_OPTIONS`, never in code. A command-line `-Xmx` in ENTRYPOINT can't be overridden by env vars.
- `results/` holds the committed deliverables. Regenerate it after any change that affects the output. The awk cross-check (per-campaign sums compared with both top-10 files) has matched exactly.
- `PROMPTS.md` holds the user's AI prompts **raw and unedited**. Never clean up, rephrase or reformat it; only append verbatim text when the user asks.
- `ad_data.csv` is git-ignored (1 GB) and must not be committed.
