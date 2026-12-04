package com.nhom5.netmonitor.network;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/** UTF-8 event log. Stream new files; export a bounded UI snapshot explicitly. */
public final class SocketCsvLog implements AutoCloseable {
    public static final String HEADER = "timestamp_utc,type,message,wire_or_payload_bytes,interface_id,recv_bytes_per_sec,sent_bytes_per_sec,transfer_id,payload_bytes,duration_nanos,megabytes_per_second,rtt_ms";
    private final BufferedWriter writer;
    private boolean closed;

    /** Refuses to overwrite a previous experiment. Parent directory must exist. */
    public SocketCsvLog(Path path) throws IOException {
        this(path, false);
    }

    private SocketCsvLog(Path path, boolean overwrite) throws IOException {
        writer = overwrite
                ? Files.newBufferedWriter(path, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)
                : Files.newBufferedWriter(path, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        try {
            writer.write(HEADER);
            writer.write("\r\n");
            writer.flush();
        } catch (IOException failure) {
            writer.close();
            throw failure;
        }
    }

    /** Flushes each event so an interrupted experiment still has usable evidence. */
    public synchronized void append(SocketService.Event event) throws IOException {
        if (closed) throw new IOException("Nhật ký CSV đã đóng");
        SocketService.Metrics metrics = event.metrics();
        SocketService.TransferResult result = event.result();
        String[] cells = {
                Instant.ofEpochMilli(event.timestampMillis()).toString(), event.type(), event.message(),
                Long.toString(event.bytes()), metrics == null ? "" : metrics.interfaceId(),
                metrics == null ? "" : number(metrics.recvBytesPerSec()),
                metrics == null ? "" : number(metrics.sentBytesPerSec()),
                result == null ? "" : result.transferId(),
                result == null ? "" : Long.toString(result.payloadBytes()),
                result == null ? "" : Long.toString(result.durationNanos()),
                result == null ? "" : number(result.megabytesPerSecond()),
                result == null || result.rttMillis() < 0 ? "" : number(result.rttMillis())
        };
        for (int i = 0; i < cells.length; i++) {
            if (i != 0) writer.write(',');
            writer.write(escape(cells[i]));
        }
        writer.write("\r\n");
        writer.flush();
    }

    /** Caller confirms replacement when the chosen snapshot destination exists. */
    public static void export(Path path, List<SocketService.Event> snapshot) throws IOException {
        try (SocketCsvLog csv = new SocketCsvLog(path, true)) {
            for (SocketService.Event event : snapshot) csv.append(event);
        }
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    private static String escape(String value) {
        if (value == null) return "\"\"";
        // Network strings opened in a spreadsheet must remain literal cell values.
        String stripped = value.stripLeading();
        if (!stripped.isEmpty() && "=+-@".indexOf(stripped.charAt(0)) >= 0) value = "'" + value;
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    @Override public synchronized void close() throws IOException {
        if (!closed) {
            closed = true;
            writer.close();
        }
    }
}
