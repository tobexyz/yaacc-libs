/*
 * Copyright (C) 2026 Tobias Schoene www.yaacc.de
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU General Public License
 * as published by the Free Software Foundation; either version 3
 * of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program; if not, write to the Free Software
 * Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.
 */
package de.yaacc.multiroom.codec;

import de.yaacc.multiroom.engine.DecoderException;

import java.util.Arrays;

/**
 * FLAC in software, for devices whose platform has no FLAC decoder (Android before 8.1) and for anyone who wants the same decoder everywhere. Pure Java
 * without a native part, so it runs on every device the library does and is tested on the JVM against files of independent encoders.
 *
 * <p>The format is RFC 9639: frame header (its CRC-8 is checked by {@link FlacFrameHeader}), constant, verbatim, fixed and linear predictor subframes,
 * Rice coded residuals of both methods with the escape code, wasted bits, the three stereo assignments, 16 and 24 bit, one to eight channels, the CRC-16 of
 * the frame. Output is 16 bit little endian interleaved PCM; 24 bit is rounded to the top 16 bits and clipped as {@link PcmConverter} does.
 *
 * <p><b>Chunks.</b> A chunk of the server holds whole frames (the encoder of the server cuts at frame boundaries, and every frame stands alone: nothing is
 * carried from one frame to the next), so this decoder keeps no state between chunks. A frame that is wrong in any way (header, a field, a length, the
 * CRC-16) is thrown away, the bytes are counted ({@link #droppedPartialBytes()}) and the decoder looks for the next frame header that has a valid CRC-8;
 * what is good in the chunk is returned. A chunk in which nothing is good is an error ({@link DecoderException.Reason#DECODE_FAILED}).
 *
 * <p><b>Bad input.</b> The data comes from a server: no value of the data sizes an allocation beyond the limit of a chunk, no loop runs past the data, and
 * the work for a chunk is bounded in proportion to its size (a crafted chunk of many headers over endless runs does not make the search for the next
 * frame quadratic).
 */
public final class SoftwareFlacDecoder implements FrameDecoder {

    /** Why a frame was refused. */
    enum Fault {
        /** The header is not valid (sync, reserved bits, codes, CRC-8). */
        HEADER,
        /** The header names another rate, channel count or sample size than the stream, or an assignment that does not fit. */
        MISMATCH,
        /** The block is larger than a chunk may hold. */
        OVERSIZED,
        /** A subframe is not valid (reserved type, wasted bits that leave none, a predictor longer than the block, precision, shift). */
        SUBFRAME,
        /** A residual is not valid (reserved method, partitions that do not fit the block, a value beyond 32 bits). */
        RESIDUAL,
        /** The data ends inside the frame. */
        TRUNCATED,
        /** The CRC-16 of the frame is wrong. */
        CRC
    }

    /** A refused frame; one shared instance per fault, without a stack trace (a bad stream may make thousands). */
    static final class Corrupt extends Exception {
        private final Fault fault;

        private Corrupt(Fault fault) {
            super(fault.name());
            this.fault = fault;
        }

        Fault fault() {
            return fault;
        }

        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    }

    private static final Corrupt[] CORRUPT = new Corrupt[Fault.values().length];
    private static final int[] CRC16 = new int[256];

    static {
        for (Fault f : Fault.values()) {
            CORRUPT[f.ordinal()] = new Corrupt(f);
        }
        for (int i = 0; i < 256; i++) {
            int c = i << 8;
            for (int b = 0; b < 8; b++) {
                c = (c & 0x8000) != 0 ? ((c << 1) ^ 0x8005) & 0xffff : (c << 1) & 0xffff;
            }
            CRC16[i] = c;
        }
    }

    private static final int MAX_BLOCK = 65535;
    private static final int MIN_HEADER = 6;
    /** The work for a chunk, in bytes looked at: a multiple of its size and a little more, so that no chunk makes the search quadratic. */
    private static final int WORK_FACTOR = 4;
    private static final int WORK_BASE = 4096;
    private static final int MIN_ATTEMPT_COST = 16;

    private final int streamChannels;
    private final int streamBits;
    private final int streamRate;
    private final int maxFrames;

    private int[][] channelData;
    private int[] interleaved = new int[0];
    private int blockSize;
    private final int[] coefficients = new int[32];
    private long dropped;
    private boolean closed;

    // the bit reader
    private byte[] data;
    private int bitPos;
    private int bitEnd;
    /** Bytes looked at by the last attempt, from its offset (also when it failed). */
    private int scanned;

    /** @param maxFramesPerChunk the most frames (samples per channel) one chunk may decode to */
    SoftwareFlacDecoder(FlacStreamInfo info, int maxFramesPerChunk) {
        this.streamChannels = info.getChannels();
        this.streamBits = info.getBitsPerSample();
        this.streamRate = info.getSampleRate();
        this.maxFrames = maxFramesPerChunk;
        this.channelData = new int[streamChannels][];
    }

    /**
     * @throws DecoderException BAD_HEADER when the header is not that of a FLAC stream
     */
    public static SoftwareFlacDecoder create(CodecHeader header, int maxFramesPerChunk) throws DecoderException {
        if (header == null || header.getCodec() != Codec.FLAC || header.getFlacStreamInfo() == null) {
            throw new DecoderException(DecoderException.Reason.BAD_HEADER, "not the header of a FLAC stream");
        }
        return new SoftwareFlacDecoder(header.getFlacStreamInfo(), maxFramesPerChunk);
    }

    int channels() {
        return streamChannels;
    }

    /** The frames (samples per channel) of the last frame decoded by {@link #decodeFrame}. */
    int blockSize() {
        return blockSize;
    }

    /** The samples of the last frame decoded by {@link #decodeFrame}: interleaved, at the width of the stream, valid up to {@code blockSize() * channels()}. */
    int[] samples() {
        return interleaved;
    }

    @Override
    public byte[] decode(byte[] payload) throws DecoderException {
        if (closed) {
            throw new DecoderException(DecoderException.Reason.DECODE_FAILED, "decoder is closed");
        }
        int length = payload.length;
        if (length == 0) {
            return new byte[0];
        }
        byte[] out = new byte[Math.min(1 << 16, Math.max(256, length * 8))];
        int outLength = 0;
        long totalFrames = 0;
        long budget = (long) WORK_FACTOR * length + WORK_BASE;
        boolean any = false;
        int pos = 0;
        while (pos < length) {
            try {
                int used = decodeFrame(payload, pos, length); // a frame is read once: only the attempts that fail are charged to the budget
                totalFrames += blockSize;
                if (totalFrames > maxFrames) {
                    throw new DecoderException(DecoderException.Reason.OVERSIZED, "chunk larger than the decoder takes");
                }
                int add = blockSize * streamChannels * 2;
                if (outLength + add > out.length) {
                    out = Arrays.copyOf(out, Math.max(out.length * 2, outLength + add));
                }
                outLength = append(out, outLength, blockSize * streamChannels);
                any = true;
                pos += used;
                continue;
            } catch (Corrupt corrupt) {
                budget -= Math.max(scanned, MIN_ATTEMPT_COST);
            }
            int next = budget < 0 ? length : findSync(payload, pos + 1, length);
            dropped += next - pos;
            pos = next;
        }
        if (!any) {
            throw new DecoderException(DecoderException.Reason.DECODE_FAILED, "no frame of the chunk could be decoded");
        }
        return outLength == out.length ? out : Arrays.copyOf(out, outLength);
    }

    /** The next place from {@code from} where a frame header could start (the sync code), or {@code end}. */
    private static int findSync(byte[] bytes, int from, int end) {
        for (int i = from; i < end - 1; i++) {
            if (bytes[i] == (byte) 0xff && (bytes[i + 1] & 0xfc) == 0xf8) {
                return i;
            }
        }
        return end;
    }

    /** Converts {@code count} samples of the last frame to 16 bit little endian. */
    private int append(byte[] out, int at, int count) {
        int[] s = interleaved;
        if (streamBits == 16) {
            for (int i = 0; i < count; i++) {
                int v = s[i];
                out[at++] = (byte) v;
                out[at++] = (byte) (v >> 8);
            }
        } else {
            for (int i = 0; i < count; i++) {
                int v = (s[i] + 128) >> 8; // the top 16 bits of 24, rounded to nearest, halves up
                if (v > 32767) {
                    v = 32767;
                } else if (v < -32768) {
                    v = -32768;
                }
                out[at++] = (byte) v;
                out[at++] = (byte) (v >> 8);
            }
        }
        return at;
    }

    @Override
    public void reset() {
        // every frame stands alone: there is nothing to forget
    }

    @Override
    public long droppedPartialBytes() {
        return dropped;
    }

    @Override
    public void close() {
        closed = true;
        channelData = new int[streamChannels][];
        interleaved = new int[0];
    }

    // ---- one frame -----------------------------------------------------------------------------------------------------------------------------

    private static Corrupt fail(Fault fault) {
        return CORRUPT[fault.ordinal()];
    }

    /**
     * Decodes the frame that starts at {@code offset}; the data ends at {@code end}. The samples are then in {@link #samples()}.
     *
     * @return the length of the frame in bytes
     * @throws Corrupt when the frame is wrong in any way
     */
    int decodeFrame(byte[] bytes, int offset, int end) throws Corrupt {
        this.data = bytes;
        try {
            return frame(offset, end);
        } finally {
            scanned = Math.min(end, (bitPos + 7) >>> 3) - offset;
            this.data = null;
        }
    }

    private int frame(int offset, int end) throws Corrupt {
        bitPos = offset * 8;
        bitEnd = end * 8;
        if (end - offset < MIN_HEADER) {
            throw fail(Fault.TRUNCATED);
        }
        FlacFrameHeader header = FlacFrameHeader.parse(data, offset, end - offset);
        if (!header.isValid()) {
            throw fail(header.getRefusal() == FlacFrameHeader.Refusal.TOO_SHORT ? Fault.TRUNCATED : Fault.HEADER);
        }
        bitPos = (offset + header.getLength()) * 8;
        int size = header.getBlockSize();
        if (header.getChannels() != streamChannels
                || (header.getBitsPerSample() != 0 && header.getBitsPerSample() != streamBits)
                || (header.getSampleRate() != 0 && header.getSampleRate() != streamRate)) {
            throw fail(Fault.MISMATCH);
        }
        if (size > maxFrames || size > MAX_BLOCK) {
            throw fail(Fault.OVERSIZED);
        }
        int assignment = channelAssignment(offset);
        ensureCapacity(size);
        for (int c = 0; c < streamChannels; c++) {
            int bps = streamBits + ((assignment == 8 && c == 1) || (assignment == 9 && c == 0) || (assignment == 10 && c == 1) ? 1 : 0);
            subframe(channelData[c], size, bps);
        }
        bitPos = (bitPos + 7) & ~7;
        if (bitPos + 16 > bitEnd) {
            throw fail(Fault.TRUNCATED);
        }
        int frameEnd = bitPos >>> 3;
        int crc = ((data[frameEnd] & 0xff) << 8) | (data[frameEnd + 1] & 0xff);
        if (crc16(offset, frameEnd) != crc) {
            bitPos += 16;
            throw fail(Fault.CRC);
        }
        bitPos += 16;
        decorrelate(assignment, size);
        blockSize = size;
        return (bitPos >>> 3) - offset;
    }

    /** The channel assignment code of the header at {@code offset} (the high nibble of its fourth byte). */
    private int channelAssignment(int offset) {
        return (data[offset + 3] & 0xff) >>> 4;
    }

    private void ensureCapacity(int size) {
        for (int c = 0; c < streamChannels; c++) {
            if (channelData[c] == null || channelData[c].length < size) {
                channelData[c] = new int[size];
            }
        }
        int needed = size * streamChannels;
        if (interleaved.length < needed) {
            interleaved = new int[needed];
        }
    }

    private int crc16(int from, int to) {
        int c = 0;
        byte[] d = data;
        for (int i = from; i < to; i++) {
            c = ((c << 8) & 0xffff) ^ CRC16[((c >>> 8) ^ d[i]) & 0xff];
        }
        return c;
    }

    private void decorrelate(int assignment, int size) {
        int[] a = channelData[0];
        if (assignment == 8) { // left, side: right = left - side
            int[] b = channelData[1];
            for (int i = 0; i < size; i++) {
                b[i] = a[i] - b[i];
            }
        } else if (assignment == 9) { // side, right: left = right + side
            int[] b = channelData[1];
            for (int i = 0; i < size; i++) {
                a[i] = b[i] + a[i];
            }
        } else if (assignment == 10) { // mid, side: the lost bit of the mid is the low bit of the side
            int[] b = channelData[1];
            for (int i = 0; i < size; i++) {
                int side = b[i];
                int mid = (a[i] << 1) | (side & 1);
                a[i] = (mid + side) >> 1;
                b[i] = (mid - side) >> 1;
            }
        }
        int channels = streamChannels;
        for (int c = 0; c < channels; c++) {
            int[] source = channelData[c];
            int at = c;
            for (int i = 0; i < size; i++) {
                interleaved[at] = source[i];
                at += channels;
            }
        }
    }

    // ---- subframes -----------------------------------------------------------------------------------------------------------------------------

    private void subframe(int[] out, int size, int bps) throws Corrupt {
        if (bits(1) != 0) {
            throw fail(Fault.SUBFRAME); // the padding bit of the subframe header
        }
        int type = bits(6);
        int wasted = 0;
        if (bits(1) != 0) {
            wasted = 1 + unary();
        }
        int stored = bps - wasted;
        if (stored <= 0) {
            throw fail(Fault.SUBFRAME);
        }
        if (type == 0) {
            int value = signed(stored);
            Arrays.fill(out, 0, size, value);
        } else if (type == 1) {
            for (int i = 0; i < size; i++) {
                out[i] = signed(stored);
            }
        } else if (type >= 8 && type <= 12) {
            int order = type - 8;
            warmUp(out, size, order, stored);
            residual(out, size, order);
            restoreFixed(out, size, order);
        } else if (type >= 32) {
            int order = type - 31;
            warmUp(out, size, order, stored);
            int precision = bits(4) + 1;
            if (precision == 16) {
                throw fail(Fault.SUBFRAME);
            }
            int shift = signed(5);
            if (shift < 0) {
                throw fail(Fault.SUBFRAME);
            }
            for (int i = 0; i < order; i++) {
                coefficients[i] = signed(precision);
            }
            residual(out, size, order);
            restoreLinear(out, size, order, precision, shift, stored);
        } else {
            throw fail(Fault.SUBFRAME);
        }
        if (wasted > 0) {
            for (int i = 0; i < size; i++) {
                out[i] <<= wasted;
            }
        }
    }

    private void warmUp(int[] out, int size, int order, int stored) throws Corrupt {
        if (order > size) {
            throw fail(Fault.SUBFRAME);
        }
        for (int i = 0; i < order; i++) {
            out[i] = signed(stored);
        }
    }

    private void restoreFixed(int[] s, int size, int order) {
        switch (order) {
            case 1:
                for (int i = 1; i < size; i++) {
                    s[i] += s[i - 1];
                }
                break;
            case 2:
                for (int i = 2; i < size; i++) {
                    s[i] += 2 * s[i - 1] - s[i - 2];
                }
                break;
            case 3:
                for (int i = 3; i < size; i++) {
                    s[i] += 3 * s[i - 1] - 3 * s[i - 2] + s[i - 3];
                }
                break;
            case 4:
                for (int i = 4; i < size; i++) {
                    s[i] += 4 * s[i - 1] - 6 * s[i - 2] + 4 * s[i - 3] - s[i - 4];
                }
                break;
            default:
                break; // order 0: the residual is the signal
        }
    }

    private void restoreLinear(int[] s, int size, int order, int precision, int shift, int stored) {
        int[] c = coefficients;
        // the sum of the products fits 32 bits when the widths of a sample, a coefficient and the count of terms do (the rule of libFLAC)
        if (stored + precision + (32 - Integer.numberOfLeadingZeros(order - 1)) <= 32) {
            for (int i = order; i < size; i++) {
                int sum = 0;
                for (int j = 0; j < order; j++) {
                    sum += c[j] * s[i - 1 - j];
                }
                s[i] += sum >> shift;
            }
        } else {
            for (int i = order; i < size; i++) {
                long sum = 0;
                for (int j = 0; j < order; j++) {
                    sum += (long) c[j] * s[i - 1 - j];
                }
                s[i] += (int) (sum >> shift);
            }
        }
    }

    // ---- the residual --------------------------------------------------------------------------------------------------------------------------

    private void residual(int[] out, int size, int order) throws Corrupt {
        int method = bits(2);
        if (method > 1) {
            throw fail(Fault.RESIDUAL);
        }
        int partitionOrder = bits(4);
        int partitionSize = size >> partitionOrder;
        if ((partitionSize << partitionOrder) != size || partitionSize < order) {
            throw fail(Fault.RESIDUAL);
        }
        int parameterBits = method == 0 ? 4 : 5;
        int escape = (1 << parameterBits) - 1;
        int at = order;
        int partitions = 1 << partitionOrder;
        for (int p = 0; p < partitions; p++) {
            int count = partitionSize - (p == 0 ? order : 0);
            int parameter = bits(parameterBits);
            int stop = at + count;
            if (parameter == escape) {
                int raw = bits(5);
                if (raw == 0) {
                    Arrays.fill(out, at, stop, 0);
                } else {
                    for (int i = at; i < stop; i++) {
                        out[i] = signed(raw);
                    }
                }
            } else {
                for (int i = at; i < stop; i++) {
                    int q = unary();
                    int r = parameter == 0 ? 0 : bits(parameter);
                    if (q < (1 << (30 - parameter))) {
                        int u = (q << parameter) | r;
                        out[i] = (u >>> 1) ^ -(u & 1);
                    } else {
                        long u = ((long) q << parameter) | r;
                        long v = (u >>> 1) ^ -(u & 1);
                        if (v != (int) v) {
                            throw fail(Fault.RESIDUAL);
                        }
                        out[i] = (int) v;
                    }
                }
            }
            at = stop;
        }
    }

    // ---- bits ----------------------------------------------------------------------------------------------------------------------------------

    /** The next {@code n} bits (0 to 31) as a non-negative number. */
    private int bits(int n) throws Corrupt {
        if (n == 0) {
            return 0;
        }
        int pos = bitPos;
        if (pos + n > bitEnd) {
            bitPos = bitEnd;
            throw fail(Fault.TRUNCATED);
        }
        int byteIndex = pos >>> 3;
        int need = (pos & 7) + n;
        int count = (need + 7) >>> 3;
        long acc = 0;
        byte[] d = data;
        for (int i = 0; i < count; i++) {
            acc = (acc << 8) | (d[byteIndex + i] & 0xff);
        }
        bitPos = pos + n;
        return (int) ((acc >>> (count * 8 - need)) & ((1L << n) - 1));
    }

    /** The next {@code n} bits (0 to 31) as a two's complement number. */
    private int signed(int n) throws Corrupt {
        if (n == 0) {
            return 0;
        }
        int v = bits(n);
        return (v << (32 - n)) >> (32 - n);
    }

    /** The number of zero bits before the next one bit; the one is consumed. */
    private int unary() throws Corrupt {
        int pos = bitPos;
        int end = bitEnd;
        byte[] d = data;
        int count = 0;
        while (true) {
            if (pos >= end) {
                bitPos = end;
                throw fail(Fault.TRUNCATED);
            }
            int offset = pos & 7;
            int window = (d[pos >>> 3] & 0xff) & (0xff >>> offset);
            if (window != 0) {
                int zeros = Integer.numberOfLeadingZeros(window) - 24 - offset;
                count += zeros;
                pos += zeros + 1;
                if (pos > end) {
                    bitPos = end;
                    throw fail(Fault.TRUNCATED);
                }
                bitPos = pos;
                return count;
            }
            int step = 8 - offset;
            count += step; // at most the bits of a chunk (8 MiB), far from an overflow
            pos += step;
        }
    }
}
