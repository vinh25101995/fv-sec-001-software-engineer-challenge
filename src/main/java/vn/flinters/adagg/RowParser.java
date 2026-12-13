package vn.flinters.adagg;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Parses, validates and accumulates CSV data rows straight from a byte buffer. One instance per
 * worker thread, created by that thread.
 *
 * <p>Performance notes (measured, see SOLUTION.md):
 * <ul>
 *   <li>The per-byte scan runs inside {@link #parseRow}, which is called once per row, so the JIT
 *       compiles it within milliseconds. A per-byte loop in the long-running chunk loop instead
 *       relies on on-stack replacement and roughly doubled the cold-run time.</li>
 *   <li>Each line is scanned once for both '\n' and ','; each numeric field is validated and
 *       accumulated in the same loop; the date is checked with straight-line code; the id hash is
 *       computed while the id is validated.</li>
 *   <li>Strict UTF-8 validation of an id runs only when that campaign is first seen.</li>
 * </ul>
 */
final class RowParser {

    /** Returned by {@link #parseRow} when the buffer does not hold the row's line terminator yet. */
    static final int INCOMPLETE = -1;

    private static final int FIELD_COUNT = 6;
    private static final int MAX_COUNT_DIGITS = 18;
    private static final int MAX_SPEND_INTEGER_DIGITS = 12;
    private static final long MICROS_PER_UNIT = 1_000_000L;
    /** Multiplier that scales a fraction with n digits (the index) to micro-units. */
    private static final long[] FRACTION_TO_MICROS = {1_000_000L, 100_000L, 10_000L, 1_000L, 100L, 10L, 1L};

    private final CampaignTable table = new CampaignTable();
    private final int[] commas = new int[FIELD_COUNT - 1];
    private long rowCount;

    /**
     * Parses the row that starts at {@code start}.
     *
     * @param offset absolute file offset of {@code bytes[start]}, for error messages
     * @return the index just after the row's '\n', or {@link #INCOMPLETE} if there is no '\n' before
     *         {@code limit}; errors that need the whole line are deferred until it is available
     */
    int parseRow(byte[] bytes, int start, int limit, long offset) {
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
                    if (newline < 0) {
                        return INCOMPLETE;
                    }
                    throw tooManyFields(bytes, start, newline, offset);
                }
                commas[commaCount++] = i;
            }
        }
        if (i == limit) {
            return INCOMPLETE;
        }
        parseFields(bytes, start, i, commaCount, offset);
        return i + 1;
    }

    /** Parses a final row that has no trailing '\n' and ends at {@code end}. */
    void parseLastRow(byte[] bytes, int start, int end, long offset) {
        int commaCount = 0;
        for (int i = start; i < end; i++) {
            if (bytes[i] == ',') {
                if (commaCount == commas.length) {
                    throw tooManyFields(bytes, start, end, offset);
                }
                commas[commaCount++] = i;
            }
        }
        parseFields(bytes, start, end, commaCount, offset);
    }

    Map<String, CampaignStats> totals() {
        return table.toMap();
    }

    long rowCount() {
        return rowCount;
    }

    private void parseFields(byte[] bytes, int start, int end, int commaCount, long offset) {
        end = withoutCarriageReturn(bytes, start, end);
        if (start == end) {
            return;
        }
        if (commaCount != commas.length) {
            throw malformed(bytes, start, end, offset,
                    "expected " + FIELD_COUNT + " fields but found " + (commaCount + 1));
        }
        int idEnd = commas[0];
        CampaignStats stats = lookupCampaign(bytes, start, idEnd, end, offset);
        validateDate(bytes, idEnd + 1, commas[1], start, end, offset);
        long impressions = parseCount(bytes, commas[1] + 1, commas[2], "impressions", start, end, offset);
        long clicks = parseCount(bytes, commas[2] + 1, commas[3], "clicks", start, end, offset);
        long spendMicros = parseSpendMicros(bytes, commas[3] + 1, commas[4], start, end, offset);
        long conversions = parseCount(bytes, commas[4] + 1, end, "conversions", start, end, offset);
        try {
            stats.add(impressions, clicks, spendMicros, conversions);
        } catch (ArithmeticException e) {
            throw malformed(bytes, start, end, offset, "campaign totals overflow a 64-bit integer");
        }
        rowCount++;
    }

    /** Validates the campaign id, hashing it in the same pass, and returns its accumulator. */
    private CampaignStats lookupCampaign(byte[] bytes, int from, int to, int lineEnd, long offset) {
        if (from == to) {
            throw malformed(bytes, from, lineEnd, offset, "campaign_id is empty");
        }
        byte first = bytes[from];
        if (first == '=' || first == '+' || first == '-' || first == '@') {
            throw malformed(bytes, from, lineEnd, offset,
                    "campaign_id must not start with =, +, - or @ (spreadsheet formula injection)");
        }
        int hash = 1;
        for (int i = from; i < to; i++) {
            int unsigned = bytes[i] & 0xFF;
            if (unsigned <= ' ' || unsigned == 0x7F || unsigned == '"') {
                throw malformed(bytes, from, lineEnd, offset, "campaign_id contains whitespace, quotes or control characters");
            }
            hash = 31 * hash + unsigned;
        }
        CampaignStats stats = table.get(bytes, from, to, hash);
        if (stats != null) {
            return stats;
        }
        if (!isValidUtf8(bytes, from, to)) {
            throw malformed(bytes, from, lineEnd, offset, "campaign_id is not valid UTF-8");
        }
        return table.insert(bytes, from, to, hash);
    }

    private static void validateDate(byte[] bytes, int from, int to, int lineStart, int lineEnd, long offset) {
        if (to - from != 10 || bytes[from + 4] != '-' || bytes[from + 7] != '-'
                || !isDigit(bytes[from]) || !isDigit(bytes[from + 1]) || !isDigit(bytes[from + 2])
                || !isDigit(bytes[from + 3]) || !isDigit(bytes[from + 5]) || !isDigit(bytes[from + 6])
                || !isDigit(bytes[from + 8]) || !isDigit(bytes[from + 9])) {
            throw malformed(bytes, lineStart, lineEnd, offset, "date must be in YYYY-MM-DD format");
        }
        int month = (bytes[from + 5] - '0') * 10 + (bytes[from + 6] - '0');
        int day = (bytes[from + 8] - '0') * 10 + (bytes[from + 9] - '0');
        if (month < 1 || month > 12 || day < 1 || (day > 28 && day > daysInMonth(bytes, from, month))) {
            throw malformed(bytes, lineStart, lineEnd, offset, "date is not a valid calendar date");
        }
    }

    private static int daysInMonth(byte[] bytes, int dateStart, int month) {
        if (month == 2) {
            int year = (bytes[dateStart] - '0') * 1000 + (bytes[dateStart + 1] - '0') * 100
                    + (bytes[dateStart + 2] - '0') * 10 + (bytes[dateStart + 3] - '0');
            return (year % 4 == 0 && year % 100 != 0) || year % 400 == 0 ? 29 : 28;
        }
        return month == 4 || month == 6 || month == 9 || month == 11 ? 30 : 31;
    }

    private static long parseCount(byte[] bytes, int from, int to, String field, int lineStart, int lineEnd, long offset) {
        if (from == to) {
            throw malformed(bytes, lineStart, lineEnd, offset, field + " is empty");
        }
        if (to - from > MAX_COUNT_DIGITS) {
            throw invalidCount(bytes, field, lineStart, lineEnd, offset);
        }
        long value = 0;
        for (int i = from; i < to; i++) {
            int digit = bytes[i] - '0';
            if (digit < 0 || digit > 9) {
                throw invalidCount(bytes, field, lineStart, lineEnd, offset);
            }
            value = value * 10 + digit;
        }
        return value;
    }

    private static long parseSpendMicros(byte[] bytes, int from, int to, int lineStart, int lineEnd, long offset) {
        if (from == to) {
            throw malformed(bytes, lineStart, lineEnd, offset, "spend is empty");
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
            throw malformed(bytes, lineStart, lineEnd, offset,
                    "spend must be a non-negative decimal with at most " + CampaignTotals.SPEND_SCALE + " decimal places");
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

    private static int withoutCarriageReturn(byte[] bytes, int start, int end) {
        return end > start && bytes[end - 1] == '\r' ? end - 1 : end;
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

    private static MalformedRowException tooManyFields(byte[] bytes, int start, int end, long offset) {
        return malformed(bytes, start, withoutCarriageReturn(bytes, start, end), offset,
                "expected " + FIELD_COUNT + " fields but found more");
    }

    private static MalformedRowException invalidCount(byte[] bytes, String field, int lineStart, int lineEnd, long offset) {
        return malformed(bytes, lineStart, lineEnd, offset,
                field + " must be a non-negative integer of at most " + MAX_COUNT_DIGITS + " digits");
    }

    static MalformedRowException malformed(byte[] bytes, int start, int end, long offset, String reason) {
        return new MalformedRowException(offset, reason, new String(bytes, start, end - start, StandardCharsets.UTF_8));
    }
}
