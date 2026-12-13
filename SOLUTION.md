# Solution

This document describes how the aggregator works, why it is built that way, and every assumption it makes about its input and output. The [README](README.md) covers how to build and run it, and the measured results.

## 1. Overview

The program reads `ad_data.csv` once and totals `impressions`, `clicks`, `spend` and `conversions` per `campaign_id`. It then writes the 10 campaigns with the highest CTR (`top10_ctr.csv`) and the 10 with the lowest CPA (`top10_cpa.csv`).

```
ad_data.csv
   │   check the header, split the rest into one newline-aligned byte range per thread
   ▼
worker 1 … worker N            each parses its range straight from bytes
   │                           into a small private table of campaign totals
   ▼
shared campaign table          64 independently locked parts; each campaign held once
   │
   ▼
top 10 by CTR, top 10 by CPA   bounded heaps, exact ratio comparison
   │
   ▼
top10_ctr.csv, top10_cpa.csv   written to temporary files, then renamed into place
```

Three goals shaped the design:
- **Correct results:** integer arithmetic only, exact ranking, and no guessing on bad input.
- **Speed:** parse in parallel, straight from bytes, without creating objects per row.
- **Little memory:** memory depends on the number of campaigns, never on the number of rows.

## 2. Components

All code is in the package `vn.flinters.adagg`. A type is `public` only if a caller outside the package needs it; the rule is written in `package-info.java`.

| Class | Role |
|---|---|
| `Main`, `CliOptions` | Command-line entry point, argument parsing, exit codes |
| `Column` | The input columns: the expected header and every field position |
| `OutputReport` | The reports: file name, selection, top-N |
| `AdAggregator` | Header check, gzip and standard-input detection, splitting, thread pool, first-error reporting |
| `ChunkSplitter` | Newline-aligned byte ranges |
| `ChunkAggregator` | Buffered read loop over one range or stream |
| `RowParser` | Single-pass byte-level row parser and validator |
| `CampaignTable`, `CampaignStats` | Allocation-free hash table of running totals |
| `SharedCampaignTable` | The one merged table, lock-striped |
| `CampaignTotals`, `AggregationResult` | Final totals per campaign |
| `TopK`, `Rankings` | Bounded-heap top-k; CTR and CPA order |
| `CsvReportWriter` | Formatting and atomic writing of the reports |

The input layout and the list of reports are each defined once, in `Column` and `OutputReport`, so reordering columns or adding a report is a change in one place.

## 3. How it works

### 3.1 Reading in parallel

- After the header is checked, the data section is split into one byte range per thread. Each boundary is moved forward to just after a `\n`, so every range holds whole lines.
- Each worker opens its own `FileChannel` and reads its range into one reusable 128 KiB buffer. Separate channels matter for cancellation: interrupting a thread that is reading a channel closes that channel, so with one shared channel, cancelling one worker would break the others.
- A 1 MiB buffer was measured to be no faster, and it costs memory in two ways. A 1 MiB array is a G1 "humongous" object that takes two whole heap regions, so 12 threads could not run in a 16 MB heap. And `FileChannel.read` into a heap buffer copies through a temporary direct buffer of the same size.
- The thread count defaults to the number of processors, capped at 64, which keeps the buffers within the recommended 16 MB heap.
- A gzip file or standard input cannot be split, so one thread reads it to the end. It goes through the same `ChunkAggregator` and `RowParser`, so the same rules apply.

### 3.2 Parsing

`RowParser` is the hot path. It works on the buffer's bytes and creates no `String` or other object per row.
- **One pass per line, one loop per field.** Newline and comma positions are found together. Each number is validated and added up in the same loop. The date is checked with straight-line code, and the campaign id's hash is computed while the id is validated.
- **The per-byte work runs in a method called once per row.** An earlier version scanned the bytes inside the read loop, which runs once per thread for the whole range. The JIT compiler could only optimize that loop through on-stack replacement, and it deoptimized it in the middle of the run, so a cold run was twice as slow as a warm one. Moving the scan into `parseRow` halved the time per row, from about 190 ns to about 90 ns.
- **Strict UTF-8 validation runs only the first time a campaign id is seen.** Running it on every row allocated about 184 bytes per row for non-ASCII ids.
- False sharing between workers and load imbalance between ranges were measured, and neither made a difference.

### 3.3 Aggregating

- Each worker adds its rows into a private open-addressing table keyed by the id's bytes, which holds `long` totals. An id is copied only the first time the worker sees it.
- When the private table reaches 4,096 campaigns, and at the end of the range, the worker drains it into the shared table. The shared table is split into 64 parts by hash, each with its own lock, so workers rarely wait for each other. Campaigns new to the shared table are moved, not copied.
- With the real data (50 campaigns), each worker drains once, at the end, so reading rows takes no lock at all.
- Totals are added with `Math.addExact`. Integer addition is exact and its order does not matter, so the result is the same for any thread count, buffer size and input source. The tests check this.
- Each campaign is held once, at about 190 bytes; [section 5](#5-memory-and-speed) shows a run with a million campaigns.

### 3.4 Ranking

- `TopK` keeps the k best candidates in a `PriorityQueue` with the worst one at the root, and a candidate replaces the root only if it ranks better. That is O(n log k) time and O(k) memory, and no list of all campaigns is ever sorted. It reads the shared table lazily, one campaign at a time.
- Ratios are compared exactly: `a/b` against `c/d` is decided by comparing `a·d` with `c·b` as `BigInteger`s, so no division or rounding takes part in ranking. Equal ratios are ordered by `campaign_id` ascending, so the output is deterministic.
- This precision matters for this data:
  - 46 of the 50 campaigns, including the whole CTR top 10, have a CTR that rounds to `0.0275`; the other four round to `0.0274`.
  - Printed CPAs tie too. In `top10_cpa.csv`, `19.30` and `19.32` each appear twice and `19.33` four times.
  - Places 10 and 11 are decided beyond the second decimal: CMP024 (19.331697) is in, and CMP023 (19.332980) is out. Ranking by the printed CPA and then by `campaign_id` would put CMP023 in and drop CMP047 (19.326939).
  - On this data, `double` arithmetic happens to give the same order as the exact comparison.

### 3.5 Writing the reports

- The reports are written only after the whole input has been aggregated successfully.
- Both reports are written to temporary files in the output directory. Each is renamed into place (an atomic rename) only after both writes succeed. If a write fails, the old files stay untouched and the temporary files are removed.
- The temporary files are created with `Files.createFile` under a random name. `Files.createTempFile` would make them owner-only (`0600`) on macOS and Linux, and the rename would keep that.

### 3.6 Errors

- **Malformed input fails fast.** Skipping a bad row would silently change totals and rankings, which gives a wrong answer that looks right. Any row that breaks the rules in [section 6](#6-input-assumptions) stops the program with exit code `3`, and nothing is written. The message gives:
  - the row's **byte offset**. Line numbers are not known, because ranges are parsed in parallel; `tail -c +<offset+1> file | head -n 1` prints the row;
  - the **reason**;
  - the **row text**, cut at 200 characters.
- **The reported row is always the first malformed row in the file**, whatever the thread count or timing. A worker's failure is reported only after every earlier range has finished cleanly, and the later ranges are cancelled at once.
- **Overflow:** a total that does not fit in a `long` is an error. All values are non-negative, so whether a total overflows does not depend on the merge order. If it appears only when the private tables are merged, no single row causes it, so the message has no offset. It is reported after every range has been parsed, so a malformed row anywhere in the file takes precedence.
- **Unexpected failures**, such as a bug or `OutOfMemoryError`, give exit code `4` with the stack trace on stderr, never exit code `1`, which means bad arguments. The README lists every exit code.

## 4. Exact numbers

- `spend` is parsed from its text straight into a `long` count of **micro-USD** (USD × 1,000,000). No `float` or `double` is used anywhere.
- **Why 6 decimals:** the data has at most 2. Using 6 means fractional-cent prices, such as costs derived from CPM, would also be summed exactly, without changing the code.
- **Headroom:** the largest per-campaign spend in the data is about 4 × 10⁸ USD, or about 4 × 10¹⁴ micro-USD. That is far below the `long` limit of about 9.2 × 10¹⁸. Because the integer part of a value is limited to 12 digits, no single value can overflow.
- `BigDecimal` is used only to format the output. CTR and CPA are computed from the exact totals and rounded once.

## 5. Memory and speed

These measurements come from the development machine (AMD Ryzen 5 PRO 4650G, 6 cores and 12 threads, Windows 10, Corretto 21.0.5). They explain the choices above and will differ on other machines. Current results are in the README and in `benchmarks/benchmark.log`.

**Where the memory goes.** With the recommended options, the OS peak working set is about 52 MB, measured with Native Memory Tracking and compared with a JVM that does nothing:

| Part | Approx. size |
|---|---|
| Bare JVM (prints a line and exits) | ~32 MB |
| JIT compiler (C2) arenas while compiling the parser (temporary) | ~14 MB peak |
| Java heap: capped at 16 MB, about 5 MB used | ≤ 16 MB |
| Read buffers: 128 KiB per thread, plus as much again for NIO's temporary direct buffer | ~3 MB with 12 threads |
| Serial GC bookkeeping | ~0.1 MB |
| Campaign data: 50 campaigns | < 0.1 MB |

**JVM options.** The README recommends `-Xmx16m -XX:+UseSerialGC`, and the Dockerfile sets them through `JDK_JAVA_OPTIONS`. They are not hard-coded, so they can be changed without rebuilding.
- The live heap is only a few MB.
- G1, the default collector, keeps about 50 MB of native bookkeeping even for a 16 MB heap. Serial GC needs about 0.1 MB, and it is no slower for a single-pass job that allocates almost nothing.
- Committed memory is about 60 MB with both options, about 112 MB with `-Xmx16m` alone and about 352 MB with JVM defaults, all at the same speed.

**How the numbers got there:**

| Change | Peak working set | 12 threads | 1 thread |
|---|---|---|---|
| First version (1 MiB buffer, G1) | 83–91 MB | ~1.2 s | ~5.6 s |
| Read buffer 1 MiB → 128 KiB ([3.1](#31-reading-in-parallel)) | 61–71 MB | ~1.1 s | ~5.1 s |
| Parser restructured ([3.2](#32-parsing)), Serial GC | 51–53 MB | 0.65–0.70 s | 2.4 s |

The parser change also halved the JIT compiler's peak memory, from about 28 MB to about 14 MB, because it no longer compiles one huge on-stack-replacement unit.

**Many campaigns.** A synthetic file with 5 M rows and 993,317 campaigns:

| Version | Smallest heap that works | Peak heap | Time (12 threads) |
|---|---|---|---|
| Before: a full table per worker, copied into a map and then a sorted list | `-Xmx1g` (`OutOfMemoryError` at 256 MB) | 957 MB | 7.1 s |
| Now: small private tables drained into one shared table, ranked lazily | `-Xmx128m` (slow; 2.1 s at `-Xmx256m`) | 192 MB | 2.1–2.2 s |

## 6. Input assumptions

The program enforces these rules: input that breaks one is rejected ([3.6](#36-errors)), never guessed at.

| Topic | Assumption |
|-------|------------|
| Encoding | UTF-8 (the supplied data is ASCII). An optional UTF-8 BOM before the header is accepted. |
| Header | Exactly `campaign_id,date,impressions,clicks,spend,conversions`, case-sensitive, at most 4 KiB. A missing, empty or different header is an error. |
| Line endings | `\n` or `\r\n`, mixed freely. The last line may lack a trailing newline. Empty lines are ignored. |
| Fields | Exactly 6, separated by `,`. **CSV quoting is not supported:** no field may contain `"` or `,`. There is no padding: `" 12"` is not a number. |
| `campaign_id` | Non-empty, valid UTF-8; non-ASCII ids such as `CMPé01` are allowed. No whitespace, control characters (including DEL) or quotes. It may not start with `=`, `+`, `-` or `@`, so a spreadsheet opening the output can't run it as a formula (CSV formula injection). Ids are compared byte for byte and are case-sensitive (`cmp001` ≠ `CMP001`). Invalid UTF-8 is rejected because every invalid sequence decodes to the same U+FFFD character, which would merge unrelated campaigns. |
| `date` | `YYYY-MM-DD`, and a real calendar date, leap years included. Dates are validated but play no part in the aggregation. |
| `impressions`, `clicks`, `conversions` | Non-negative integers of at most 18 digits: digits only, with no sign, decimal point or exponent. |
| `spend` | A non-negative decimal: up to 12 digits, then optionally `.` and **1 to 6** fraction digits (`12`, `12.3`, `0.000001`). `.5`, `5.`, `-1`, `1e3` and more than 6 decimals are rejected. |
| Consistency between fields | Not checked. For example, `clicks > impressions` is accepted, because the challenge does not define it as invalid. |
| Totals | Every per-campaign total must fit in a signed 64-bit integer. |
| Line length | A data line must fit in the 128 KiB read buffer. Real rows are about 40 bytes. |
| Source | A plain file is read in parallel. A **gzip** file, recognized by its first two bytes (`1F 8B`) whatever its name, and **standard input** (`--input -`) are read by one thread. For them, byte offsets in error messages count decompressed bytes. |

## 7. Output assumptions

| Topic | Decision |
|-------|----------|
| Files | `top10_ctr.csv` and `top10_cpa.csv` in the `--output` directory, which is created if missing. Existing files are replaced ([3.5](#35-writing-the-reports)). On macOS and Linux they get the default permissions for new files: `0666` minus the umask, usually `0644`. |
| Columns | `campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA`, the order from the challenge. |
| Formatting | `total_spend` and `CPA` with 2 decimals and `CTR` with 4, as in the challenge examples, rounded **HALF_UP** once from the exact value. Integer totals are printed in full, without thousands separators. UTF-8, `\n` line endings, and no quoting: ids cannot contain commas or quotes, so it is never needed. |
| CTR | `total_clicks / total_impressions`. A campaign with 0 impressions has no CTR and is left out of the CTR ranking. |
| CPA | `total_spend / total_conversions`. With 0 conversions, CPA is null, written as an **empty cell**, and the campaign is left out of the CPA ranking, as the challenge requires. A campaign with spend 0 and at least one conversion has a CPA of `0.00`, the lowest possible. |
| CPA and the printed spend | CPA is computed from the exact spend, not from the rounded `total_spend`, so each value is rounded only once. With more than 2 decimals of input, recomputing CPA from the printed columns could differ by 0.01: a spend of 0.025 over 2 conversions prints `total_spend` as `0.03` and CPA as `0.01` (exactly 0.0125). The supplied data has at most 2 decimals, so its printed spend is exact. |
| Ties | Equal exact ratios are ordered by `campaign_id` ascending. |
| Row count | Up to 10, and fewer if fewer campaigns qualify. A header-only input gives header-only files. |
| Where assumptions are documented | The challenge says "documented in the output file". That is read as this document, because comment lines inside the CSVs would make them invalid CSV. |

## 8. Limits and trade-offs

- **Fixed grouping key and metrics.** The key is `campaign_id`, and the totals are the four `long` fields of `CampaignStats`. Grouping by another key, such as campaign and date, or adding a metric needs code in `RowParser` and `CampaignStats`. Making them configurable would add indirection to the per-row path for needs the challenge does not have.
- **Only plain files are read in parallel.** A gzip file or standard input is read by one thread, which is several times slower on the 1 GB file (see the README).
- **The two renames are not one atomic step.** If the first rename succeeds and the second fails, for example because another program has the target open, the two files come from different runs. The program reports this as an I/O error (exit code `2`).
- **No CSV quoting**, and a line must fit in 128 KiB ([section 6](#6-input-assumptions)). Neither occurs in the challenge data.
