package de.yaacc.multiroom.codec;

import static de.yaacc.multiroom.codec.testing.FlacFrameWriter.Residual;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import de.yaacc.multiroom.codec.testing.FlacFrameWriter;
import de.yaacc.multiroom.codec.testing.FlacFrameWriter.Bits;
import de.yaacc.multiroom.codec.testing.FlacFrameWriter.Header;
import de.yaacc.multiroom.codec.testing.FlacTestFiles;
import de.yaacc.multiroom.codec.testing.HubFlacEncoder;
import de.yaacc.multiroom.engine.DecoderException;
import java.util.Arrays;
import java.util.Random;
import org.junit.Test;

/**
 * The format rules of the software FLAC decoder with frames written bit by bit ({@link FlacFrameWriter}): every kind of subframe, every Rice form, wasted
 * bits, every stereo assignment, the header forms, 16 and 24 bit, the integer and the wide path of the predictor; and the round trip with the encoder of
 * the hub. The files of ffmpeg are in {@link SoftwareFlacDecoderFixturesTest}, bad input in {@link SoftwareFlacDecoderRobustnessTest}.
 */
public class SoftwareFlacDecoderTest {

    private static SoftwareFlacDecoder decoder(int rate, int channels, int bits) {
        try {
            return new SoftwareFlacDecoder(FlacStreamInfo.parse(FlacFrameWriter.streamHeader(16, 4608, rate, channels, bits)), 65535);
        } catch (StreamFormatException e) {
            throw new AssertionError(e);
        }
    }

    /** Decodes one frame through the core and returns the samples (interleaved, at the width of the stream). */
    private static int[] core(SoftwareFlacDecoder d, byte[] frame) throws Exception {
        int used = d.decodeFrame(frame, 0, frame.length);
        assertEquals("the whole frame is used", frame.length, used);
        return Arrays.copyOf(d.samples(), d.blockSize() * d.channels());
    }

    private static int[] wave(int n, double amplitude, double step) {
        int[] s = new int[n];
        for (int i = 0; i < n; i++) {
            s[i] = (int) Math.round(amplitude * Math.sin(i * step) + 0.5 * amplitude * Math.sin(i * step * 2.7));
        }
        return s;
    }

    private static int[] interleave(int[]... channels) {
        int[] out = new int[channels[0].length * channels.length];
        for (int i = 0; i < channels[0].length; i++) {
            for (int c = 0; c < channels.length; c++) {
                out[i * channels.length + c] = channels[c][i];
            }
        }
        return out;
    }

    private static Header header(int blockSize, int channelCode, int bits) {
        return new Header(blockSize, channelCode, bits);
    }

    private static Residual rice() {
        return Residual.best(0, 0);
    }

    // ---- the contract of the FrameDecoder -------------------------------------------------------------------------------------------------------

    @Test
    public void it_is_made_from_the_codec_header_of_a_flac_stream() throws Exception {
        CodecHeader header = CodecHeader.of(Codec.FLAC, FlacFrameWriter.streamHeader(16, 4608, 44100, 2, 16));
        FrameDecoder d = SoftwareFlacDecoder.create(header, 4096);
        int[] left = wave(64, 8000, 0.1);
        byte[] frame = FlacFrameWriter.frame(header(64, 1, 16), FlacFrameWriter.verbatim(left, 16, 0), FlacFrameWriter.verbatim(left, 16, 0));
        short[] pcm = FlacTestFiles.shorts(d.decode(frame));
        assertEquals(128, pcm.length);
        assertEquals((short) left[5], pcm[10]);
        assertEquals((short) left[5], pcm[11]);
    }

    @Test
    public void an_empty_chunk_gives_no_audio_and_costs_nothing() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 2, 16);
        assertEquals(0, d.decode(new byte[0]).length);
        assertEquals(0, d.droppedPartialBytes());
    }

    @Test
    public void a_closed_decoder_refuses_and_closing_twice_is_safe() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 1, 16);
        d.close();
        d.close();
        try {
            d.decode(new byte[10]);
            fail("closed");
        } catch (DecoderException e) {
            assertEquals(DecoderException.Reason.DECODE_FAILED, e.getReason());
        }
    }

    @Test
    public void a_reset_forgets_nothing_that_matters_because_frames_stand_alone() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 1, 16);
        int[] s = wave(32, 3000, 0.2);
        byte[] frame = FlacFrameWriter.frame(header(32, 0, 16), FlacFrameWriter.verbatim(s, 16, 0));
        byte[] first = d.decode(frame);
        d.reset();
        assertArrayEquals(first, d.decode(frame));
    }

    // ---- the round trip with the hub's encoder -------------------------------------------------------------------------------------------------

    private static byte[] pcm16(int[] left, int[] right) {
        byte[] out = new byte[left.length * 4];
        for (int i = 0; i < left.length; i++) {
            out[4 * i] = (byte) left[i];
            out[4 * i + 1] = (byte) (left[i] >> 8);
            out[4 * i + 2] = (byte) right[i];
            out[4 * i + 3] = (byte) (right[i] >> 8);
        }
        return out;
    }

    private void roundTrip(int blockFrames, int[] left, int[] right) throws Exception {
        HubFlacEncoder encoder = new HubFlacEncoder(48000);
        SoftwareFlacDecoder d = new SoftwareFlacDecoder(FlacStreamInfo.parse(HubFlacEncoder.streamHeader(48000, blockFrames)), 65535);
        for (int start = 0; start + blockFrames <= left.length; start += blockFrames) {
            byte[] pcm = pcm16(Arrays.copyOfRange(left, start, start + blockFrames), Arrays.copyOfRange(right, start, start + blockFrames));
            byte[] chunk = encoder.encode(pcm, 0, pcm.length);
            assertArrayEquals("block at " + start + " of " + blockFrames, pcm, d.decode(chunk));
        }
        assertEquals(0, d.droppedPartialBytes());
    }

    @Test
    public void the_hub_encoder_round_trips_noise_tones_silence_and_extremes_at_many_block_sizes() throws Exception {
        Random random = new Random(42);
        for (int block : new int[]{16, 17, 192, 960, 1152, 2400, 4096, 4608, 20000, 65535}) {
            int n = block * 3;
            int[] left = new int[n];
            int[] right = new int[n];
            for (int i = 0; i < n; i++) { // noise
                left[i] = random.nextInt(65536) - 32768;
                right[i] = random.nextInt(65536) - 32768;
            }
            roundTrip(block, left, right);
            left = wave(n, 20000, 0.07);
            right = wave(n, 9000, 0.033); // tones
            roundTrip(block, left, right);
            roundTrip(block, new int[n], new int[n]); // silence
            for (int i = 0; i < n; i++) { // full scale, both signs, and the maximum difference of the two channels
                left[i] = (i / 5) % 2 == 0 ? 32767 : -32768;
                right[i] = (i / 5) % 2 == 0 ? -32768 : 32767;
            }
            roundTrip(block, left, right);
            for (int i = 0; i < n; i++) { // equal channels: the side channel is zero
                right[i] = left[i];
            }
            roundTrip(block, left, right);
        }
    }

    @Test
    public void the_hub_encoder_round_trips_many_random_short_blocks() throws Exception {
        Random random = new Random(7);
        for (int round = 0; round < 300; round++) {
            int block = 16 + random.nextInt(300);
            int amp = 1 << random.nextInt(16);
            int[] left = new int[block * 2];
            int[] right = new int[block * 2];
            for (int i = 0; i < left.length; i++) {
                left[i] = Math.max(-32768, Math.min(32767, random.nextInt(2 * amp + 1) - amp + (round % 3 == 0 ? i * 3 : 0)));
                right[i] = round % 2 == 0 ? left[i] + random.nextInt(5) - 2 : random.nextInt(2 * amp + 1) - amp;
                right[i] = Math.max(-32768, Math.min(32767, right[i]));
            }
            roundTrip(block, left, right);
        }
    }

    // ---- subframes, every kind -----------------------------------------------------------------------------------------------------------------

    @Test
    public void a_constant_subframe_fills_the_block_with_its_value() throws Exception {
        byte[] frame = FlacFrameWriter.frame(header(20, 1, 16), FlacFrameWriter.constant(-1234, 16, 0), FlacFrameWriter.constant(32767, 16, 0));
        int[] out = core(decoder(48000, 2, 16), frame);
        for (int i = 0; i < 20; i++) {
            assertEquals(-1234, out[2 * i]);
            assertEquals(32767, out[2 * i + 1]);
        }
    }

    @Test
    public void a_verbatim_subframe_is_the_samples() throws Exception {
        int[] s = wave(50, 20000, 0.31);
        byte[] frame = FlacFrameWriter.frame(header(50, 0, 16), FlacFrameWriter.verbatim(s, 16, 0));
        assertArrayEquals(s, core(decoder(48000, 1, 16), frame));
    }

    @Test
    public void every_fixed_predictor_order_restores_the_samples() throws Exception {
        for (int order = 0; order <= 4; order++) {
            for (int bits : new int[]{16, 24}) {
                int[] s = wave(128, bits == 16 ? 20000 : 5000000, 0.13);
                for (Residual res : new Residual[]{Residual.best(0, 0), Residual.best(1, 2), Residual.best(0, 3)}) {
                    byte[] frame = FlacFrameWriter.frame(header(128, 0, bits), FlacFrameWriter.fixed(order, s, bits, 0, res));
                    assertArrayEquals("order " + order + " " + bits + " bit", s, core(decoder(48000, 1, bits), frame));
                }
            }
        }
    }

    @Test
    public void a_linear_predictor_restores_the_samples_for_orders_and_shifts() throws Exception {
        int[][] coefficients = {
                {1}, {2, -1}, {3, -3, 1}, {4, -6, 4, -1}, {17, -9, 3, 5, -7, 2, 1, -1}, {100, -50, 25, -12, 6, -3, 2, -1, 1, 0, 0, 1},
                {7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, 7, -200}
        };
        int[] shifts = {0, 1, 3, 5, 9, 12, 15};
        int[] s = wave(200, 15000, 0.21);
        int run = 0;
        for (int[] c : coefficients) {
            for (int shift : shifts) {
                byte[] frame = FlacFrameWriter.frame(header(200, 0, 16), FlacFrameWriter.lpc(c, 12, shift, s, 16, 0, rice()));
                assertArrayEquals("order " + c.length + " shift " + shift, s, core(decoder(48000, 1, 16), frame));
                run++;
            }
        }
        assertEquals(coefficients.length * shifts.length, run);
    }

    @Test
    public void the_integer_and_the_wide_path_of_the_predictor_agree_with_the_spec_for_large_coefficients_and_samples() throws Exception {
        // 24 bit samples with 15 bit coefficients at order 8 need more than 32 bits of accumulator: the wide path
        int[] s = new int[300];
        for (int i = 0; i < s.length; i++) {
            s[i] = (int) Math.round(8000000 * Math.sin(i * 0.09)) + (i % 7 == 0 ? 300000 : 0);
        }
        int[] c = {16000, -9000, 7000, -5000, 3000, -2000, 1000, -500};
        byte[] frame = FlacFrameWriter.frame(header(300, 0, 24), FlacFrameWriter.lpc(c, 15, 12, s, 24, 0, rice()));
        assertArrayEquals(s, core(decoder(48000, 1, 24), frame));
        // 16 bit, small coefficients, order 2: the integer path
        int[] t = wave(300, 20000, 0.05);
        frame = FlacFrameWriter.frame(header(300, 0, 16), FlacFrameWriter.lpc(new int[]{3, -2}, 4, 1, t, 16, 0, rice()));
        assertArrayEquals(t, core(decoder(48000, 1, 16), frame));
        // 16 bit at the edge of the integer path: 16 + 11 + 4 = 31 bits; and just beyond it, 16 + 14 + 4 = 34 bits
        int[] c11 = {1000, -900, 800, -700, 600, -500, 400, -300, 200, -100, 100, -50};
        frame = FlacFrameWriter.frame(header(300, 0, 16), FlacFrameWriter.lpc(c11, 11, 10, t, 16, 0, rice()));
        assertArrayEquals(t, core(decoder(48000, 1, 16), frame));
        int[] c14 = {8000, -7000, 6000, -5000, 4000, -3000, 2000, -1000, 800, -600, 400, -200};
        frame = FlacFrameWriter.frame(header(300, 0, 16), FlacFrameWriter.lpc(c14, 15, 13, t, 16, 0, rice()));
        assertArrayEquals(t, core(decoder(48000, 1, 16), frame));
    }

    @Test
    public void a_predictor_of_the_highest_precision_with_extreme_samples_does_not_lose_bits() throws Exception {
        int[] s = new int[64];
        for (int i = 0; i < s.length; i++) {
            s[i] = (i / 3) % 2 == 0 ? 32767 : -32768;
        }
        byte[] frame = FlacFrameWriter.frame(header(64, 0, 16), FlacFrameWriter.lpc(new int[]{16383, 16383}, 15, 14, s, 16, 0, Residual.best(1, 0)));
        assertArrayEquals(s, core(decoder(48000, 1, 16), frame));
    }

    @Test
    public void residuals_of_the_whole_32_bit_range_decode_through_the_wide_rice_path() throws Exception {
        // a coefficient that overshoots by far: the residual wraps modulo 2^32 and takes all 32 bits, as the decoder's own sum wraps too
        int[] s = new int[40];
        for (int i = 0; i < s.length; i++) {
            s[i] = (i % 2 == 0 ? 1 : -1) * (8000000 - 37 * i);
        }
        byte[] frame = FlacFrameWriter.frame(header(40, 0, 24), FlacFrameWriter.lpc(new int[]{16383}, 15, 0, s, 24, 0, Residual.best(1, 0)));
        assertArrayEquals(s, core(decoder(48000, 1, 24), frame));
    }

    @Test
    public void a_residual_beyond_32_bits_is_refused() throws Exception {
        // type 8 (fixed order 0), method 1, partition order 0, parameter 30, then a unary part of 4: 4 << 30 does not fit
        Bits sub = new Bits();
        sub.bit(0).write(8, 6).bit(0).write(1, 2).write(0, 4).write(30, 5).unary(4).write(0, 30).write(0, 64);
        expectFault(decoder(48000, 1, 16), FlacFrameWriter.frame(header(16, 0, 16), sub), SoftwareFlacDecoder.Fault.RESIDUAL);
    }

    @Test
    public void the_sum_of_a_predictor_that_needs_all_32_bits_and_one_more_is_not_lost() throws Exception {
        // 4 coefficients of -16384 (15 bits) times samples of -32768 (16 bits): the sum is exactly 2^31, which an int cannot hold
        int[] s = new int[32];
        Arrays.fill(s, -32768);
        byte[] frame = FlacFrameWriter.frame(header(32, 0, 16),
                FlacFrameWriter.lpc(new int[]{-16384, -16384, -16384, -16384}, 15, 15, s, 16, 0, rice()));
        assertArrayEquals(s, core(decoder(48000, 1, 16), frame));
    }

    // ---- wasted bits ---------------------------------------------------------------------------------------------------------------------------

    @Test
    public void wasted_bits_are_shifted_back_in_every_kind_of_subframe() throws Exception {
        for (int wasted : new int[]{1, 3, 8, 12}) {
            int[] stored = wave(40, Math.max(1, ((1 << (15 - wasted)) - 1) / 1.6), 0.4); // what fits the 16 - wasted bits that are left
            int[] expected = new int[stored.length];
            for (int i = 0; i < stored.length; i++) {
                expected[i] = stored[i] << wasted;
            }
            SoftwareFlacDecoder d = decoder(48000, 1, 16);
            assertArrayEquals("verbatim", expected, core(d, FlacFrameWriter.frame(header(40, 0, 16), FlacFrameWriter.verbatim(stored, 16, wasted))));
            assertArrayEquals("fixed", expected, core(d, FlacFrameWriter.frame(header(40, 0, 16), FlacFrameWriter.fixed(2, stored, 16, wasted, rice()))));
            assertArrayEquals("lpc", expected, core(d, FlacFrameWriter.frame(header(40, 0, 16),
                    FlacFrameWriter.lpc(new int[]{2, -1}, 5, 0, stored, 16, wasted, rice()))));
            int[] constant = core(d, FlacFrameWriter.frame(header(40, 0, 16), FlacFrameWriter.constant(5, 16, wasted)));
            assertEquals(5 << wasted, constant[0]);
            assertEquals(5 << wasted, constant[39]);
        }
    }

    @Test
    public void a_wasted_bits_count_that_leaves_no_bits_is_refused() throws Exception {
        // 16 bit samples with 16 wasted bits: the subframe would have 0 bits
        byte[] frame = FlacFrameWriter.frame(header(16, 0, 16), FlacFrameWriter.constant(0, 16, 16));
        try {
            decoder(48000, 1, 16).decodeFrame(frame, 0, frame.length);
            fail("a subframe without bits");
        } catch (SoftwareFlacDecoder.Corrupt expected) {
            assertEquals(SoftwareFlacDecoder.Fault.SUBFRAME, expected.fault());
        }
    }

    // ---- Rice residual forms -------------------------------------------------------------------------------------------------------------------

    @Test
    public void both_rice_methods_every_partition_order_and_the_escape_code_decode() throws Exception {
        int[] s = wave(256, 12000, 0.17);
        int n = 0;
        for (int method = 0; method <= 1; method++) {
            for (int order = 0; order <= 6; order++) {
                int[] expected = s;
                byte[] frame = FlacFrameWriter.frame(header(256, 0, 16), FlacFrameWriter.fixed(2, s, 16, 0, Residual.best(method, order)));
                assertArrayEquals("method " + method + " order " + order, expected, core(decoder(48000, 1, 16), frame));
                n++;
            }
        }
        assertEquals(14, n);
    }

    @Test
    public void a_five_bit_rice_parameter_above_14_is_used() throws Exception {
        int[] s = new int[64];
        Random random = new Random(3);
        for (int i = 0; i < s.length; i++) {
            s[i] = (random.nextInt(2) == 0 ? 1 : -1) * (1 << 22) + random.nextInt(1 << 20);
        }
        byte[] frame = FlacFrameWriter.frame(header(64, 0, 24), FlacFrameWriter.fixed(1, s, 24, 0,
                Residual.explicit(1, 0, new int[]{20}, null)));
        assertArrayEquals(s, core(decoder(48000, 1, 24), frame));
    }

    @Test
    public void an_escape_coded_partition_carries_raw_residuals_of_its_own_width_and_may_be_empty_of_bits() throws Exception {
        int[] s = wave(64, 100, 0.3); // small differences
        // method 0, 4 partitions of 16 samples (the first has 2 less because of order 2): rice, escape of 9 bits, rice, escape of 0 bits is wrong for non
        // constant data, so the data of the last partition is made constant after the predictor: use order 0 and a constant tail
        int[] t = new int[64];
        for (int i = 0; i < 48; i++) {
            t[i] = s[i];
        }
        // the last partition (samples 48 to 63) is all zero: an escape with 0 bits per sample
        byte[] frame = FlacFrameWriter.frame(header(64, 0, 16), FlacFrameWriter.fixed(0, t, 16, 0,
                Residual.explicit(0, 2, new int[]{5, -1, 4, -1}, new int[]{0, 9, 0, 0})));
        assertArrayEquals(t, core(decoder(48000, 1, 16), frame));
        frame = FlacFrameWriter.frame(header(64, 0, 16), FlacFrameWriter.fixed(0, t, 16, 0,
                Residual.explicit(1, 2, new int[]{5, -1, 4, -1}, new int[]{0, 9, 0, 0})));
        assertArrayEquals(t, core(decoder(48000, 1, 16), frame));
        // the escape in the first partition, where the predictor order takes samples off the count
        frame = FlacFrameWriter.frame(header(64, 0, 16), FlacFrameWriter.fixed(2, s, 16, 0,
                Residual.explicit(0, 1, new int[]{-1, 3}, new int[]{12, 0})));
        // a residual of 12 bits holds the raw second differences of the data; the second half is encoded with parameter 3
        int[] decoded = core(decoder(48000, 1, 16), frame);
        assertEquals(64, decoded.length);
        assertEquals(s[0], decoded[0]);
        assertEquals(s[1], decoded[1]);
    }

    @Test
    public void an_escape_of_one_bit_and_of_31_bits_per_sample_is_read_signed() throws Exception {
        int[] one = new int[32];
        for (int i = 0; i < one.length; i++) {
            one[i] = (i % 3 == 0) ? -1 : 0; // one signed bit holds -1 and 0
        }
        byte[] frame = FlacFrameWriter.frame(header(32, 0, 16), FlacFrameWriter.fixed(0, one, 16, 0,
                Residual.explicit(0, 0, new int[]{-1}, new int[]{1})));
        assertArrayEquals(one, core(decoder(48000, 1, 16), frame));
        int[] wide = new int[16];
        for (int i = 0; i < wide.length; i++) {
            wide[i] = (i % 2 == 0 ? 1 : -1) * (8000000 - 1000 * i);
        }
        frame = FlacFrameWriter.frame(header(16, 0, 24), FlacFrameWriter.fixed(0, wide, 24, 0, Residual.explicit(1, 0, new int[]{-1}, new int[]{31})));
        assertArrayEquals(wide, core(decoder(48000, 1, 24), frame));
    }

    @Test
    public void samples_that_leave_the_24_bit_range_are_clipped_not_wrapped() throws Exception {
        // a predictor can restore a value beyond 24 bit (a bad encoder): the output is clipped to the 16 bit range in both directions
        int[] s = {0, 9000000, -9000000, 8388607, -8388608, -8388800, 8388990};
        byte[] frame = FlacFrameWriter.frame(header(7, 0, 24), FlacFrameWriter.fixed(1, s, 24, 0, rice()));
        short[] out = FlacTestFiles.shorts(decoder(48000, 1, 24).decode(frame));
        assertArrayEquals(new short[]{0, 32767, -32768, 32767, -32768, -32768, 32767}, out);
    }

    @Test
    public void a_partition_order_that_does_not_divide_the_block_is_refused() throws Exception {
        // block of 100 with 8 partitions (100 is not divisible by 8)
        int[] s = wave(100, 1000, 0.2);
        byte[] frame = FlacFrameWriter.frame(header(100, 0, 16), FlacFrameWriter.fixed(1, s, 16, 0, Residual.best(0, 3)));
        try {
            decoder(48000, 1, 16).decodeFrame(frame, 0, frame.length);
            fail("indivisible block");
        } catch (SoftwareFlacDecoder.Corrupt expected) {
            assertEquals(SoftwareFlacDecoder.Fault.RESIDUAL, expected.fault());
        }
    }

    // ---- stereo assignments --------------------------------------------------------------------------------------------------------------------

    @Test
    public void independent_channels_are_decoded_in_order_for_every_count() throws Exception {
        for (int channels = 1; channels <= 8; channels++) {
            Bits[] subs = new Bits[channels];
            int[][] data = new int[channels][];
            for (int c = 0; c < channels; c++) {
                data[c] = wave(24, 1000 * (c + 1), 0.1 + 0.05 * c);
                subs[c] = FlacFrameWriter.verbatim(data[c], 16, 0);
            }
            byte[] frame = FlacFrameWriter.frame(header(24, channels - 1, 16), subs);
            assertArrayEquals("channels " + channels, interleave(data), core(decoder(48000, channels, 16), frame));
        }
    }

    @Test
    public void left_side_right_side_and_mid_side_restore_the_channels_including_the_odd_sample_bit() throws Exception {
        for (int bits : new int[]{16, 24}) {
            int[] left = wave(60, bits == 16 ? 20000 : 4000000, 0.2);
            int[] right = wave(60, bits == 16 ? 15000 : 3000000, 0.27);
            left[3] = right[3] + 1; // an odd side
            left[4] = right[4] - 1;
            left[5] = right[5]; // a zero side
            int[] side = new int[60];
            int[] mid = new int[60];
            for (int i = 0; i < 60; i++) {
                side[i] = left[i] - right[i];
                mid[i] = (left[i] + right[i]) >> 1;
            }
            SoftwareFlacDecoder d = decoder(48000, 2, bits);
            byte[] frame = FlacFrameWriter.frame(header(60, 8, bits), FlacFrameWriter.verbatim(left, bits, 0), FlacFrameWriter.verbatim(side, bits + 1, 0));
            assertArrayEquals("left/side " + bits, interleave(left, right), core(d, frame));
            frame = FlacFrameWriter.frame(header(60, 9, bits), FlacFrameWriter.verbatim(side, bits + 1, 0), FlacFrameWriter.verbatim(right, bits, 0));
            assertArrayEquals("side/right " + bits, interleave(left, right), core(d, frame));
            frame = FlacFrameWriter.frame(header(60, 10, bits), FlacFrameWriter.verbatim(mid, bits, 0), FlacFrameWriter.verbatim(side, bits + 1, 0));
            assertArrayEquals("mid/side " + bits, interleave(left, right), core(d, frame));
        }
    }

    @Test
    public void a_side_channel_of_full_range_keeps_its_extra_bit() throws Exception {
        int[] left = new int[40];
        int[] right = new int[40];
        for (int i = 0; i < 40; i++) {
            left[i] = i % 2 == 0 ? 32767 : -32768;
            right[i] = i % 2 == 0 ? -32768 : 32767;
        }
        int[] side = new int[40];
        int[] mid = new int[40];
        for (int i = 0; i < 40; i++) {
            side[i] = left[i] - right[i]; // 65535 or -65535: 17 bits
            mid[i] = (left[i] + right[i]) >> 1;
        }
        byte[] frame = FlacFrameWriter.frame(header(40, 10, 16), FlacFrameWriter.verbatim(mid, 16, 0), FlacFrameWriter.verbatim(side, 17, 0));
        assertArrayEquals(interleave(left, right), core(decoder(48000, 2, 16), frame));
    }

    @Test
    public void a_side_channel_with_wasted_bits_is_restored_before_the_stereo_math() throws Exception {
        int[] left = {100, 200, 300, 400, 500, 600, 700, 800, 900, 1000, 1100, 1200, 1300, 1400, 1500, 1600};
        int[] right = {60, 160, 260, 360, 460, 560, 660, 760, 860, 960, 1060, 1160, 1260, 1360, 1460, 1560};
        int[] side = new int[16];
        for (int i = 0; i < 16; i++) {
            side[i] = left[i] - right[i]; // 40 each: three wasted bits
        }
        int[] storedSide = new int[16];
        Arrays.fill(storedSide, 5);
        byte[] frame = FlacFrameWriter.frame(header(16, 8, 16), FlacFrameWriter.verbatim(left, 16, 0), FlacFrameWriter.verbatim(storedSide, 17, 3));
        assertArrayEquals(interleave(left, right), core(decoder(48000, 2, 16), frame));
        assertEquals(40, side[0]);
    }

    // ---- the frame header ----------------------------------------------------------------------------------------------------------------------

    @Test
    public void every_block_size_code_and_the_two_uncommon_forms_give_their_size() throws Exception {
        int[] sizes = {16, 100, 192, 256, 257, 576, 1000, 1152, 2304, 4096, 4608, 5000};
        for (int size : sizes) {
            int[] s = wave(size, 5000, 0.05);
            byte[] frame = FlacFrameWriter.frame(header(size, 0, 16), FlacFrameWriter.fixed(1, s, 16, 0, rice()));
            SoftwareFlacDecoder d = decoder(48000, 1, 16);
            assertArrayEquals("size " + size, s, core(d, frame));
            assertEquals(size, d.blockSize());
        }
        for (int size : new int[]{512, 1024, 2048, 8192, 16384, 32768}) { // the larger sizes at a constant signal
            SoftwareFlacDecoder d = decoder(48000, 1, 16);
            byte[] frame = FlacFrameWriter.frame(header(size, 0, 16), FlacFrameWriter.constant(9, 16, 0));
            assertEquals(size, core(d, frame).length);
            assertEquals(size, d.blockSize());
        }
    }

    @Test
    public void a_block_of_one_sample_and_of_the_largest_size_are_decoded() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 1, 16);
        assertArrayEquals(new int[]{-7}, core(d, FlacFrameWriter.frame(header(1, 0, 16), FlacFrameWriter.constant(-7, 16, 0))));
        int[] big = core(d, FlacFrameWriter.frame(header(65535, 0, 16), FlacFrameWriter.constant(3, 16, 0)));
        assertEquals(65535, big.length);
        assertEquals(3, big[65534]);
    }

    @Test
    public void the_frame_number_is_read_in_every_length_of_the_utf_8_like_coding_and_a_variable_block_size_counts_samples() throws Exception {
        long[] numbers = {0, 1, 127, 128, 2047, 2048, 65535, 65536, 2097151, 2097152, 67108863, 67108864, 2147483647L, 2147483648L, 68719476735L};
        for (long number : numbers) {
            for (boolean variable : new boolean[]{false, true}) {
                if (!variable && number > 2147483647L) {
                    continue; // a fixed block size stream numbers frames with at most 31 bits
                }
                Header h = header(16, 0, 16);
                h.number = number;
                h.variable = variable;
                SoftwareFlacDecoder d = decoder(48000, 1, 16);
                core(d, FlacFrameWriter.frame(h, FlacFrameWriter.constant(1, 16, 0)));
                assertEquals(16, d.blockSize());
            }
        }
    }

    @Test
    public void the_sample_rate_codes_of_the_header_may_repeat_the_stream_rate_or_say_see_streaminfo() throws Exception {
        int[] rates = {0, 8000, 16000, 22050, 24000, 32000, 44100, 48000, 88200, 96000, 176400, 192000, 12000, 11025 - 25, 35000, 655350 / 10};
        for (int rate : rates) {
            int streamRate = rate == 0 ? 44100 : rate;
            if (streamRate < 8000 || streamRate > 192000) {
                continue;
            }
            SoftwareFlacDecoder d = decoder(streamRate, 1, 16);
            Header h = header(16, 0, 16);
            h.sampleRateHz = rate;
            core(d, FlacFrameWriter.frame(h, FlacFrameWriter.constant(1, 16, 0)));
        }
    }

    @Test
    public void a_frame_that_names_another_rate_channel_count_or_sample_size_than_the_stream_is_refused() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 2, 16);
        Header wrongRate = header(16, 1, 16);
        wrongRate.sampleRateHz = 44100;
        expectFault(d, FlacFrameWriter.frame(wrongRate, FlacFrameWriter.constant(1, 16, 0), FlacFrameWriter.constant(1, 16, 0)), SoftwareFlacDecoder.Fault.MISMATCH);
        expectFault(d, FlacFrameWriter.frame(header(16, 0, 16), FlacFrameWriter.constant(1, 16, 0)), SoftwareFlacDecoder.Fault.MISMATCH); // one channel
        expectFault(d, FlacFrameWriter.frame(header(16, 2, 16), FlacFrameWriter.constant(1, 16, 0), FlacFrameWriter.constant(1, 16, 0),
                FlacFrameWriter.constant(1, 16, 0)), SoftwareFlacDecoder.Fault.MISMATCH); // three channels
        expectFault(d, FlacFrameWriter.frame(header(16, 1, 24), FlacFrameWriter.constant(1, 24, 0), FlacFrameWriter.constant(1, 24, 0)),
                SoftwareFlacDecoder.Fault.MISMATCH);
        // a header that leaves the sample size to STREAMINFO is good
        core(d, FlacFrameWriter.frame(header(16, 1, 0), FlacFrameWriter.constant(1, 16, 0), FlacFrameWriter.constant(1, 16, 0)));
    }

    private static void expectFault(SoftwareFlacDecoder d, byte[] frame, SoftwareFlacDecoder.Fault fault) throws Exception {
        try {
            d.decodeFrame(frame, 0, frame.length);
            fail("expected " + fault);
        } catch (SoftwareFlacDecoder.Corrupt expected) {
            assertEquals(fault, expected.fault());
        }
    }

    @Test
    public void reserved_subframe_types_and_a_predictor_longer_than_the_block_are_refused() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 1, 16);
        for (int type : new int[]{2, 3, 4, 5, 6, 7, 13, 14, 15, 16, 17, 20, 24, 30, 31}) { // the reserved types
            Bits sub = new Bits();
            sub.bit(0).write(type, 6).bit(0).write(0, 64);
            expectFault(d, FlacFrameWriter.frame(header(16, 0, 16), sub), SoftwareFlacDecoder.Fault.SUBFRAME);
        }
        int[] s = wave(4, 100, 0.3);
        // fixed order 4 in a block of 4 leaves no residual: allowed (all warm-up); order 4 in a block of 3 is not
        core(d, FlacFrameWriter.frame(header(4, 0, 16), FlacFrameWriter.fixed(4, s, 16, 0, Residual.best(0, 0))));
        Bits tooLong = new Bits();
        tooLong.bit(0).write(8 + 4, 6).bit(0).write(0, 200);
        expectFault(d, FlacFrameWriter.frame(header(3, 0, 16), tooLong), SoftwareFlacDecoder.Fault.SUBFRAME);
        Bits lpcTooLong = new Bits();
        lpcTooLong.bit(0).write(31 + 10, 6).bit(0).write(0, 400);
        expectFault(d, FlacFrameWriter.frame(header(9, 0, 16), lpcTooLong), SoftwareFlacDecoder.Fault.SUBFRAME);
    }

    @Test
    public void a_predictor_precision_of_15_a_negative_shift_and_a_reserved_residual_method_are_refused() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 1, 16);
        int[] s = wave(32, 100, 0.2);
        // precision field 0b1111 is invalid
        Bits sub = new Bits();
        sub.bit(0).write(31 + 1, 6).bit(0).write(s[0], 16).write(15, 4).write(0, 5).write(1, 16);
        expectFault(d, FlacFrameWriter.frame(header(32, 0, 16), sub), SoftwareFlacDecoder.Fault.SUBFRAME);
        // a negative shift (5 bit two's complement 11111)
        sub = new Bits();
        sub.bit(0).write(31 + 1, 6).bit(0).write(s[0], 16).write(7, 4).write(31, 5).write(1, 8).write(0, 600);
        expectFault(d, FlacFrameWriter.frame(header(32, 0, 16), sub), SoftwareFlacDecoder.Fault.SUBFRAME);
        // residual coding method 2 is reserved
        sub = new Bits();
        sub.bit(0).write(8, 6).bit(0).write(2, 2).write(0, 600);
        expectFault(d, FlacFrameWriter.frame(header(32, 0, 16), sub), SoftwareFlacDecoder.Fault.RESIDUAL);
    }

    // ---- the output stage ----------------------------------------------------------------------------------------------------------------------

    @Test
    public void sixteen_bit_samples_leave_as_they_are_little_endian_and_interleaved() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 2, 16);
        byte[] frame = FlacFrameWriter.frame(header(2, 1, 16), FlacFrameWriter.verbatim(new int[]{0x1234, -2}, 16, 0),
                FlacFrameWriter.verbatim(new int[]{-32768, 32767}, 16, 0));
        assertArrayEquals(new byte[]{0x34, 0x12, 0x00, (byte) 0x80, (byte) 0xfe, (byte) 0xff, (byte) 0xff, 0x7f}, d.decode(frame));
    }

    @Test
    public void twenty_four_bit_samples_leave_as_their_top_16_bits_rounded_to_nearest_and_clipped() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 1, 24);
        int[] in = {0, 127, 128, 129, 255, 256, 383, 384, -127, -128, -129, -384, 8388607, -8388608, 8388479, 8388480, -8388480, -8388481};
        short[] expected = {0, 0, 1, 1, 1, 1, 1, 2, 0, 0, -1, -1, 32767, -32768, 32767, 32767, -32767, -32768};
        byte[] frame = FlacFrameWriter.frame(header(in.length, 0, 24), FlacFrameWriter.verbatim(in, 24, 0));
        short[] out = FlacTestFiles.shorts(d.decode(frame));
        for (int i = 0; i < in.length; i++) {
            assertEquals("sample " + in[i], expected[i], out[i]);
        }
        // the rule is the one of PcmConverter: the same for every value of a sweep
        byte[] le24 = new byte[in.length * 3];
        for (int i = 0; i < in.length; i++) {
            le24[3 * i] = (byte) in[i];
            le24[3 * i + 1] = (byte) (in[i] >> 8);
            le24[3 * i + 2] = (byte) (in[i] >> 16);
        }
        assertArrayEquals(PcmConverter.toPcm16(le24, 0, in.length, PcmConverter.Encoding.PCM24), d.decode(frame));
    }

    @Test
    public void the_chunk_may_hold_several_frames_and_the_audio_is_joined() throws Exception {
        SoftwareFlacDecoder d = decoder(48000, 1, 16);
        int[] a = wave(32, 3000, 0.2);
        int[] b = wave(48, 4000, 0.3);
        Header h1 = header(32, 0, 16);
        Header h2 = header(48, 0, 16);
        h2.number = 1;
        byte[] f1 = FlacFrameWriter.frame(h1, FlacFrameWriter.verbatim(a, 16, 0));
        byte[] f2 = FlacFrameWriter.frame(h2, FlacFrameWriter.verbatim(b, 16, 0));
        byte[] chunk = new byte[f1.length + f2.length];
        System.arraycopy(f1, 0, chunk, 0, f1.length);
        System.arraycopy(f2, 0, chunk, f1.length, f2.length);
        short[] out = FlacTestFiles.shorts(d.decode(chunk));
        assertEquals(80, out.length);
        assertEquals((short) a[31], out[31]);
        assertEquals((short) b[0], out[32]);
        assertEquals((short) b[47], out[79]);
    }

    @Test
    public void a_chunk_that_decodes_to_more_audio_than_a_chunk_may_hold_is_refused() throws Exception {
        SoftwareFlacDecoder small = new SoftwareFlacDecoder(FlacStreamInfo.parse(FlacFrameWriter.streamHeader(16, 4608, 48000, 1, 16)), 100);
        byte[] frame = FlacFrameWriter.frame(header(64, 0, 16), FlacFrameWriter.constant(1, 16, 0));
        assertEquals(128, small.decode(frame).length);
        byte[] two = new byte[frame.length * 2];
        System.arraycopy(frame, 0, two, 0, frame.length);
        System.arraycopy(frame, 0, two, frame.length, frame.length);
        try {
            small.decode(two);
            fail("128 frames in a chunk of at most 100");
        } catch (DecoderException e) {
            assertEquals(DecoderException.Reason.OVERSIZED, e.getReason());
        }
        // one frame that is larger than the limit by itself
        byte[] big = FlacFrameWriter.frame(header(200, 0, 16), FlacFrameWriter.constant(1, 16, 0));
        try {
            small.decode(big);
            fail("200 frames");
        } catch (DecoderException e) {
            assertTrue(e.getReason() == DecoderException.Reason.OVERSIZED || e.getReason() == DecoderException.Reason.DECODE_FAILED);
        }
    }
}
