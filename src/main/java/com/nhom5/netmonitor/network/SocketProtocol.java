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

/** Shared strict framing and schema for the GUI service and console tools. */
final class SocketProtocol {
    static final int MAX_RECORD_BYTES = 8192;
    private static final Gson JSON = new GsonBuilder().setStrictness(Strictness.STRICT).create();
    record Message(String type, String id, long payloadBytes, long durationNanos, SocketService.Metrics metrics) { }
    private SocketProtocol() { }
    static byte[] readLine(InputStream input, int first) throws IOException {
        ByteArrayOutputStream record = new ByteArrayOutputStream();
        int next = first;
        while (next != '\n') {
            if (next == -1) throw new EOFException("Bản tin thiếu ký tự xuống dòng");
            if (record.size() >= MAX_RECORD_BYTES) throw new IOException("Bản tin vượt 8192 byte");
            record.write(next); next = input.read();
        }
        return record.toByteArray();
    }
    static Message decode(byte[] bytes) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) { throw new IllegalArgumentException("UTF-8 không hợp lệ", invalid); }
        JsonObject object = JSON.fromJson(text, JsonObject.class);
        if (object == null) throw new IllegalArgumentException("Cần một đối tượng JSON");
        String type = string(object, "type", 32);
        if (integer(object, "version") != 1) throw new IllegalArgumentException("Version không hỗ trợ");
        if ("METRICS".equals(type)) {
            long timestamp = integer(object, "timestamp");
            if (timestamp <= 0) throw new IllegalArgumentException("timestamp phải dương");
            SocketService.Metrics metrics = new SocketService.Metrics(type, 1, timestamp,
                    string(object, "interfaceId", 256), rate(object, "recvBytesPerSec"), rate(object, "sentBytesPerSec"));
            return new Message(type, null, 0, 0, metrics);
        }
        String id = string(object, "id", 128);
        return switch (type) {
            case "PING", "PONG" -> new Message(type, id, 0, 0, null);
            case "TRANSFER", "ACK" -> {
                long payload = integer(object, "payloadBytes");
                if (payload < 1 || payload > SocketService.MAX_TRANSFER_BYTES) throw new IllegalArgumentException("payloadBytes ngoài giới hạn");
                long duration = "ACK".equals(type) ? integer(object, "durationNanos") : 0;
                if ("ACK".equals(type) && duration <= 0) throw new IllegalArgumentException("durationNanos phải dương");
                yield new Message(type, id, payload, duration, null);
            }
            default -> throw new IllegalArgumentException("type không hỗ trợ");
        };
    }
    static boolean looksLikeTransfer(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        try {
            JsonObject object = JSON.fromJson(text, JsonObject.class);
            JsonElement type = object == null ? null : object.get("type");
            if (type != null && type.isJsonPrimitive() && type.getAsJsonPrimitive().isString()) {
                return "TRANSFER".equals(type.getAsString());
            }
        } catch (RuntimeException ignored) {
            // A syntactically broken header may still advertise an incoming binary body.
        }
        return text.contains("TRANSFER");
    }
    private static JsonElement field(JsonObject object, String name) {
        JsonElement value = object.get(name);
        if (value == null || value.isJsonNull() || !value.isJsonPrimitive()) throw new IllegalArgumentException("Thiếu/sai trường " + name);
        return value;
    }
    private static String string(JsonObject object, String name, int maxLength) {
        JsonElement value = field(object, name);
        if (!value.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Cần chuỗi " + name);
        String text = value.getAsString();
        if (text.isBlank() || text.length() > maxLength) throw new IllegalArgumentException("Chuỗi không hợp lệ: " + name);
        return text;
    }
    private static long integer(JsonObject object, String name) {
        JsonElement value = field(object, name);
        if (!value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("Cần số nguyên " + name);
        try { return new BigDecimal(value.getAsString()).longValueExact(); }
        catch (ArithmeticException | NumberFormatException invalid) { throw new IllegalArgumentException("Số nguyên không hợp lệ: " + name); }
    }
    private static double rate(JsonObject object, String name) {
        JsonElement value = field(object, name);
        if (!value.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("Cần số " + name);
        double number = value.getAsDouble();
        if (!Double.isFinite(number) || number < 0) throw new IllegalArgumentException("Tốc độ không hợp lệ: " + name);
        return number;
    }
    static byte[] metrics(SocketService.Metrics metrics) {
        byte[] record = line(JSON.toJsonTree(metrics).getAsJsonObject());
        decode(java.util.Arrays.copyOf(record, record.length - 1));
        return record;
    }
    static byte[] ping(String id) { return line(base("PING", id)); }
    static byte[] pong(String id) { return line(base("PONG", id)); }
    static byte[] transfer(String id, long bytes) {
        JsonObject object = base("TRANSFER", id); object.addProperty("payloadBytes", bytes); return line(object);
    }
    static byte[] ack(String id, long bytes, long duration) {
        JsonObject object = base("ACK", id);
        object.addProperty("payloadBytes", bytes); object.addProperty("durationNanos", duration); return line(object);
    }
    private static JsonObject base(String type, String id) {
        JsonObject object = new JsonObject();
        object.addProperty("type", type); object.addProperty("version", 1); object.addProperty("id", id); return object;
    }
    private static byte[] line(JsonObject object) {
        byte[] record = (JSON.toJson(object) + "\n").getBytes(StandardCharsets.UTF_8);
        if (record.length - 1 > MAX_RECORD_BYTES) throw new IllegalArgumentException("Bản tin vượt 8192 byte");
        return record;
    }
}
