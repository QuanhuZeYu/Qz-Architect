package club.heiqi.qz_architect.blueprint.io;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;

/** Canonical unsigned LEB128 and ZigZag32 primitives used by QZBP. */
public final class VarInts {

    private VarInts() {}

    public static void writeVarUInt63(OutputStream output, long value) throws IOException {
        Objects.requireNonNull(output, "output");
        if (value < 0) {
            throw new IllegalArgumentException("VarUInt63 value must be non-negative");
        }
        long remaining = value;
        while ((remaining & ~0x7FL) != 0) {
            output.write((int) (remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        output.write((int) remaining);
    }

    public static long readVarUInt63(InputStream input) throws IOException {
        Objects.requireNonNull(input, "input");
        long value = 0;
        for (int byteIndex = 0; byteIndex < 9; byteIndex++) {
            int current = readRequired(input, "VarUInt63");
            int payload = current & 0x7F;
            value |= (long) payload << byteIndex * 7;
            boolean continues = (current & 0x80) != 0;
            if (byteIndex == 8 && continues) {
                throw new BlueprintFormatException("VarUInt63 exceeds nine bytes");
            }
            if (!continues) {
                if (encodedLength(value) != byteIndex + 1) {
                    throw new BlueprintFormatException("VarUInt63 is not minimally encoded");
                }
                return value;
            }
        }
        throw new BlueprintFormatException("VarUInt63 exceeds its positive long domain");
    }

    public static void writeRawUInt32(OutputStream output, long value) throws IOException {
        Objects.requireNonNull(output, "output");
        if (value < 0 || value > 0xFFFFFFFFL) {
            throw new IllegalArgumentException("Raw UInt32 value is outside its unsigned domain");
        }
        long remaining = value;
        while ((remaining & ~0x7FL) != 0) {
            output.write((int) (remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        output.write((int) remaining);
    }

    public static long readRawUInt32(InputStream input) throws IOException {
        Objects.requireNonNull(input, "input");
        long value = 0;
        for (int byteIndex = 0; byteIndex < 5; byteIndex++) {
            int current = readRequired(input, "raw UInt32");
            int payload = current & 0x7F;
            boolean continues = (current & 0x80) != 0;
            if (byteIndex == 4 && ((payload & 0x70) != 0 || continues)) {
                throw new BlueprintFormatException("Raw UInt32 exceeds its unsigned 32-bit domain");
            }
            value |= (long) payload << byteIndex * 7;
            if (!continues) {
                if (encodedLength(value) != byteIndex + 1) {
                    throw new BlueprintFormatException("Raw UInt32 is not minimally encoded");
                }
                return value;
            }
        }
        throw new BlueprintFormatException("Raw UInt32 exceeds five bytes");
    }

    public static void writeZigZag32(OutputStream output, int value) throws IOException {
        long raw = (((long) value << 1) ^ (value >> 31)) & 0xFFFFFFFFL;
        writeRawUInt32(output, raw);
    }

    public static int readZigZag32(InputStream input) throws IOException {
        long raw = readRawUInt32(input);
        return (int) ((raw >>> 1) ^ -(raw & 1L));
    }

    private static int encodedLength(long value) {
        int length = 1;
        long remaining = value >>> 7;
        while (remaining != 0) {
            length++;
            remaining >>>= 7;
        }
        return length;
    }

    private static int readRequired(InputStream input, String valueName) throws IOException {
        int value = input.read();
        if (value < 0) {
            throw new BlueprintFormatException("Unexpected end of stream while reading " + valueName);
        }
        return value;
    }
}
