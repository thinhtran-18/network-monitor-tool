package com.nhom5.netmonitor.network;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Định nghĩa giao thức đóng khung (framing) và kiểm tra lược đồ JSON nghiêm ngặt dùng chung giữa
 * dịch vụ giao diện {@link SocketService} và các công cụ dòng lệnh ({@link Agent}, {@link Server}).
 *
 * <p>Mỗi bản tin điều khiển được mã hóa UTF-8 trên một dòng JSON kết thúc bằng ký tự {@code '\n'}
 * (newline-delimited JSON), độ dài tối đa {@value #MAX_RECORD_BYTES} byte.
 */
final class SocketProtocol {
    /** Giới hạn tối đa cho một dòng JSON điều khiển (không tính ký tự {@code '\n'}). */
    static final int MAX_RECORD_BYTES = 8192;

    /**
     * Bộ phân tích/tuần tự hóa Gson ở chế độ {@link Strictness#STRICT}.
     * Mặc định Gson ở chế độ lenient sẽ chấp nhận JSON thiếu ngoặc kép, có comment hoặc có ký tự rác
     * nối sau dấu {@code '}'}; bật {@code STRICT} giúp từ chối mọi bản tin sai chuẩn RFC 8259.
     */
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    /**
     * Bản ghi trung gian biểu diễn một bản tin giao thức đã giải mã và kiểm tra hợp lệ.
     */
    record Message(String type, String id, long payloadBytes, long durationNanos, SocketService.Metrics metrics) { }

    private SocketProtocol() { }

    /**
     * Đọc một bản tin kết thúc bằng {@code '\n'} từ luồng nhập, bắt đầu từ byte đầu tiên đã đọc trước.
     *
     * @param input luồng byte đầu vào của socket
     * @param first byte đầu tiên của dòng hiện tại (đã đọc để phân biệt kết nối rỗi hay đóng luồng)
     * @return mảng byte của dòng JSON (không bao gồm {@code '\n'})
     * @throws IOException nếu gặp EOF trước {@code '\n'} hoặc bản tin vượt quá {@value #MAX_RECORD_BYTES} byte
     */
    static byte[] readLine(InputStream input, int first) throws IOException {
        // Cấp phát sẵn 256 byte để hạn chế cấp phát lại cho đa số bản tin JSON thông thường.
        ByteArrayOutputStream record = new ByteArrayOutputStream(256);
        int next = first;
        while (next != '\n') {
            if (next == -1) throw new EOFException("Bản tin thiếu ký tự xuống dòng");
            // Chặn sớm các dòng quá dài nhằm tránh cạn kiệt bộ nhớ từ peer gửi dữ liệu rác.
            if (record.size() >= MAX_RECORD_BYTES) throw new IOException("Bản tin vượt 8192 byte");
            record.write(next);
            next = input.read();
        }
        return record.toByteArray();
    }

    /**
     * Giải mã mảng byte thành {@link Message} kèm kiểm tra chặt chẽ UTF-8, cấu trúc JSON và miền giá trị.
     *
     * @param bytes dữ liệu thô của một dòng bản tin (không có {@code '\n'})
     * @return đối tượng {@link Message} hợp lệ
     * @throws IllegalArgumentException nếu UTF-8 lỗi, JSON không hợp lệ hoặc trường dữ liệu sai quy cách
     */
    static Message decode(byte[] bytes) {
        String text;
        try {
            // Không dùng new String(bytes, UTF_8) vì nó âm thầm thay byte lỗi bằng ký tự thay thế U+FFFD.
            // CharsetDecoder với CodingErrorAction.REPORT sẽ ném CharacterCodingException ngay khi gặp UTF-8 hỏng.
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("UTF-8 không hợp lệ", invalid);
        }

        JsonObject object = JSON.fromJson(text, JsonObject.class);
        if (object == null) throw new IllegalArgumentException("Cần một đối tượng JSON");

        String type = string(object, "type", 32);
        if (integer(object, "version") != 1) throw new IllegalArgumentException("Version không hỗ trợ");

        if ("METRICS".equals(type)) {
            long timestamp = integer(object, "timestamp");
            if (timestamp <= 0) throw new IllegalArgumentException("timestamp phải dương");
            SocketService.Metrics metrics = new SocketService.Metrics(
                    type, 1, timestamp,
                    string(object, "interfaceId", 256),
                    rate(object, "recvBytesPerSec"),
                    rate(object, "sentBytesPerSec"));
            return new Message(type, null, 0, 0, metrics);
        }

        String id = string(object, "id", 128);
        return switch (type) {
            case "PING", "PONG" -> new Message(type, id, 0, 0, null);
            case "TRANSFER", "ACK" -> {
                long payload = integer(object, "payloadBytes");
                if (payload < 1 || payload > SocketService.MAX_TRANSFER_BYTES) {
                    throw new IllegalArgumentException("payloadBytes ngoài giới hạn");
                }
                long duration = "ACK".equals(type) ? integer(object, "durationNanos") : 0;
                if ("ACK".equals(type) && duration <= 0) {
                    throw new IllegalArgumentException("durationNanos phải dương");
                }
                yield new Message(type, id, payload, duration, null);
            }
            default -> throw new IllegalArgumentException("type không hỗ trợ");
        };
    }

    /**
     * Kiểm tra nhanh xem một bản tin lỗi có dấu hiệu là header {@code TRANSFER} hay không.
     *
     * <p>Nếu đúng, phía nhận phải đóng kết nối ngay vì ngay sau header {@code TRANSFER} là khối byte
     * nhị phân thô; tiếp tục đọc theo dòng sẽ làm lệch ranh giới bản tin (stream desynchronization).
     */
    static boolean looksLikeTransfer(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        try {
            // Thử parse JSON trước để bắt cả trường hợp chuỗi "TRANSFER" bị escape kiểu \u0054RANSFER.
            JsonObject object = JSON.fromJson(text, JsonObject.class);
            JsonElement type = object == null ? null : object.get("type");
            if (type != null && type.isJsonPrimitive() && type.getAsJsonPrimitive().isString()) {
                return "TRANSFER".equals(type.getAsString());
            }
        } catch (RuntimeException ignored) {
            // Header lỗi cú pháp JSON (hoặc bị cắt dở) vẫn có thể kéo theo phần thân nhị phân ngay sau '\n'.
        }
        // Fallback kiểm tra chuỗi thô để thà đóng nhầm kết nối lỗi còn hơn đọc nhầm dữ liệu nhị phân thành JSON.
        return text.contains("TRANSFER");
    }

    /** Lấy trường nguyên thủy bắt buộc từ JSON và từ chối null hoặc object/array lồng nhau. */
    private static JsonElement field(JsonObject object, String name) {
        JsonElement value = object.get(name);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) {
            throw new IllegalArgumentException("Thiếu/sai trường " + name);
        }
        return value;
    }

    /** Đọc và kiểm tra trường chuỗi không rỗng và không vượt quá {@code maxLength}. */
    private static String string(JsonObject object, String name, int maxLength) {
        JsonElement value = field(object, name);
        if (!value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Cần chuỗi " + name);
        String text = value.getAsString();
        if (text.isBlank() || text.length() > maxLength) {
            throw new IllegalArgumentException("Chuỗi không hợp lệ: " + name);
        }
        return text;
    }

    /** Đọc số nguyên chính xác (từ chối số thập phân như 1.5 hoặc tràn phạm vi {@code long}). */
    private static long integer(JsonObject object, String name) {
        JsonElement value = field(object, name);
        if (!value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("Cần số nguyên " + name);
        try {
            // Không dùng value.getAsLong() vì Gson có thể cắt phần thập phân (1.5 -> 1) hoặc làm tròn sai.
            // BigDecimal.longValueExact() bắt buộc giá trị phải là số nguyên đúng tuyệt đối trong miền long.
            return new BigDecimal(value.getAsString()).longValueExact();
        } catch (ArithmeticException | NumberFormatException invalid) {
            throw new IllegalArgumentException("Số nguyên không hợp lệ: " + name);
        }
    }

    /** Đọc tốc độ truyền (byte/s): phải là số hữu hạn và không âm. */
    private static double rate(JsonObject object, String name) {
        JsonElement value = field(object, name);
        if (!value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("Cần số " + name);
        double number = value.getAsDouble();
        if (!Double.isFinite(number) || number < 0) {
            throw new IllegalArgumentException("Tốc độ không hợp lệ: " + name);
        }
        return number;
    }

    /** Đóng gói bản tin {@code METRICS} và tự kiểm tra lại bằng {@link #decode(byte[])} trước khi gửi. */
    static byte[] metrics(SocketService.Metrics metrics) {
        byte[] record = line(JSON.toJsonTree(metrics).getAsJsonObject());
        // Bỏ byte '\n' cuối cùng để tự kiểm tra tính hợp lệ theo đúng luật phía nhận.
        decode(Arrays.copyOf(record, record.length - 1));
        return record;
    }

    /** Tạo bản tin {@code PING} mang mã định danh để đo RTT. */
    static byte[] ping(String id) { return line(base("PING", id)); }

    /** Tạo bản tin {@code PONG} phản hồi đúng mã định danh của {@code PING}. */
    static byte[] pong(String id) { return line(base("PONG", id)); }

    /** Tạo header {@code TRANSFER} thông báo kích thước khối dữ liệu nhị phân sắp gửi. */
    static byte[] transfer(String id, long bytes) {
        JsonObject object = base("TRANSFER", id);
        object.addProperty("payloadBytes", bytes);
        return line(object);
    }

    /** Tạo bản tin {@code ACK} xác nhận đã nhận đủ {@code bytes} trong thời gian {@code duration} nano-giây. */
    static byte[] ack(String id, long bytes, long duration) {
        JsonObject object = base("ACK", id);
        object.addProperty("payloadBytes", bytes);
        object.addProperty("durationNanos", duration);
        return line(object);
    }

    private static JsonObject base(String type, String id) {
        JsonObject object = new JsonObject();
        object.addProperty("type", type);
        object.addProperty("version", 1);
        object.addProperty("id", id);
        return object;
    }

    /** Tuần tự hóa JSON thành một dòng UTF-8 kết thúc bằng {@code '\n'} và kiểm tra giới hạn kích thước. */
    private static byte[] line(JsonObject object) {
        byte[] record = (JSON.toJson(object) + "\n").getBytes(StandardCharsets.UTF_8);
        if (record.length - 1 > MAX_RECORD_BYTES) throw new IllegalArgumentException("Bản tin vượt 8192 byte");
        return record;
    }
}
