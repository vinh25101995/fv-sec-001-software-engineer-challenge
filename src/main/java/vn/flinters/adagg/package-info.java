/**
 * Ad Performance Aggregator.
 *
 * <p>Access rule: a type is {@code public} only if a caller outside this package needs it to go from
 * an input file to the reports. That is {@link vn.flinters.adagg.AdAggregator} (aggregate),
 * {@link vn.flinters.adagg.AggregationResult} and {@link vn.flinters.adagg.CampaignTotals} (results),
 * {@link vn.flinters.adagg.Rankings} (top-k selection), {@link vn.flinters.adagg.CsvReportWriter}
 * (output) and {@link vn.flinters.adagg.MalformedRowException} (the data error callers must handle),
 * plus the {@link vn.flinters.adagg.Main} entry point. Everything else (parsing, chunking, hash
 * tables, the CLI options and report list, the heap helper) is package-private, so it can change
 * without affecting callers. Package-private members of public types exist for tests.
 */
package vn.flinters.adagg;
