package com.nhom5.netmonitor.network;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SocketCsvLogTest {
    @TempDir Path directory;

    @Test @DisplayName("TC-13: CSV preserves UTF-8, event time, metrics, results and escaped cells")
    void writesOriginalValuesAndEscapesCsv() throws Exception {
        Path destination = directory.resolve("events.csv");
        long timestamp = 1_700_000_000_123L;
        String message = "Máy thử, \"Tiến\"\r\ndòng tiếp";
        var metrics = new SocketService.Metrics("METRICS", 1, timestamp,
                "card,01", 1234.5, 4567.25);
        var result = new SocketService.TransferResult("transfer-01", 1_000_000,
                1_000_000_000, 1, 0.125);
        Locale before = Locale.getDefault();
        try {
            Locale.setDefault(Locale.GERMANY);
            try (SocketCsvLog csv = new SocketCsvLog(destination)) {
                csv.append(new SocketService.Event("Đo truyền", message, 1_000_000,
                        metrics, result, timestamp));
                // A row must be readable before close, rather than waiting for process exit.
                assertTrue(Files.readString(destination).contains("transfer-01"));
            }
        } finally {
            Locale.setDefault(before);
        }
        List<List<String>> records = parseCsv(Files.readString(destination));
        assertEquals(2, records.size());
        assertEquals(List.of(SocketCsvLog.HEADER.split(",")), records.get(0));
        assertEquals(List.of(Instant.ofEpochMilli(timestamp).toString(), "Đo truyền", message,
                "1000000", "card,01", "1234.500000", "4567.250000", "transfer-01",
                "1000000", "1000000000", "1.000000", "0.125000"), records.get(1));
    }

    @Test @DisplayName("TC-14: CSV lifecycle protects existing logs and supports explicit snapshot export")
    void protectsLogAndExportsSnapshot() throws Exception {
        Path destination = directory.resolve("events.csv");
        var event = new SocketService.Event("Kết nối", "=1+1", 0, null,
                new SocketService.TransferResult("server-result", 1024, 1000, 1024, -1),
                1_700_000_000_000L);
        SocketCsvLog csv = new SocketCsvLog(destination);
        csv.append(event);
        csv.close();
        csv.close();
        assertThrows(IOException.class, () -> csv.append(event));
        String original = Files.readString(destination);
        assertThrows(FileAlreadyExistsException.class, () -> new SocketCsvLog(destination));
        assertEquals(original, Files.readString(destination));
        var records = parseCsv(original);
        assertEquals("'=1+1", records.get(1).get(2));
        assertEquals("", records.get(1).get(11));
        SocketCsvLog.export(destination, List.of());
        assertEquals(List.of(List.of(SocketCsvLog.HEADER.split(","))), parseCsv(Files.readString(destination)));
        SocketCsvLog.export(destination, List.of(event, event));
        assertEquals(3, parseCsv(Files.readString(destination)).size());
    }

    /** Small independent RFC4180 reader, including embedded CR/LF in quoted text. */
    private static List<List<String>> parseCsv(String csv) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < csv.length(); i++) {
            char next = csv.charAt(i);
            if (next == '"') {
                if (quoted && i + 1 < csv.length() && csv.charAt(i + 1) == '"') {
                    field.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
            } else if (next == ',' && !quoted) {
                row.add(field.toString());
                field.setLength(0);
            } else if (next == '\n' && !quoted) {
                row.add(field.toString());
                field.setLength(0);
                rows.add(List.copyOf(row));
                row.clear();
            } else if (next != '\r' || quoted) {
                field.append(next);
            }
        }
        assertFalse(quoted, "Unterminated CSV quoted field");
        assertTrue(row.isEmpty() && field.isEmpty(), "Missing final CSV line terminator");
        return rows;
    }
}
