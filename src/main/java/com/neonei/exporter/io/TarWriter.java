package com.neonei.exporter.io;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.Objects;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Sequential, uncompressed USTAR entries with a fixed timestamp for reproducible output. */
public final class TarWriter implements Closeable {
    private static final int BLOCK_SIZE = 512;
    private static final byte[] EOF = new byte[2 * BLOCK_SIZE];
    private final OutputStream out;
    private boolean closed;

    public TarWriter(OutputStream out) {
        this.out = Objects.requireNonNull(out, "out");
    }

    public void addEntry(String name, byte[] bytes) throws IOException {
        if (closed) throw new IOException("Tar writer is closed");
        byte[] header = new byte[BLOCK_SIZE];
        writeName(header, name);
        octal(header, 100, 8, 0644);
        octal(header, 108, 8, 0);
        octal(header, 116, 8, 0);
        octal(header, 124, 12, bytes.length);
        octal(header, 136, 12, 0);
        Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = '0';
        put(header, 257, "ustar".getBytes(US_ASCII));
        put(header, 263, "00".getBytes(US_ASCII));
        octal(header, 329, 8, 0);
        octal(header, 337, 8, 0);
        int checksum = 0;
        for (byte value : header) checksum += value & 0xff;
        octal(header, 148, 7, checksum);

        out.write(header);
        out.write(bytes);
        int padding = (BLOCK_SIZE - bytes.length % BLOCK_SIZE) % BLOCK_SIZE;
        if (padding != 0) out.write(EOF, 0, padding);
    }

    private static void writeName(byte[] header, String name) {
        if (name.indexOf('\0') >= 0 || name.indexOf('\\') >= 0 || !UTF_8.newEncoder().canEncode(name)) {
            throw new IllegalArgumentException("Invalid tar entry name");
        }
        for (String part : name.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IllegalArgumentException("Tar entry must be a relative file name");
            }
        }
        byte[] full = name.getBytes(UTF_8);
        if (full.length <= 100) {
            put(header, 0, full);
            return;
        }
        for (int i = name.lastIndexOf('/'); i >= 0; i = name.lastIndexOf('/', i - 1)) {
            byte[] prefix = name.substring(0, i).getBytes(UTF_8);
            byte[] tail = name.substring(i + 1).getBytes(UTF_8);
            if (prefix.length <= 155 && tail.length <= 100) {
                put(header, 345, prefix);
                put(header, 0, tail);
                return;
            }
        }
        throw new IllegalArgumentException("Entry name does not fit USTAR: " + name);
    }

    private static void octal(byte[] header, int offset, int length, long value) {
        Arrays.fill(header, offset, offset + length - 1, (byte) '0');
        byte[] digits = Long.toOctalString(value).getBytes(US_ASCII);
        put(header, offset + length - 1 - digits.length, digits);
        header[offset + length - 1] = 0;
    }

    private static void put(byte[] header, int offset, byte[] value) {
        System.arraycopy(value, 0, header, offset, value.length);
    }

    @Override
    public void close() throws IOException {
        if (closed) return;
        closed = true;
        try (OutputStream stream = out) {
            stream.write(EOF);
        }
    }
}
