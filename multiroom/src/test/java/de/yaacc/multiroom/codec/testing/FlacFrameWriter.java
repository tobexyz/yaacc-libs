package de.yaacc.multiroom.codec.testing;

import java.util.Arrays;

/**
 * <b>Test helper:</b> writes FLAC frames bit by bit from values the test chooses, to reach what no encoder produces on its own: escape coded Rice
 * partitions, the second Rice method, a wasted-bits count of any size, a variable block size, uncommon block sizes and rates, explicit
 * coefficients and shifts, and frames that are wrong in one place. An independent second implementation of the writing side of RFC 9639 (the
 * decoder under test is the reading side); it shares no code with the decoder.
 *
 * <p>Samples handed to the subframe writers are the stored values (the wasted bits already shifted out); {@code bps} is the width of the channel
 * as the frame gives it (side channels one bit more), the wasted bits are subtracted by the writer.
 */
public final class FlacFrameWriter {

    private static final int[] CRC8 = new int[256];
    private static final int[] CRC16 = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int c8 = i;
            int c16 = i << 8;
            for (int b = 0; b < 8; b++) {
                c8 = (c8 & 0x80) != 0 ? ((c8 << 1) ^ 0x07) & 0xff : (c8 << 1) & 0xff;
                c16 = (c16 & 0x8000) != 0 ? ((c16 << 1) ^ 0x8005) & 0xffff : (c16 << 1) & 0xffff;
            }
            CRC8[i] = c8;
            CRC16[i] = c16;
        }
    }

    private FlacFrameWriter() {
    }

    public static int crc8(byte[] data, int offset, int length) {
        int c = 0;
        for (int i = offset; i < offset + length; i++) {
            c = CRC8[(c ^ data[i]) & 0xff];
        }
        return c;
    }

    public static int crc16(byte[] data, int offset, int length) {
        int c = 0;
        for (int i = offset; i < offset + length; i++) {
            c = ((c << 8) & 0xffff) ^ CRC16[((c >>> 8) ^ data[i]) & 0xff];
        }
        return c;
    }

    /** A bit string, most significant bit first. */
    public static final class Bits {
        private byte[] buffer = new byte[64];
        private int length;

        public int length() {
            return length;
        }

        public Bits bit(int value) {
            if (length / 8 >= buffer.length) {
                buffer = Arrays.copyOf(buffer, buffer.length * 2);
            }
            if (value != 0) {
                buffer[length / 8] |= (byte) (0x80 >> (length % 8));
            }
            length++;
            return this;
        }

        /** The low {@code count} bits of {@code value} (0 to 64). */
        public Bits write(long value, int count) {
            for (int i = count - 1; i >= 0; i--) {
                bit((int) ((value >>> i) & 1));
            }
            return this;
        }

        public Bits signed(long value, int count) {
            return write(value, count);
        }

        /** {@code zeros} zero bits and a one. */
        public Bits unary(long zeros) {
            for (long i = 0; i < zeros; i++) {
                bit(0);
            }
            return bit(1);
        }

        public Bits align() {
            while (length % 8 != 0) {
                bit(0);
            }
            return this;
        }

        public Bits append(Bits other) {
            for (int i = 0; i < other.length; i++) {
                bit((other.buffer[i / 8] >> (7 - i % 8)) & 1);
            }
            return this;
        }

        /** The bits padded with zeros to a whole byte. */
        public byte[] toBytes() {
            return Arrays.copyOf(buffer, (length + 7) / 8);
        }
    }

    /** How the residual is written: the method, the partition order, and per partition the parameter (or an escape with its bit count). */
    public static final class Residual {
        final int method; // 0: 4 bit parameters, 1: 5 bit parameters
        final int partitionOrder;
        final int[] parameters; // -1: escape
        final int[] escapeBits;

        private Residual(int method, int partitionOrder, int[] parameters, int[] escapeBits) {
            this.method = method;
            this.partitionOrder = partitionOrder;
            this.parameters = parameters;
            this.escapeBits = escapeBits;
        }

        /** The best Rice parameter for every partition. */
        public static Residual best(int method, int partitionOrder) {
            return new Residual(method, partitionOrder, null, null);
        }

        /** Parameters given by the test; {@code -1} in {@code parameters} makes that partition an escape with {@code escapeBits[i]} bits per sample. */
        public static Residual explicit(int method, int partitionOrder, int[] parameters, int[] escapeBits) {
            return new Residual(method, partitionOrder, parameters, escapeBits);
        }
    }

    private static long zigzag(int value) {
        return value >= 0 ? 2L * value : -2L * value - 1;
    }

    private static int bitsFor(long unsigned) {
        return 64 - Long.numberOfLeadingZeros(unsigned);
    }

    /** Writes the residual of the samples after the first {@code predictorOrder} ones. */
    static void writeResidual(Bits w, int[] residual, int blockSize, int predictorOrder, Residual spec) {
        w.write(spec.method, 2);
        w.write(spec.partitionOrder, 4);
        int partitions = 1 << spec.partitionOrder;
        int paramBits = spec.method == 0 ? 4 : 5;
        int escape = (1 << paramBits) - 1;
        int index = 0;
        for (int p = 0; p < partitions; p++) {
            int count = (blockSize >> spec.partitionOrder) - (p == 0 ? predictorOrder : 0);
            int param;
            int rawBits = 0;
            if (spec.parameters != null) {
                param = spec.parameters[p];
                if (param < 0) {
                    rawBits = spec.escapeBits[p];
                }
            } else {
                param = bestParameter(residual, index, count, escape - 1);
            }
            if (param < 0) {
                w.write(escape, paramBits);
                w.write(rawBits, 5);
                for (int i = 0; i < count; i++) {
                    w.signed(residual[index + i], rawBits);
                }
            } else {
                w.write(param, paramBits);
                for (int i = 0; i < count; i++) {
                    long u = zigzag(residual[index + i]);
                    w.unary(u >>> param);
                    w.write(u, param);
                }
            }
            index += count;
        }
    }

    private static int bestParameter(int[] residual, int start, int count, int max) {
        int best = 0;
        long bestBits = Long.MAX_VALUE;
        for (int k = 0; k <= max; k++) {
            long bits = 0;
            for (int i = 0; i < count; i++) {
                bits += (zigzag(residual[start + i]) >>> k) + 1 + k;
            }
            if (bits < bestBits) {
                bestBits = bits;
                best = k;
            }
        }
        return best;
    }

    private static Bits subframeHeader(int type, int wasted) {
        Bits w = new Bits();
        w.bit(0);
        w.write(type, 6);
        if (wasted > 0) {
            w.bit(1);
            w.unary(wasted - 1);
        } else {
            w.bit(0);
        }
        return w;
    }

    public static Bits constant(int value, int bps, int wasted) {
        Bits w = subframeHeader(0, wasted);
        w.signed(value, bps - wasted);
        return w;
    }

    public static Bits verbatim(int[] samples, int bps, int wasted) {
        Bits w = subframeHeader(1, wasted);
        for (int s : samples) {
            w.signed(s, bps - wasted);
        }
        return w;
    }

    /** A fixed predictor of order 0 to 4: the warm-up samples verbatim, the residual of the polynomial predictor. */
    public static Bits fixed(int order, int[] samples, int bps, int wasted, Residual spec) {
        Bits w = subframeHeader(8 + order, wasted);
        for (int i = 0; i < order; i++) {
            w.signed(samples[i], bps - wasted);
        }
        int[] residual = new int[samples.length - order];
        for (int i = order; i < samples.length; i++) {
            long prediction;
            switch (order) {
                case 0:
                    prediction = 0;
                    break;
                case 1:
                    prediction = samples[i - 1];
                    break;
                case 2:
                    prediction = 2L * samples[i - 1] - samples[i - 2];
                    break;
                case 3:
                    prediction = 3L * samples[i - 1] - 3L * samples[i - 2] + samples[i - 3];
                    break;
                default:
                    prediction = 4L * samples[i - 1] - 6L * samples[i - 2] + 4L * samples[i - 3] - samples[i - 4];
                    break;
            }
            residual[i - order] = (int) (samples[i] - prediction);
        }
        writeResidual(w, residual, samples.length, order, spec);
        return w;
    }

    /** A linear predictor with the given quantised coefficients (the first one multiplies the newest sample... as the format says: the oldest last). */
    public static Bits lpc(int[] coefficients, int precision, int shift, int[] samples, int bps, int wasted, Residual spec) {
        int order = coefficients.length;
        Bits w = subframeHeader(31 + order, wasted);
        for (int i = 0; i < order; i++) {
            w.signed(samples[i], bps - wasted);
        }
        w.write(precision - 1, 4);
        w.signed(shift, 5);
        for (int c : coefficients) {
            w.signed(c, precision);
        }
        int[] residual = new int[samples.length - order];
        for (int i = order; i < samples.length; i++) {
            long sum = 0;
            for (int j = 0; j < order; j++) {
                sum += (long) coefficients[j] * samples[i - 1 - j];
            }
            residual[i - order] = (int) (samples[i] - (sum >> shift));
        }
        writeResidual(w, residual, samples.length, order, spec);
        return w;
    }

    /** The fields of a frame header; {@code 0} for "see STREAMINFO" where that exists. */
    public static final class Header {
        public boolean variable;
        public long number;
        public int blockSize;
        public int sampleRateHz;
        public int channelCode;
        public int bits;

        public Header(int blockSize, int channelCode, int bits) {
            this.blockSize = blockSize;
            this.channelCode = channelCode;
            this.bits = bits;
        }
    }

    private static int blockSizeCode(int size) {
        switch (size) {
            case 192:
                return 1;
            case 576:
                return 2;
            case 1152:
                return 3;
            case 2304:
                return 4;
            case 4608:
                return 5;
            case 256:
                return 8;
            case 512:
                return 9;
            case 1024:
                return 10;
            case 2048:
                return 11;
            case 4096:
                return 12;
            case 8192:
                return 13;
            case 16384:
                return 14;
            case 32768:
                return 15;
            default:
                return size <= 256 ? 6 : 7;
        }
    }

    private static int rateCode(int hz) {
        switch (hz) {
            case 0:
                return 0;
            case 88200:
                return 1;
            case 176400:
                return 2;
            case 192000:
                return 3;
            case 8000:
                return 4;
            case 16000:
                return 5;
            case 22050:
                return 6;
            case 24000:
                return 7;
            case 32000:
                return 8;
            case 44100:
                return 9;
            case 48000:
                return 10;
            case 96000:
                return 11;
            default:
                if (hz % 1000 == 0 && hz / 1000 <= 255) {
                    return 12;
                }
                if (hz <= 65535) {
                    return 13;
                }
                return 14; // tens of Hz
        }
    }

    private static int sizeCode(int bits) {
        switch (bits) {
            case 0:
                return 0;
            case 8:
                return 1;
            case 12:
                return 2;
            case 16:
                return 4;
            case 20:
                return 5;
            case 24:
                return 6;
            default:
                return 7;
        }
    }

    /** The header with its CRC-8. */
    public static byte[] header(Header h) {
        Bits w = new Bits();
        w.write(0x3ffe, 14);
        w.bit(0);
        w.bit(h.variable ? 1 : 0);
        int blockCode = blockSizeCode(h.blockSize);
        int rate = rateCode(h.sampleRateHz);
        w.write(blockCode, 4);
        w.write(rate, 4);
        w.write(h.channelCode, 4);
        w.write(sizeCode(h.bits), 3);
        w.bit(0);
        w.append(utf8(h.number));
        if (blockCode == 6) {
            w.write(h.blockSize - 1, 8);
        } else if (blockCode == 7) {
            w.write(h.blockSize - 1, 16);
        }
        if (rate == 12) {
            w.write(h.sampleRateHz / 1000, 8);
        } else if (rate == 13) {
            w.write(h.sampleRateHz, 16);
        } else if (rate == 14) {
            w.write(h.sampleRateHz / 10, 16);
        }
        byte[] body = w.toBytes();
        byte[] out = Arrays.copyOf(body, body.length + 1);
        out[body.length] = (byte) crc8(body, 0, body.length);
        return out;
    }

    private static Bits utf8(long value) {
        Bits w = new Bits();
        if (value < 0x80) {
            return w.write(value, 8);
        }
        int extra = value < 0x800 ? 1 : value < 0x10000 ? 2 : value < 0x200000 ? 3 : value < 0x4000000 ? 4 : value < 0x80000000L ? 5 : 6;
        int lead = (0xff00 >> (extra + 1)) & 0xff;
        w.write(lead | (value >>> (6 * extra)), 8);
        for (int i = extra - 1; i >= 0; i--) {
            w.write(0x80 | ((value >>> (6 * i)) & 0x3f), 8);
        }
        return w;
    }

    /** A whole frame: header, the subframes, zero padding to a byte, CRC-16. */
    public static byte[] frame(Header h, Bits... subframes) {
        return frame(header(h), subframes);
    }

    public static byte[] frame(byte[] header, Bits... subframes) {
        Bits body = new Bits();
        for (Bits s : subframes) {
            body.append(s);
        }
        body.align();
        byte[] b = body.toBytes();
        byte[] out = new byte[header.length + b.length + 2];
        System.arraycopy(header, 0, out, 0, header.length);
        System.arraycopy(b, 0, out, header.length, b.length);
        int crc = crc16(out, 0, out.length - 2);
        out[out.length - 2] = (byte) (crc >>> 8);
        out[out.length - 1] = (byte) crc;
        return out;
    }

    /** The marker and a STREAMINFO block (the last block) for the given values; sizes unknown, MD5 unset. */
    public static byte[] streamHeader(int minBlock, int maxBlock, int rate, int channels, int bits) {
        Bits w = new Bits();
        w.write('f', 8).write('L', 8).write('a', 8).write('C', 8);
        w.write(0x80, 8).write(34, 24);
        w.write(minBlock, 16).write(maxBlock, 16).write(0, 24).write(0, 24);
        w.write(rate, 20).write(channels - 1, 3).write(bits - 1, 5).write(0, 36);
        w.write(0, 64).write(0, 64);
        return w.toBytes();
    }
}
