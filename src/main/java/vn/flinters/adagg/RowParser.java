package vn.flinters.adagg;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Parses, validates and accumulates CSV data rows straight from a byte buffer. One instance per
 * worker thread, created by that thread.
 *
 * <p>Rows are pre-aggregated in a small private table. When it holds {@code localCampaignLimit}
 * campaigns, and at the end of the input, it is drained into the {@link SharedCampaignTable}, so
 * per-thread memory stays bounded however many campaigns the file has.
 *
 * <p>Performance notes (measured, see SOLUTION.md; {@code PerformanceTest} guards them):
 * <ul>
 *   <li>The per-byte scan runs inside {@link #parseRow}, which is called once per row, so the JIT
 *       compiles it within milliseconds. A per-byte loop in the long-running chunk loop instead
 *       relies on on-stack replacement and roughly doubled the cold-run time.</li>
 *   <li>Each line is scanned once for both '\n' and ','; each numeric field is validated and
 *       accumulated in the same loop; the date is checked with straight-line code; the id hash is
 *       computed while the id is validated.</li>
 *   <li>Strict UTF-8 validation of an id runs only when that campaign enters the local table.</li>
 * </ul>
 */
final class RowParser {

    /** Returned by {@link #parseRow} when the buffer does not hold the row's line terminator yet. */
    static final int INCOMPLETE = -1;

    private static final Column[] COLUMNS = Column.values();
    private static final int LAST = Column.COUNT - 1;
    private static final int ID = Column.CAMPAIGN_ID.ordinal();
    private static final int DATE = Column.DATE.ordinal();
    private static final int IMPRESSIONS = Column.IMPRESSIONS.ordinal();
    private static final int CLICKS = Column.CLICKS.ordinal();
    private static final int SPEND = Column.SPEND.ordinal();
    private static final int CONVERSIONS = Column.CONVERSIONS.ordinal();

    private static final int MAX_COUNT_DIGITS = 18;
    private static final int MAX_SPEND_INTEGER_DIGITS = 12;
    private static final long MICROS_PER_UNIT = 1_000_000L;
    /** Multiplier that scales a fraction with n digits (the index) to micro-units. */
    private static final long[] FRACTION_TO_MICROS = {1_000_000L, 100_000L, 10_000L, 1_000L, 100L, 10L, 1L};

    private final SharedCampaignTable target;
    private final int localCampaignLimit;
    private final CampaignTable local = new CampaignTable();
    private final int[] commas = new int[Column.COUNT - 1];
    private long rowCount;

    // The row being parsed, kept in fields so that helpers and error messages need no extra parameters.
    private byte[] bytes;
    private int lineStart;
    private int lineEnd;
    private long lineOffset;

    /**
     * @param target             table that receives the totals
     * @param localCampaignLimit campaigns held locally before they are drained into {@code target}
     */
    RowParser(SharedCampaignTable target, int localCampaignLimit) {
        if (localCampaignLimit < 1) {
            throw new IllegalArgumentException("localCampaignLimit must be >= 1, was " + localCampaignLimit);
        }
        this.target = target;
        this.localCampaignLimit = localCampaignLimit;
    }

    /**
     * Parses the row that starts at {@code start}.
     *
     * @param offset     absolute input offset of {@code bytes[start]}, for error messages
     * @param endOfInput whether {@code limit} is the end of the input, so a row may end there without '\n'
     * @return the index just after the row's '\n' (or {@code limit} for a final row without one), or
     *         {@link #INCOMPLETE} if the row's '\n' is not in the buffer yet; errors that need the
     *         whole line are deferred until it is available
     */
    int parseRow(byte[] bytes, int start, int limit, long offset, boolean endOfInput) {
        int commaCount = 0;
        int i = start;
        for (; i < limit; i++) {
            byte b = bytes[i];
            if (b == '\n') {
                break;
            }
            if (b == ',') {
                if (commaCount == commas.length) {
                    int newline = indexOfNewline(bytes, i, limit);
                    if (newline < 0 && !endOfInput) {
                        return INCOMPLETE;
                    }
                    beginLine(bytes, start, newline < 0 ? limit : newline, offset);
                    throw malformed("expected " + Column.COUNT + " fields but found more");
                }
                commas[commaCount++] = i;
            }
        }
        if (i == limit && !endOfInput) {
            return INCOMPLETE;
        }
        beginLine(bytes, start, i, offset);
        parseFields(commaCount);
        return i == limit ? limit : i + 1;
    }

    /** Drains the campaigns still held locally into the shared table. Call once, at the end of the input. */
    void finish() {
        target.drain(local);
    }

    long rowCount() {
        return rowCount;
    }

    private void beginLine(byte[] bytes, int start, int end, long offset) {
        this.bytes = bytes;
        this.lineStart = start;
        this.lineEnd = end > start && bytes[end - 1] == '\r' ? end - 1 : end;
        this.lineOffset = offset;
    }

    private void parseFields(int commaCount) {
        if (lineStart == lineEnd) {
            return;
        }
        if (commaCount != commas.length) {
            throw malformed("expected " + Column.COUNT + " fields but found " + (commaCount + 1));
        }
        CampaignStats stats = lookupCampaign();
        validateDate();
        long impressions = parseCount(IMPRESSIONS);
        long clicks = parseCount(CLICKS);
        long spendMicros = parseSpendMicros();
        long conversions = parseCount(CONVERSIONS);
        try {
            stats.add(impressions, clicks, spendMicros, conversions);
        } catch (ArithmeticException e) {
            throw malformed("campaign totals overflow a 64-bit integer");
        }
        rowCount++;
    }

    private int fieldStart(int column) {
        return column == 0 ? lineStart : commas[column - 1] + 1;
    }

    private int fieldEnd(int column) {
        return column == LAST ? lineEnd : commas[column];
    }

    /** Validates the campaign id, hashing it in the same pass, and returns its local accumulator. */
    private CampaignStats lookupCampaign() {
        int from = fieldStart(ID);
        int to = fieldEnd(ID);
        if (from == to) {
            throw malformed("campaign_id is empty");
        }
        byte first = bytes[from];
        if (first == '=' || first == '+' || first == '-' || first == '@') {
            throw malformed("campaign_id must not start with =, +, - or @ (spreadsheet formula injection)");
        }
        int hash = 1;
        for (int i = from; i < to; i++) {
            int unsigned = bytes[i] & 0xFF;
            if (unsigned <= ' ' || unsigned == 0x7F || unsigned == '"') {
                throw malformed("campaign_id contains whitespace, quotes or control characters");
            }
            hash = 31 * hash + unsigned;
        }
        CampaignStats stats = local.get(bytes, from, to, hash);
        if (stats != null) {
            return stats;
        }
        if (!isValidUtf8(bytes, from, to)) {
            throw malformed("campaign_id is not valid UTF-8");
        }
        if (local.size() >= localCampaignLimit) {
            target.drain(local);
        }
        return local.insert(bytes, from, to, hash);
    }

    private void validateDate() {
        int from = fieldStart(DATE);
        if (fieldEnd(DATE) - from != 10 || bytes[from + 4] != '-' || bytes[from + 7] != '-'
                || !isDigit(bytes[from]) || !isDigit(bytes[from + 1]) || !isDigit(bytes[from + 2])
                || !isDigit(bytes[from + 3]) || !isDigit(bytes[from + 5]) || !isDigit(bytes[from + 6])
                || !isDigit(bytes[from + 8]) || !isDigit(bytes[from + 9])) {
            throw malformed("date must be in YYYY-MM-DD format");
        }
        int month = (bytes[from + 5] - '0') * 10 + (bytes[from + 6] - '0');
        int day = (bytes[from + 8] - '0') * 10 + (bytes[from + 9] - '0');
        if (month < 1 || month > 12 || day < 1 || (day > 28 && day > daysInMonth(from, month))) {
            throw malformed("date is not a valid calendar date");
        }
    }

    private int daysInMonth(int dateStart, int month) {
        if (month == 2) {
            int year = (bytes[dateStart] - '0') * 1000 + (bytes[dateStart + 1] - '0') * 100
                    + (bytes[dateStart + 2] - '0') * 10 + (bytes[dateStart + 3] - '0');
            return (year % 4 == 0 && year % 100 != 0) || year % 400 == 0 ? 29 : 28;
        }
        return month == 4 || month == 6 || month == 9 || month == 11 ? 30 : 31;
    }

    private long parseCount(int column) {
        int from = fieldStart(column);
        int to = fieldEnd(column);
        if (from == to) {
            throw malformed(COLUMNS[column].header() + " is empty");
        }
        if (to - from > MAX_COUNT_DIGITS) {
            throw invalidCount(column);
        }
        long value = 0;
        for (int i = from; i < to; i++) {
            int digit = bytes[i] - '0';
            if (digit < 0 || digit > 9) {
                throw invalidCount(column);
            }
            value = value * 10 + digit;
        }
        return value;
    }

    private long parseSpendMicros() {
        int from = fieldStart(SPEND);
        int to = fieldEnd(SPEND);
        if (from == to) {
            throw malformed(COLUMNS[SPEND].header() + " is empty");
        }
        long integerPart = 0;
        int i = from;
        for (; i < to && isDigit(bytes[i]); i++) {
            integerPart = integerPart * 10 + (bytes[i] - '0');
        }
        int integerDigits = i - from;
        boolean valid = integerDigits >= 1 && integerDigits <= MAX_SPEND_INTEGER_DIGITS && (i == to || bytes[i] == '.');
        long fractionPart = 0;
        int fractionDigits = 0;
        if (valid && i < to) {
            int fractionStart = i + 1;
            for (i = fractionStart; i < to && isDigit(bytes[i]); i++) {
                fractionPart = fractionPart * 10 + (bytes[i] - '0');
            }
            fractionDigits = to - fractionStart;
            valid = i == to && fractionDigits >= 1 && fractionDigits <= CampaignTotals.SPEND_SCALE;
        }
        if (!valid) {
            throw malformed(COLUMNS[SPEND].header() + " must be a non-negative decimal with at most "
                    + CampaignTotals.SPEND_SCALE + " decimal places");
        }
        return integerPart * MICROS_PER_UNIT + fractionPart * FRACTION_TO_MICROS[fractionDigits];
    }

    private static boolean isDigit(byte b) {
        return b >= '0' && b <= '9';
    }

    private static int indexOfNewline(byte[] bytes, int from, int limit) {
        for (int i = from; i < limit; i++) {
            if (bytes[i] == '\n') {
                return i;
            }
        }
        return -1;
    }

    private static boolean isValidUtf8(byte[] bytes, int from, int to) {
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes, from, to - from));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private MalformedRowException invalidCount(int column) {
        return malformed(COLUMNS[column].header() + " must be a non-negative integer of at most " + MAX_COUNT_DIGITS + " digits");
    }

    /** An error for the current row, with its offset and text. */
    private MalformedRowException malformed(String reason) {
        return malformed(bytes, lineStart, lineEnd, lineOffset, reason);
    }

    static MalformedRowException malformed(byte[] bytes, int start, int end, long offset, String reason) {
        return new MalformedRowException(offset, reason, new String(bytes, start, end - start, StandardCharsets.UTF_8));
    }
}
