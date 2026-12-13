package vn.flinters.adagg;

import java.util.Arrays;
import java.util.stream.Collectors;

/**
 * The input columns, in file order. This is the single definition of the file layout: the expected
 * header, the field count and every field position in {@link RowParser} derive from it. Reordering
 * the constants reorders the expected columns; adding an ignored column only needs a new constant.
 */
enum Column {
    CAMPAIGN_ID("campaign_id"),
    DATE("date"),
    IMPRESSIONS("impressions"),
    CLICKS("clicks"),
    SPEND("spend"),
    CONVERSIONS("conversions");

    /** The exact header line, without line terminator. */
    static final String HEADER = Arrays.stream(values()).map(Column::header).collect(Collectors.joining(","));

    static final int COUNT = values().length;

    private final String header;

    Column(String header) {
        this.header = header;
    }

    /** Name of the column in the header line, also used in error messages. */
    String header() {
        return header;
    }
}
