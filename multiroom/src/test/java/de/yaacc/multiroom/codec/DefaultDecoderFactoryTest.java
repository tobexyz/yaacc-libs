package de.yaacc.multiroom.codec;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import de.yaacc.multiroom.codec.testing.FlacFrameWriter;
import de.yaacc.multiroom.engine.DecoderException;
import org.junit.Test;

/** Which decoder the factory makes: pcm itself, FLAC from the platform where there is one and in software where not, the others from the platform. */
public class DefaultDecoderFactoryTest {

    private static final CodecHeader FLAC = CodecHeader.of(Codec.FLAC, FlacFrameWriter.streamHeader(16, 4608, 48000, 2, 16));
    private static final CodecHeader OPUS = CodecHeader.of(Codec.OPUS, OpusHeader.build(48000, 16, 2));

    /** A platform that answers with a fixed decoder, or with an exception, and counts its calls. */
    private static final class FakePlatform implements DecoderFactory {
        final FrameDecoder decoder = new FrameDecoder() {
            @Override
            public byte[] decode(byte[] payload) {
                return new byte[0];
            }

            @Override
            public void reset() {
            }

            @Override
            public long droppedPartialBytes() {
                return 0;
            }

            @Override
            public void close() {
            }
        };
        DecoderException failure;
        int calls;
        int lastMaxFrames;

        @Override
        public FrameDecoder create(CodecHeader header, int maxFramesPerChunk) throws DecoderException {
            calls++;
            lastMaxFrames = maxFramesPerChunk;
            if (failure != null) {
                throw failure;
            }
            return decoder;
        }
    }

    private static byte[] waveHeader() {
        byte[] h = new byte[44];
        System.arraycopy(new byte[]{'R', 'I', 'F', 'F'}, 0, h, 0, 4);
        System.arraycopy(new byte[]{'W', 'A', 'V', 'E', 'f', 'm', 't', ' '}, 0, h, 8, 8);
        h[16] = 16;
        h[20] = 1; // integer PCM
        h[22] = 2; // channels
        h[24] = (byte) (48000 & 0xff);
        h[25] = (byte) (48000 >> 8);
        h[32] = 4; // block align
        h[34] = 16; // bits
        System.arraycopy(new byte[]{'d', 'a', 't', 'a'}, 0, h, 36, 4);
        return h;
    }

    @Test
    public void pcm_is_decoded_here_and_the_platform_is_not_asked() throws Exception {
        FakePlatform platform = new FakePlatform();
        FrameDecoder d = new DefaultDecoderFactory(platform).create(CodecHeader.of(Codec.PCM, waveHeader()), 4800);
        assertTrue(d instanceof PcmFrameDecoder);
        assertEquals(0, platform.calls);
    }

    @Test
    public void flac_comes_from_the_platform_when_it_has_a_decoder() throws Exception {
        FakePlatform platform = new FakePlatform();
        FrameDecoder d = new DefaultDecoderFactory(platform).create(FLAC, 1234);
        assertSame(platform.decoder, d);
        assertEquals(1, platform.calls);
        assertEquals(1234, platform.lastMaxFrames);
    }

    @Test
    public void flac_is_decoded_in_software_when_the_platform_has_no_decoder() throws Exception {
        FakePlatform platform = new FakePlatform();
        platform.failure = new DecoderException(DecoderException.Reason.UNAVAILABLE, "no flac decoder");
        FrameDecoder d = new DefaultDecoderFactory(platform).create(FLAC, 4800);
        assertTrue(d instanceof SoftwareFlacDecoder);
        assertEquals(1, platform.calls);
    }

    @Test
    public void flac_is_decoded_in_software_when_there_is_no_platform_factory() throws Exception {
        assertTrue(new DefaultDecoderFactory(null).create(FLAC, 4800) instanceof SoftwareFlacDecoder);
    }

    @Test
    public void a_header_that_the_platform_refuses_is_not_hidden_by_the_fallback() throws Exception {
        for (DecoderException.Reason reason : new DecoderException.Reason[]{DecoderException.Reason.BAD_HEADER, DecoderException.Reason.DECODE_FAILED,
                DecoderException.Reason.OVERSIZED, DecoderException.Reason.UNSUPPORTED_OUTPUT}) {
            FakePlatform platform = new FakePlatform();
            platform.failure = new DecoderException(reason, "refused");
            try {
                new DefaultDecoderFactory(platform).create(FLAC, 4800);
                fail("the refusal " + reason + " must come out");
            } catch (DecoderException e) {
                assertEquals(reason, e.getReason());
            }
        }
    }

    @Test
    public void software_first_decodes_flac_in_software_even_where_the_platform_has_a_decoder() throws Exception {
        FakePlatform platform = new FakePlatform();
        FrameDecoder d = new DefaultDecoderFactory(platform, true).create(FLAC, 4800);
        assertTrue(d instanceof SoftwareFlacDecoder);
        assertEquals("the platform is not even asked", 0, platform.calls);
        assertNotSame(platform.decoder, d);
    }

    @Test
    public void the_other_codecs_come_from_the_platform_and_are_unavailable_without_one() throws Exception {
        FakePlatform platform = new FakePlatform();
        assertSame(platform.decoder, new DefaultDecoderFactory(platform).create(OPUS, 4800));
        assertSame("software first concerns FLAC only", platform.decoder, new DefaultDecoderFactory(platform, true).create(OPUS, 4800));
        try {
            new DefaultDecoderFactory(null).create(OPUS, 4800);
            fail("no decoder for opus");
        } catch (DecoderException e) {
            assertEquals(DecoderException.Reason.UNAVAILABLE, e.getReason());
        }
        platform.failure = new DecoderException(DecoderException.Reason.UNAVAILABLE, "no opus");
        try {
            new DefaultDecoderFactory(platform).create(OPUS, 4800);
            fail("no fallback for opus");
        } catch (DecoderException e) {
            assertEquals(DecoderException.Reason.UNAVAILABLE, e.getReason());
        }
    }

    @Test
    public void the_software_decoder_gets_the_chunk_limit() throws Exception {
        FrameDecoder d = new DefaultDecoderFactory(null).create(FLAC, 10);
        byte[] frame = FlacFrameWriter.frame(new FlacFrameWriter.Header(64, 1, 16), FlacFrameWriter.constant(1, 16, 0), FlacFrameWriter.constant(1, 16, 0));
        try {
            d.decode(frame);
            fail("64 frames in a chunk of at most 10");
        } catch (DecoderException e) {
            assertTrue(e.getReason() == DecoderException.Reason.OVERSIZED || e.getReason() == DecoderException.Reason.DECODE_FAILED);
        }
    }
}
