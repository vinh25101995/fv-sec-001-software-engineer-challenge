# Solution notes: assumptions and design decisions

This document records every assumption the program makes about its input and output, plus the reasoning behind the non-obvious design choices. The program enforces these assumptions: input that breaks one is rejected with an error instead of being guessed at.

## 1. Input assumptions

| Topic | Assumption |
|-------|------------|
| Encoding | UTF-8 (in practice ASCII). An optional UTF-8 BOM before the header is accepted. |
| Header | The first line must be exactly `campaign_id,date,impressions,clicks,spend,conversions`, with that column order and spelling, and is case-sensitive. A missing, empty or different header is an error. |
| Line endings | `\n` or `\r\n`, mixed freely. The last line may lack a trailing newline. |
| Blank lines | Lines that are completely empty (after removing `\r`) are not data rows and are ignored. |
| Field separator | `,` only. **CSV quoting is not supported**: a row must have exactly 6 fields, and no field may contain `"` or `,`. |
| Whitespace | No padding. Fields are taken as-is, so `" 12"` is an invalid number and `"CMP 001"` an invalid id. |
| `campaign_id` | Non-empty, valid UTF-8; non-ASCII ids such as `CMPé01` are allowed. It may not contain whitespace, control characters (including DEL) or quotes. It may not start with `=`, `+`, `-` or `@`, so that a spreadsheet opening the output can't run it as a formula (CSV formula injection). Matching is byte-exact and case-sensitive (`cmp001` ≠ `CMP001`). Invalid UTF-8 is rejected because all invalid sequences decode to the same U+FFFD replacement character, which would merge unrelated campaigns. |
| `date` | `YYYY-MM-DD`, and must be a real calendar date, leap years included. Dates are validated but play no part in the aggregation. |
| `impressions`, `clicks`, `conversions` | Non-negative integers, digits only, at most 18 digits. No sign, decimal point or exponent. |
| `spend` | A non-negative decimal: digits, then optionally `.` and **1 to 6** fraction digits (`12`, `12.3`, `12.34`, `0.000001`). Forms such as `.5`, `5.`, `-1`, `1e3`, or more than 6 decimals are rejected. |
| Consistency between fields | Not enforced. For example, `clicks > impressions` is accepted, because the challenge does not define it as invalid. |
| Totals | Every per-campaign total must fit in a signed 64-bit integer. Overflow is an error. When the overflow appears only while the per-thread totals are merged into the shared table, no single row causes it, so that error message has no byte offset or row text. All values are non-negative, so totals only grow and whether they overflow does not depend on the merge order. Merge overflow is reported only after every chunk has been parsed: if the file also has a malformed row, the malformed row is what gets reported. |
| Line length | A data line must fit in the 128 KiB read buffer (real rows are about 40 bytes). The header must fit in 4 KiB. |
| Source | A plain file is split into byte ranges and read in parallel. A **gzip** file, recognized by its first two bytes (`1F 8B`) whatever its name, and **standard input** (`--input -`) can't be split, so one thread reads them sequentially and `--threads` has no effect. In a gzip file, byte offsets in error messages count decompressed bytes. |

### Malformed input fails fast
Any row that breaks the rules above stops the program with exit code `3`, and no output file is written. Skipping bad rows would silently change totals and rankings, so it could produce a wrong answer that looks right. The error message gives:
- the **byte offset** of the bad row. Line numbers are not available, because chunks are parsed in parallel; `tail -c +<offset+1> file | head -n 1` prints the row;
- the **reason**;
- the **row text**, cut at 200 characters.

When several rows are malformed, the one reported is always the **first in the file**, whatever the thread count or timing. A worker's failure is reported only after every earlier chunk has finished cleanly, and the chunks after it are cancelled at once, since none of them can hold an earlier error.

Exit codes: `0` success, `1` usage error or missing input file, `2` I/O error, `3` invalid input data, `4` internal failure. Code `4` covers a bug or a resource limit, such as `OutOfMemoryError`, so an unexpected failure is never reported as a usage error. The message and stack trace go to stderr, and nothing is written.

## 2. Precision: spend kept at 6 decimal places

`spend` is parsed directly from its text into a `long` count of **micro-USD** (USD × 1,000,000). No `float` or `double` is used anywhere.
- Summing 26.8 million floating-point values would build up rounding error. Integer addition is exact and associative, so totals don't depend on the order of rows or on how the file is split into chunks. The tests check this.
- The supplied data has at most 2 decimals. Using 6 means fractional-cent prices, such as CPM-derived costs, would also be summed exactly, without changing the code.
- Headroom: the largest per-campaign spend in the data is about 4 × 10⁸ USD, which is about 4 × 10¹⁴ micro-USD. That is far below the `long` limit of about 9.2 × 10¹⁸. The parser limits the integer part to 12 digits so a single value can't overflow, and totals use `Math.addExact`.

## 3. Output assumptions

| Topic | Decision |
|-------|----------|
| Files | `top10_ctr.csv` and `top10_cpa.csv` in the `--output` directory. The directory is created if missing, and existing files are replaced. Both reports are first written to temporary files in the output directory, and each is renamed into place (an atomic rename) only after **both** writes succeed. A failure while writing therefore leaves the old files untouched, and the temporary files are removed. One window remains: if the first rename succeeds and the second fails, for example because the target is locked by another program, the two files come from different runs. The program reports this as an I/O error (exit code 2). |
| Threads | `--threads` accepts 1 to 64 and defaults to min(CPU count, 64). Each thread holds a 128 KiB heap buffer plus an equally sized NIO direct buffer, so the cap keeps the program within the recommended `-Xmx16m` and turns absurd values into a usage error instead of an OutOfMemoryError. Gzip files and standard input always use one thread; the summary line prints the number actually used. |
| Columns | `campaign_id,total_impressions,total_clicks,total_spend,total_conversions,CTR,CPA`, the order from the challenge. |
| Formatting | `total_spend` with 2 decimals, `CTR` with 4 decimals, `CPA` with 2 decimals, as in the challenge examples. Rounding is **HALF_UP**, applied once to the exact value. Integer totals are printed in full, with no thousands separators. |
| CTR | `total_clicks / total_impressions`. Campaigns with 0 impressions have no CTR and are left out of the CTR ranking. |
| CPA | `total_spend / total_conversions`. When conversions are 0, CPA is `null`, written as an **empty cell**, and the campaign is left out of the CPA ranking, as the challenge requires. A campaign with spend 0 and at least one conversion has a CPA of `0.00`, so it ranks first in the lowest-CPA list. |
| CPA and the printed spend | CPA is computed from the exact spend, not from the rounded `total_spend`, so each value is rounded only once. If the input had more than 2 decimals, recomputing CPA from the printed columns could differ by 0.01. For example, a spend of 0.025 over 2 conversions prints `total_spend` as `0.03` and `CPA` as `0.01` (exactly 0.0125), not `0.02`. The supplied data has at most 2 decimals, so every printed `total_spend` there is exact. |
| Ranking precision | Rankings use the **exact** ratios, never the rounded values. In this dataset every CTR rounds to `0.0275`, so ranking by the printed value would be meaningless. Printed CPAs also tie: in `top10_cpa.csv`, `19.30` and `19.32` each appear twice and `19.33` four times. Places 10 and 11 are decided beyond the second decimal: CMP024 (19.331697) is in, while CMP023 (19.332980, also printed `19.33`) is out. Ranking by the printed CPA and then by `campaign_id` would put CMP023 in the top 10 and drop CMP047 (19.326939). Ranking with `double` arithmetic gives exactly the same order as the exact comparison on this data, for both CTR and CPA. |
| Ties | Equal exact ratios are ordered by `campaign_id` ascending, so the output is deterministic. |
| Row count | Up to 10 rows. Fewer if fewer campaigns qualify. A header-only input gives header-only files. |
| Format | UTF-8, `\n` line endings, unquoted fields: ids cannot contain commas or quotes, so quoting is never needed. |

The challenge says "documented in the output file". That is read as this document, not as comment lines inside the CSVs, because extra lines would make the result files invalid CSV.

## 4. Design rationale

Timings in this section were measured on the development machine (AMD Ryzen 5 PRO 4650G, 6 cores and 12 threads, Windows 10, Corretto 21.0.5) while each choice was being made. They record why a choice was made and will not match other machines. For current numbers, run `benchmarks/run-benchmark.ps1`; its log records the commit and date it measured. `PerformanceTest` (opt-in, see the README) fails when single-thread parsing becomes much slower.

- **Parallel chunks over one file**: the data section is split into one byte range per CPU, and each boundary is moved forward to just after a `\n`. Each worker opens its own `FileChannel` and reads its range into a single reusable 128 KiB buffer. Separate channels matter for cancellation: interrupting a thread that is reading a channel closes that channel, so with one shared channel, cancelling one worker would break all the others.
- **Sequential sources**: gzip files and standard input go through the same `ChunkAggregator` and `RowParser`, reading a `ReadableByteChannel` to its end instead of a byte range, so they share every validation rule.
- **Why 128 KiB and not larger**: profiling showed a 1 MiB buffer was no faster. A 1 MiB array also counts as a G1 "humongous" object, which takes up two whole heap regions, so 12 threads could not run in a 16 MB heap. On top of that, `FileChannel.read` into a heap buffer copies through a per-thread temporary direct buffer of the same size. Moving to 128 KiB cut the peak working set from 83–91 MB to 61–71 MB at the same speed.
- **Byte-level parsing**: fields are parsed straight from the buffer bytes. No `String` and no per-row objects are created; a campaign id is copied only the first time it is seen, through a small open-addressing table keyed by bytes.
- **Parser shaped for the JIT** (`RowParser`). Each choice was measured with JFR profiling, JIT and deoptimization logs, and prototypes compared on the full file:
  - **The per-byte scan runs in a method called once per row (`parseRow`), not in the chunk loop.** That loop runs once per thread for the whole chunk, so a per-byte scan inside it can only be optimized by on-stack replacement. Threads then spent the first ~300 ms in interpreted or tier-3 code, at about 13 MB/s per thread instead of about 145 MB/s. C2 also deoptimized that code mid-run (`unstable_if` at the buffer-end exit). A cold run took 1.13–1.20 s against 0.58 s warm. A per-row method is compiled by C2 within ~100 ms, and a deoptimization in it costs only one row.
  - **One pass per line, one loop per field.** Newline and comma positions are found together. Each number is validated and accumulated in the same loop. The date is checked with straight-line code, because C2 had refused to inline the small helper calls there. The id hash is computed while the id is validated, and the table stores it. The previous version touched each byte three or four times.
  - **Strict UTF-8 validation runs only when a campaign id is first seen.** Running it on every row allocated about 184 bytes per row for non-ASCII ids, through a new `CharsetDecoder` and its buffers. That made such data 23–50% slower and triggered constant GCs; `RowParserTest` now guards against this.
  - **Result:** about 190 ns per row became about 90 ns (single thread: ~5.1 s → 2.4 s). The 12-thread run went from about 1.1 s to 0.65–0.70 s. The C2 compiler's peak arena memory halved (~28 MB → ~14 MB), because it no longer compiles one huge on-stack-replacement unit.
  - **Ruled out:** false sharing between workers and load imbalance between chunks were both measured, and neither made a difference.
- **One copy of the campaigns in memory**: memory does not grow with the number of rows, only with the number of distinct campaigns, and it holds those once.
  - An earlier version gave each worker a full table of every campaign it saw, then copied the tables into a `HashMap<String, …>`, then into a list sorted by id. With a million campaigns that meant several copies: a synthetic file with 5 M rows and 993,317 campaigns needed `-Xmx1g` (957 MB peak heap, 7.1 s) and failed with `OutOfMemoryError` at `-Xmx256m`.
  - Now each worker pre-aggregates in a private table of at most 4,096 campaigns (`AdAggregator.DEFAULT_LOCAL_CAMPAIGN_LIMIT`). When it is full, and at the end of the chunk, the worker drains it into one shared table (`SharedCampaignTable`). Entries new to the shared table are moved, not copied: the key bytes and the accumulator change owner.
  - The shared table is split into 64 stripes by hash, each a `CampaignTable` with its own lock, so workers that drain at the same time rarely wait. With the real data (50 campaigns) each worker drains once, at the end, so the per-row path takes no lock.
  - Ranking iterates the shared table lazily, building one `CampaignTotals` at a time. Nothing is sorted: `TopK` keeps only the 10 best candidates.
  - The same synthetic file now runs in 2.1–2.2 s on 12 threads at `-Xmx256m`, with a 192 MB peak heap (about 190 bytes per campaign), and still completes at `-Xmx128m`, slowly, as the GC works hard.
- **Recommended JVM options `-Xmx16m -XX:+UseSerialGC`**: the README recommends them and the Dockerfile sets them through `JDK_JAVA_OPTIONS`. They are JVM options rather than hard-coded, so operators can change them.
  - The live heap is a few MB.
  - G1 keeps about 50 MB of native bookkeeping even for a 16 MB heap; Serial GC needs about 0.1 MB.
  - With both options, committed memory is about 60 MB, against about 112 MB with G1 and about 352 MB with JVM defaults, at equal or better speed. See `benchmarks/benchmark.log`.
- **Fail-fast in parallel, with a deterministic error**: a failed chunk cancels every later chunk at once, while the earlier chunks run to completion so that the reported row is the first malformed one in the file (see section 1). The pool is shut down either way.
- **One definition of the file layout**: the `Column` enum lists the input columns in order. The expected header and every field position in `RowParser` come from it, and the error messages use its names. The `OutputReport` enum is the one list of reports: file name, selection and size. Reordering columns, or adding a report, is a change in one place.
- **Deliberately not generalized**: the grouping key is `campaign_id` and the metrics are the four fixed `long` fields of `CampaignStats`. Grouping by another key, such as campaign and date, or adding a metric, still needs code in `RowParser` and `CampaignStats`. Making them configurable would add indirection to the per-row path for requirements the challenge does not have.
- **Access levels**: a type is `public` only if a caller outside the package needs it to go from a file to the reports (`AdAggregator`, `AggregationResult`, `CampaignTotals`, `Rankings`, `CsvReportWriter`, `MalformedRowException`), plus the `Main` entry point. Everything else is package-private. The rule is written in `package-info.java`.
- **Top-k with a bounded heap**: `TopK` wraps a `PriorityQueue` capped at k, with the *worst* retained element at the root. A candidate replaces the root only if it ranks better. That costs O(n log k) time and O(k) memory, instead of sorting all n campaigns.
- **Exact ratio comparison**: comparators compare `a/b` with `c/d` as `a·d` against `c·b` using `BigInteger`, so rankings involve no division or rounding. `BigDecimal` is used only to format the output values.
