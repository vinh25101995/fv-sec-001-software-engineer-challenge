package vn.flinters.adagg;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class MalformedRowExceptionTest {

    @Test
    void messageShowsAtMost200CharactersOfTheRow() {
        String row = "x".repeat(500);

        MalformedRowException e = new MalformedRowException(42, "some reason", row);

        assertEquals("Malformed input at byte offset 42: some reason [row: " + "x".repeat(200) + "...]", e.getMessage());
        assertEquals(row, e.row());
    }

    @Test
    void rowOfExactly200CharactersIsShownInFull() {
        String row = "y".repeat(200);

        MalformedRowException e = new MalformedRowException(0, "r", row);

        assertEquals("Malformed input at byte offset 0: r [row: " + row + "]", e.getMessage());
    }
}
