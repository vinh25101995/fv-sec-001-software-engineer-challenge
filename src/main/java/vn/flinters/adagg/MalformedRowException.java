package vn.flinters.adagg;

/**
 * Thrown when the input violates the expected CSV contract. Processing stops on the first
 * violation because silently skipping data would produce wrong aggregates.
 */
public final class MalformedRowException extends RuntimeException {

    private static final int MAX_ROW_PREVIEW = 200;

    private final long byteOffset;
    private final String reason;
    private final String row;

    public MalformedRowException(long byteOffset, String reason, String row) {
        super(buildMessage(byteOffset, reason, row));
        this.byteOffset = byteOffset;
        this.reason = reason;
        this.row = row;
    }

    private static String buildMessage(long byteOffset, String reason, String row) {
        String preview = row.length() > MAX_ROW_PREVIEW ? row.substring(0, MAX_ROW_PREVIEW) + "..." : row;
        return "Malformed input at byte offset " + byteOffset + ": " + reason + " [row: " + preview + "]";
    }

    public long byteOffset() {
        return byteOffset;
    }

    public String reason() {
        return reason;
    }

    public String row() {
        return row;
    }
}
