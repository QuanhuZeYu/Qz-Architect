package club.heiqi.qz_architect.server;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import club.heiqi.qz_architect.blueprint.projection.MaterialKey;

/** 已退款的单身份诊断事实；不是账本、恢复输入或退款资格。只在可靠结果发布后编码。 */
final class RefundObservation {
    static final int MAX_RECORD_BYTES = 4096;
    static final int MAX_SUMMARY_BYTES = 1024;
    final String eventId;
    final long projectionId, runId, receiptId, time, sequence;
    final int epoch, dimension;
    final int[] coordinates;
    final MaterialKey material;
    final long amount;
    final String summary;
    final String actualBlock;
    final Integer actualMetadata;

    // 来自判定已有读回的字段；名称只保留引用，发布后才做有界展示编码，不读取 TE。
    private String stateSummary() {
        String verdict = summary == null ? "unknown" : summary.substring(0, Math.min(summary.length(), 128));
        if (actualBlock == null) return verdict + ";block=unknown;metadata="
            + (actualMetadata == null ? "unknown" : actualMetadata);
        int end = Math.min(actualBlock.length(), 128);
        if (end > 0 && Character.isHighSurrogate(actualBlock.charAt(end - 1))) end--;
        return verdict + ";block=" + actualBlock.substring(0, end)
            + ";metadata=" + (actualMetadata == null ? "unknown" : actualMetadata);
    }

    RefundObservation(String eventId, long projectionId, int epoch, long runId, long receiptId,
        int dimension, int[] coordinates, MaterialKey material, long amount, String summary,
        long time, long sequence, String actualBlock, Integer actualMetadata) {
        this.eventId = eventId;
        this.projectionId = projectionId;
        this.epoch = epoch;
        this.runId = runId;
        this.receiptId = receiptId;
        this.dimension = dimension;
        this.coordinates = coordinates;
        this.material = material;
        this.amount = amount;
        this.summary = summary;
        this.actualBlock = actualBlock;
        this.actualMetadata = actualMetadata;
        this.time = time;
        this.sequence = sequence;
    }

    byte[] encode() {
        if (amount <= 0 || (coordinates.length != 3 && coordinates.length != 6)) {
            throw new IllegalArgumentException("Invalid refund observation");
        }
        Json out = new Json();
        out.raw("{\"type\":\"refund_after_world_change\",\"eventId\":");
        out.string(eventId, 128);
        out.raw(",\"projectionId\":" + projectionId + ",\"epoch\":" + epoch
            + ",\"runId\":" + runId + ",\"receiptId\":" + receiptId + ",\"dimension\":" + dimension);
        out.raw(",\"unit\":[" + coordinates[0] + "," + coordinates[1] + "," + coordinates[2] + "]");
        if (coordinates.length == 6) {
            out.raw(",\"partner\":[" + coordinates[3] + "," + coordinates[4] + "," + coordinates[5] + "]");
        }
        out.raw(",\"item\":");
        out.string(material.getName(), 256);
        out.raw(",\"damage\":" + material.getDamage() + ",\"identityDigest\":");
        out.string(digest(material.getName(), Integer.toString(material.getDamage()), material.getNbtFingerprint()), 64);
        out.raw(",\"nbtIdentityDigest\":");
        out.string(digest(material.getNbtFingerprint()), 64);
        out.raw(",\"amount\":" + amount + ",\"summary\":");
        out.string(stateSummary(), MAX_SUMMARY_BYTES);
        out.raw(",\"time\":" + time + ",\"sequence\":" + sequence + "}\n");
        return out.bytes.toByteArray();
    }

    /** 长度前缀 + UTF-16BE 码元：完整身份（包括 null 与空串）无歧义，内存不随 NBT 身份增长。 */
    private static String digest(String... fields) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                int length = field == null ? -1 : field.length();
                for (int shift = 24; shift >= 0; shift -= 8) digest.update((byte) (length >>> shift));
                if (field != null) {
                    for (int i = 0; i < field.length(); i++) {
                        char c = field.charAt(i);
                        digest.update((byte) (c >>> 8));
                        digest.update((byte) c);
                    }
                }
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte value : digest.digest()) {
                hex.append(Character.forDigit((value >>> 4) & 15, 16));
                hex.append(Character.forDigit(value & 15, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** 每个码点先计 UTF-8/JSON 字节再写，绝不先构造任意长的转义串。 */
    private static final class Json {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream(MAX_RECORD_BYTES);

        void raw(String text) {
            byte[] encoded = text.getBytes(StandardCharsets.UTF_8);
            if (encoded.length > MAX_RECORD_BYTES - bytes.size()) throw new IllegalArgumentException("Record too long");
            bytes.write(encoded, 0, encoded.length);
        }

        void string(String text, int limit) {
            raw("\"");
            int used = 0;
            for (int i = 0; i < text.length();) {
                int cp = text.codePointAt(i);
                int width = Character.charCount(cp);
                if (cp >= 0xd800 && cp <= 0xdfff) cp = 0xfffd;
                String part;
                if (cp == '"' || cp == '\\') part = "\\" + (char) cp;
                else if (cp < 32) {
                    part = "\\u00" + Character.forDigit(cp >>> 4, 16) + Character.forDigit(cp & 15, 16);
                } else part = new String(Character.toChars(cp));
                int size = part.getBytes(StandardCharsets.UTF_8).length;
                if (size > limit - used) break;
                raw(part);
                used += size;
                i += width;
            }
            raw("\"");
        }
    }
}
