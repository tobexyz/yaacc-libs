package de.yaacc.multiroom.codec.testing;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** <b>Test helper:</b> the FLAC fixture files of {@code src/test/resources/flac} (see {@code fixtures/make_fixtures.py}) and small helpers on them. */
public final class FlacTestFiles {

    private FlacTestFiles() {
    }

    /** The names of the fixtures, without the extension, sorted. */
    public static List<String> names() {
        try {
            File dir = new File(FlacTestFiles.class.getResource("/flac/").toURI());
            List<String> names = new ArrayList<String>();
            for (String file : dir.list()) {
                if (file.endsWith(".flac")) {
                    names.add(file.substring(0, file.length() - 5));
                }
            }
            java.util.Collections.sort(names);
            return names;
        } catch (URISyntaxException e) {
            throw new IllegalStateException(e);
        }
    }

    public static byte[] read(String name) {
        try (InputStream in = FlacTestFiles.class.getResourceAsStream("/flac/" + name + ".flac")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Where the first frame starts: after the marker and the chain of metadata blocks. */
    public static int firstFrame(byte[] file) {
        int pos = 4;
        boolean last = false;
        while (!last) {
            last = (file[pos] & 0x80) != 0;
            int length = ((file[pos + 1] & 0xff) << 16) | ((file[pos + 2] & 0xff) << 8) | (file[pos + 3] & 0xff);
            pos += 4 + length;
        }
        return pos;
    }

    /** The marker and the metadata blocks. */
    public static byte[] header(byte[] file) {
        return Arrays.copyOf(file, firstFrame(file));
    }

    /** The MD5 of the samples, as STREAMINFO of the first block holds it (the block starts at 8 and has 34 bytes). */
    public static byte[] md5(byte[] file) {
        return Arrays.copyOfRange(file, 8 + 18, 8 + 34);
    }

    /** The samples of the interleaved ints as the bytes that the MD5 of STREAMINFO is made over: little endian, at the width of the stream. */
    public static byte[] nativeBytes(int[] samples, int count, int bits) {
        int width = bits / 8;
        byte[] out = new byte[count * width];
        for (int i = 0; i < count; i++) {
            for (int b = 0; b < width; b++) {
                out[i * width + b] = (byte) (samples[i] >> (8 * b));
            }
        }
        return out;
    }

    /** What the player outputs for a sample: 16 bit as it is, 24 bit rounded to the top 16 bits and clipped. */
    public static short to16(int sample, int bits) {
        if (bits == 16) {
            return (short) sample;
        }
        return (short) Math.max(-32768, Math.min(32767, (sample + 128) >> 8));
    }

    public static short[] shorts(byte[] pcm16) {
        short[] out = new short[pcm16.length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (short) ((pcm16[2 * i] & 0xff) | (pcm16[2 * i + 1] << 8));
        }
        return out;
    }
}
