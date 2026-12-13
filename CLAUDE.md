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
mvn test -Dtest=PerformanceTest -Dperf=true    # opt-in single-thread throughput check; run it after touching RowParser or ChunkAggregator
"$JAVA_HOME/bin/java" -Xmx16m -XX:+UseSerialGC -jar target/ad-aggregator.jar --input ad_data.csv --output results/ [--threads N]   # --input also takes a .gz file or - (stdin)
powershell -ExecutionPolicy Bypass -File benchmarks/run-benchmark.ps1 -Java "$JAVA_HOME/bin/java.exe" > benchmarks/benchmark.log
```

## Architecture (package `vn.flinters.adagg`)

The pipeline is: `Main` → `AdAggregator.aggregate` → `OutputReport` (`Rankings`) → `CsvReportWriter`.

- `Column` is the one definition of the input layout: the expected header, field positions and field names in error messages all come from it. `OutputReport` is the one list of reports (file name, selection, top-N).
- `AdAggregator` validates the header, then uses `ChunkSplitter` to cut the data section into newline-aligned byte ranges, one per thread. Each worker opens its **own** `FileChannel` (interrupting a thread closes the channel it reads, so a shared channel would break other workers on cancel). `collect` reports the first failure **in file order**: it waits for earlier chunks and cancels later ones. Gzip files (magic bytes) and `aggregate(InputStream)` take the sequential path: one `ChunkAggregator` over a `ReadableByteChannel` with `TO_END`.
- `ChunkAggregator` is only the read loop. It reads into one reusable buffer, hands each line to `RowParser.parseRow` (with `endOfInput` for the last buffer), and carries lines that span buffer refills to the front of the buffer.
- `RowParser` is the hot path. It is created inside `call()` by the worker thread and parses straight from bytes, with no per-row allocation. The current line lives in fields (`bytes`, `lineStart`, `lineEnd`, `lineOffset`), so helpers take no position arguments. It accumulates into a private `CampaignTable` (open addressing, keyed by byte slices with caller-supplied hashes, holding `CampaignStats`: mutable `long` totals with `Math.addExact`), capped at `localCampaignLimit` campaigns.
- When the private table is full, and in `finish()`, it is drained into `SharedCampaignTable`: 64 hash stripes, each a `CampaignTable` under its own lock. New entries move without copying. A merge overflow only sets a flag, and `AdAggregator` throws `ArithmeticException` after all chunks, so a malformed row anywhere takes precedence. `AggregationResult.campaigns()` iterates the shared table lazily, unsorted.
- Money is held as **`long` micro-USD (6 decimals)**, never as floating point. `CampaignTotals` is the immutable result. `ctr()` and `cpa()` return `Optional<BigDecimal>` and are used only for output formatting.
- `Rankings` uses `TopK`, a bounded `PriorityQueue` with the worst element at the root. Its comparators compare exact ratios by `BigInteger` cross-multiplication and break ties by `campaign_id`. In the real data every CTR rounds to 0.0275, so never rank on rounded values.

## Rules that are easy to break

- Malformed input **fails fast**. `MalformedRowException` (with byte offset, reason and row) gives exit code 3 and no output files. The user chose this deliberately: do not change it to skipping rows.
- Results are only written after aggregation fully succeeds, through `CsvReportWriter.writeAll` (temp files, then atomic renames). Do not write the reports directly to their targets.
- The aggregate result must be identical for any `--threads`, buffer size or local campaign limit, and for file, stream and gzip input. `AdAggregatorTest.resultIsIdenticalRegardlessOfThreadCountAndBufferSize` and `matchesAnIndependentReferenceOnRandomFiles` guard this.
- Memory must hold each campaign once. Do not reintroduce per-worker full tables, a `String`-keyed copy of the results, or a sort of all campaigns; ranking goes through `TopK` over `AggregationResult.campaigns()`.
- The reported malformed row must be the first in the file, whatever the timing (`AdAggregatorTest.reportsTheFirstMalformedRowInFileOrderWhateverTheThreadTiming`). Exit code 1 is only for arguments; unexpected `RuntimeException`/`Error` (including OOM) is exit code 4.
- Keep types package-private unless an outside caller needs them; the rule is in `package-info.java`.
- Keep `ChunkAggregator.DEFAULT_BUFFER_SIZE` (128 KiB) well below 512 KiB. A larger buffer becomes a G1 humongous object, breaks `-Xmx16m` with 12 threads, and doubles native memory through the NIO temporary direct buffer. 1 MiB was measured to be no faster.
- Keep the per-byte work inside `RowParser.parseRow`, which is called once per row. **Never put a per-byte loop in `ChunkAggregator.call()`.** That method runs once per thread, so the JIT can only optimize such a loop through on-stack replacement, and that measured as a ~2× slower cold run plus mid-run deoptimization. Keep each line to one pass and each field to one loop, and run strict UTF-8 validation only on a campaign's first insert. `RowParserTest.doesNotAllocatePerRowForKnownNonAsciiCampaigns` guards the per-row allocation.
- The JVM options (`-Xmx16m -XX:+UseSerialGC`) live in the README and in the Dockerfile's `ENV JDK_JAVA_OPTIONS`, never in code. A command-line `-Xmx` in ENTRYPOINT can't be overridden by env vars.
- `results/` holds the committed deliverables. Regenerate it after any change that affects the output. The awk cross-check (per-campaign sums compared with both top-10 files) has matched exactly.
- `PROMPTS.md` holds the user's AI prompts **raw and unedited**. Never clean up, rephrase or reformat it; only append verbatim text when the user asks.
- `ad_data.csv` is git-ignored (1 GB) and must not be committed.
