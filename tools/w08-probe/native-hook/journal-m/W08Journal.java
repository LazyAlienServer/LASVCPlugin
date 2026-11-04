// THROWAWAY W08-M append-only scratch journal; force() proves tested process-crash ordering, not power-loss durability.
package com.las.w08journal;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class W08Journal implements AutoCloseable {
    private static final Gson GSON = new Gson();
    private final FileChannel channel;
    private final FileLock lock;
    private final long limit;
    private final List<JsonObject> records = new ArrayList<>();
    private byte[] previous = new byte[32];
    private long verifiedBytes;
    public final long truncatedTailBytes;

    public W08Journal(Path path, long limit, boolean repairTail) throws Exception {
        if (!path.isAbsolute() || !java.nio.file.Files.isDirectory(path.getParent()) || limit < 256 || limit > 4194304) {
            throw new IllegalArgumentException("W08-M existing isolated journal parent/bounds required");
        }
        this.limit = limit;
        channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock acquired = null;
        long truncated = 0;
        try {
            acquired = channel.tryLock();
            if (acquired == null) throw new IOException("W08-M journal writer already active");
            long size = channel.size();
            if (size > limit) throw new IOException("W08-M journal capacity exceeded");
            while (verifiedBytes < size) {
                long remaining = size - verifiedBytes;
                if (remaining < 4) { truncated = incomplete(size, repairTail); break; }
                ByteBuffer prefix = ByteBuffer.allocate(4);
                read(prefix, verifiedBytes);
                prefix.flip();
                int length = prefix.getInt();
                if (length < 1 || length > 65536) throw new IOException("W08-M invalid journal frame length");
                if (remaining < 4L + length + 32) { truncated = incomplete(size, repairTail); break; }
                ByteBuffer body = ByteBuffer.allocate(length + 32);
                read(body, verifiedBytes + 4);
                body.flip();
                byte[] raw = new byte[length], recorded = new byte[32];
                body.get(raw).get(recorded);
                byte[] hash = hash(previous, raw);
                if (!Arrays.equals(hash, recorded)) throw new IOException("W08-M journal hash chain differs");
                JsonObject record = JsonParser.parseString(new String(raw, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                if (record.get("journalSequence").getAsLong() != records.size() + 1L) throw new IOException("W08-M journal sequence differs");
                records.add(record);
                previous = hash;
                verifiedBytes += 4L + length + 32;
            }
            lock = acquired;
            truncatedTailBytes = truncated;
        } catch (Exception failure) {
            if (acquired != null) acquired.release();
            channel.close();
            throw failure;
        }
    }
    private long incomplete(long size, boolean repair) throws IOException {
        if (!repair) throw new IOException("W08-M incomplete tail; explicit prefix-only repair required");
        channel.truncate(verifiedBytes);
        channel.force(true);
        return size - verifiedBytes;
    }
    private void read(ByteBuffer target, long offset) throws IOException {
        while (target.hasRemaining()) {
            int count = channel.read(target, offset + target.position());
            if (count <= 0) throw new IOException("W08-M unexpected journal EOF");
        }
    }
    public synchronized void append(String type, JsonObject data) throws Exception {
        var record = new JsonObject();
        record.addProperty("journalSequence", records.size() + 1L);
        record.addProperty("type", type);
        record.add("data", data.deepCopy());
        byte[] raw = GSON.toJson(record).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (raw.length > 65536 || verifiedBytes + 4L + raw.length + 32 > limit) throw new IOException("W08-M journal capacity exceeded");
        byte[] hash = hash(previous, raw);
        ByteBuffer frame = ByteBuffer.allocate(raw.length + 36).putInt(raw.length).put(raw).put(hash);
        frame.flip();
        channel.position(verifiedBytes);
        while (frame.hasRemaining()) channel.write(frame);
        channel.force(true); // Pre-network ordering; directory/power-failure guarantees remain unproven.
        verifiedBytes += raw.length + 36L;
        previous = hash;
        records.add(record);
    }
    public synchronized List<JsonObject> records() { return records.stream().map(JsonObject::deepCopy).toList(); }
    public synchronized long bytes() { return verifiedBytes; }
    private static byte[] hash(byte[] previous, byte[] raw) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(previous);
        return digest.digest(raw);
    }
    @Override public synchronized void close() throws IOException { lock.release(); channel.close(); }
}
