package de.yaacc.multiroom.codec;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import de.yaacc.multiroom.codec.testing.FlacFrameWriter;
import de.yaacc.multiroom.codec.testing.FlacFrameWriter.Header;
import de.yaacc.multiroom.codec.testing.FlacFrameWriter.Residual;
import de.yaacc.multiroom.codec.testing.FlacTestFiles;
import de.yaacc.multiroom.codec.testing.HubFlacEncoder;
import de.yaacc.multiroom.engine.DecoderException;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;

/**
 * What the software FLAC decoder does with bad input: it takes it from a server, so a cut, flipped or invented chunk must be refused with the typed
 * exception (never another one, never a loop that does not end, never more work than the size of the chunk allows), the frames that are good must still
 * come out, and the bytes thrown away are counted.
 */
public class SoftwareFlacDecoderRobustnessTest {

    private static SoftwareFlacDecoder decoder(int channels, int bits, int maxFrames) throws Exception {
        return new SoftwareFlacDecoder(FlacStreamInfo.parse(FlacFrameWriter.streamHeader(16, 4608, 48000, channels, bits)), maxFrames);
    }

    private static int[] wave(int n, double amplitude, double step) {
        int[] s = new int[n];
        for (int i = 0; i < n; i++) {
            s[i] = (int) Math.round(amplitude * Math.sin(i * step) + 0.4 * amplitude * Math.sin(i * step * 3.1));
        }
        return s;
    }

    /** A frame with a linear predictor and escape coded partitions, so that a flipped bit lands in many kinds of field. */
    private static byte[] richFrame(int number) {
        int[] left = wave(128, 12000, 0.07);
        int[] right = wave(128, 7000, 0.11);
        Header h = new Header(128, 1, 16);
        h.number = number;
        return FlacFrameWriter.frame(h,
                FlacFrameWriter.lpc(new int[]{9, -4, 2}, 6, 3, left, 16, 0, Residual.best(1, 2)),
                FlacFrameWriter.fixed(3, right, 16, 1, Residual.best(0, 3)));
    }

    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            out.write(p, 0, p.length);
        }
        return out.toByteArray();
    }

    @Test
    public void every_single_bit_flip_of_a_valid_frame_is_refused() throws Exception {
        byte[] hub = new HubFlacEncoder(48000).encode(stereo(wave(96, 9000, 0.2), wave(96, 4000, 0.3)), 0, 96 * 4);
        byte[][] frames = {richFrame(0), hub};
        for (byte[] frame : frames) {
            for (int i = 0; i < frame.length; i++) {
                for (int bit = 0; bit < 8; bit++) {
                    byte[] bad = frame.clone();
                    bad[i] ^= (byte) (1 << bit);
                    SoftwareFlacDecoder d = decoder(2, 16, 65535);
                    try {
                        byte[] pcm = d.decode(bad);
                        fail("flipped bit " + bit + " of byte " + i + " was accepted and gave " + pcm.length + " bytes");
                    } catch (DecoderException expected) {
                        assertEquals(DecoderException.Reason.DECODE_FAILED, expected.getReason());
                    }
                    assertEquals("dropped", bad.length, d.droppedPartialBytes());
                }
            }
        }
    }

    private static byte[] stereo(int[] left, int[] right) {
        byte[] out = new byte[left.length * 4];
        for (int i = 0; i < left.length; i++) {
            out[4 * i] = (byte) left[i];
            out[4 * i + 1] = (byte) (left[i] >> 8);
            out[4 * i + 2] = (byte) right[i];
            out[4 * i + 3] = (byte) (right[i] >> 8);
        }
        return out;
    }

    @Test
    public void every_cut_of_a_valid_frame_is_refused_or_empty() throws Exception {
        byte[] frame = richFrame(0);
        for (int length = 0; length < frame.length; length++) {
            SoftwareFlacDecoder d = decoder(2, 16, 65535);
            try {
                byte[] pcm = d.decode(Arrays.copyOf(frame, length));
                assertEquals("only an empty chunk gives no error", 0, length);
                assertEquals(0, pcm.length);
            } catch (DecoderException expected) {
                assertEquals(DecoderException.Reason.DECODE_FAILED, expected.getReason());
            }
            assertEquals(length, d.droppedPartialBytes());
        }
    }

    @Test
    public void the_good_frames_around_a_bad_one_come_out_and_the_bad_bytes_are_counted() throws Exception {
        byte[] a = richFrame(0);
        byte[] b = richFrame(1);
        byte[] c = richFrame(2);
        byte[] badB = b.clone();
        badB[b.length / 2] ^= 0x10;
        SoftwareFlacDecoder d = decoder(2, 16, 65535);
        byte[] good = d.decode(join(a, c));
        d = decoder(2, 16, 65535);
        byte[] withBad = d.decode(join(a, badB, c));
        assertArrayEquals(good, withBad);
        assertEquals(b.length, d.droppedPartialBytes());
        // the same when the bad frame is first and when it is last
        d = decoder(2, 16, 65535);
        assertArrayEquals(good, d.decode(join(badB, a, c)));
        assertEquals(b.length, d.droppedPartialBytes());
        d = decoder(2, 16, 65535);
        assertArrayEquals(good, d.decode(join(a, c, badB)));
        assertEquals(b.length, d.droppedPartialBytes());
    }

    @Test
    public void garbage_before_between_and_after_frames_is_skipped_and_counted_even_when_it_holds_sync_codes() throws Exception {
        byte[] a = richFrame(0);
        byte[] c = richFrame(1);
        byte[] garbage = {0x00, (byte) 0xff, (byte) 0xf8, 0x00, 0x12, (byte) 0xff, (byte) 0xff, (byte) 0xf9, 0x77, (byte) 0xff, (byte) 0xf8, (byte) 0xc2, 0x04,
                0x00};
        SoftwareFlacDecoder d = decoder(2, 16, 65535);
        byte[] good = d.decode(join(a, c));
        d = decoder(2, 16, 65535);
        assertArrayEquals(good, d.decode(join(garbage, a, garbage, c, garbage)));
        assertEquals(3L * garbage.length, d.droppedPartialBytes());
    }

    @Test
    public void the_counter_adds_up_over_chunks_and_a_good_chunk_adds_nothing() throws Exception {
        SoftwareFlacDecoder d = decoder(2, 16, 65535);
        byte[] a = richFrame(0);
        d.decode(a);
        assertEquals(0, d.droppedPartialBytes());
        byte[] bad = a.clone();
        bad[20] ^= 1;
        for (int i = 1; i <= 3; i++) {
            try {
                d.decode(bad);
                fail();
            } catch (DecoderException expected) {
                assertEquals((long) i * bad.length, d.droppedPartialBytes());
            }
        }
    }

    @Test
    public void random_bytes_never_throw_anything_but_the_typed_exception() throws Exception {
        Random random = new Random(1234);
        long start = System.nanoTime();
        int accepted = 0;
        for (int run = 0; run < 40000; run++) {
            byte[] chunk = new byte[random.nextInt(400)];
            random.nextBytes(chunk);
            if (run % 3 == 0 && chunk.length > 4) { // a plausible start
                chunk[0] = (byte) 0xff;
                chunk[1] = (byte) 0xf8;
            }
            SoftwareFlacDecoder d = decoder(1 + random.nextInt(2), run % 2 == 0 ? 16 : 24, 65535);
            try {
                if (d.decode(chunk).length > 0) {
                    accepted++;
                }
            } catch (DecoderException expected) {
                // the typed exception is the expected answer
            }
        }
        assertTrue("random bytes should practically never pass the two checksums, " + accepted, accepted <= 2);
        assertTrue("time " + (System.nanoTime() - start) / 1_000_000 + " ms", System.nanoTime() - start < 60_000_000_000L);
    }

    @Test
    public void a_valid_header_with_a_random_body_is_taken_apart_without_other_exceptions() throws Exception {
        Random random = new Random(99);
        long start = System.nanoTime();
        for (int run = 0; run < 60000; run++) {
            int channelCode = run % 11; // channels 1 to 8 and the three stereo assignments
            int channels = channelCode < 8 ? channelCode + 1 : 2;
            int bits = run % 2 == 0 ? 16 : 24;
            int block = new int[]{1, 16, 100, 192, 576, 1152, 4608, 5000}[random.nextInt(8)];
            Header h = new Header(block, channelCode, bits);
            byte[] header = FlacFrameWriter.header(h);
            byte[] body = new byte[random.nextInt(600)];
            random.nextBytes(body);
            if (run % 4 == 0) { // bytes that say a lot of zeros, so that long unary runs and the escape codes are tried
                for (int i = 0; i < body.length; i++) {
                    body[i] = (byte) (random.nextInt(4) == 0 ? random.nextInt(256) : 0);
                }
            }
            SoftwareFlacDecoder d = decoder(channels, bits, 65535);
            byte[] chunk = join(header, body);
            try {
                d.decodeFrame(chunk, 0, chunk.length);
            } catch (SoftwareFlacDecoder.Corrupt expected) {
                // a refusal is the normal answer
            }
        }
        assertTrue("time " + (System.nanoTime() - start) / 1_000_000 + " ms", System.nanoTime() - start < 60_000_000_000L);
    }

    @Test
    public void a_frame_larger_than_the_chunk_limit_is_refused_before_anything_large_is_made() throws Exception {
        SoftwareFlacDecoder d = decoder(2, 16, 100);
        Header h = new Header(65535, 1, 16);
        byte[] frame = FlacFrameWriter.frame(h, FlacFrameWriter.constant(1, 16, 0), FlacFrameWriter.constant(1, 16, 0));
        try {
            d.decodeFrame(frame, 0, frame.length);
            fail();
        } catch (SoftwareFlacDecoder.Corrupt expected) {
            assertEquals(SoftwareFlacDecoder.Fault.OVERSIZED, expected.fault());
        }
    }

    @Test
    public void a_crafted_chunk_of_many_headers_over_endless_unary_runs_costs_work_in_proportion_to_its_size() throws Exception {
        // every 17 bytes: a valid header of a 65535 sample 8 channel frame, then a byte for a fixed subframe and zeros that make a unary run:
        // each candidate would read on for a long way
        Header h = new Header(65535, 7, 16);
        byte[] header = FlacFrameWriter.header(h);
        ByteArrayOutputStream chunk = new ByteArrayOutputStream();
        for (int i = 0; i < 40000; i++) {
            chunk.write(header, 0, header.length);
            chunk.write(0x10); // subframe: fixed order 0, no wasted bits
            chunk.write(0x00); // residual method 0, partition order 0, ... zeros
        }
        byte[] data = chunk.toByteArray();
        SoftwareFlacDecoder d = decoder(8, 16, 65535);
        long start = System.nanoTime();
        try {
            d.decode(data);
            fail("no frame in this");
        } catch (DecoderException expected) {
            assertEquals(DecoderException.Reason.DECODE_FAILED, expected.getReason());
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertTrue("took " + ms + " ms for " + data.length + " bytes", ms < 5000);
        assertEquals(data.length, d.droppedPartialBytes());
    }

    @Test
    public void a_chunk_of_the_largest_allowed_frames_of_zeros_does_not_run_away() throws Exception {
        byte[] zeros = new byte[2_000_000];
        SoftwareFlacDecoder d = decoder(2, 16, 65535);
        long start = System.nanoTime();
        try {
            d.decode(zeros);
            fail();
        } catch (DecoderException expected) {
            assertEquals(DecoderException.Reason.DECODE_FAILED, expected.getReason());
        }
        assertTrue((System.nanoTime() - start) / 1_000_000 < 5000);
        byte[] ones = new byte[2_000_000];
        Arrays.fill(ones, (byte) 0xff);
        try {
            d.decode(ones);
            fail();
        } catch (DecoderException expected) {
            assertEquals(DecoderException.Reason.DECODE_FAILED, expected.getReason());
        }
    }

    @Test
    public void the_decoder_is_still_good_after_every_kind_of_bad_input() throws Exception {
        SoftwareFlacDecoder d = decoder(2, 16, 65535);
        byte[] a = richFrame(0);
        byte[] expected = d.decode(a);
        Random random = new Random(5);
        for (int i = 0; i < 200; i++) {
            byte[] bad = new byte[random.nextInt(300)];
            random.nextBytes(bad);
            try {
                d.decode(bad);
            } catch (DecoderException ignored) {
                // expected
            }
            assertArrayEquals(expected, d.decode(a));
        }
        FlacTestFiles.names();
    }
}
