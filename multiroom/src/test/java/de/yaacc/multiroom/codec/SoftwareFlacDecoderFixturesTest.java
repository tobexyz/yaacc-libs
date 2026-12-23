package de.yaacc.multiroom.codec;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import de.yaacc.multiroom.codec.testing.FlacTestFiles;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

/**
 * The software FLAC decoder against files made by ffmpeg's encoder (an implementation that is independent of the decoder): every file carries the MD5 of
 * its samples in STREAMINFO, and the decoder has to reproduce exactly those samples, whatever the file uses (block sizes, rates, channel counts, 16 and
 * 24 bit, every stereo assignment, fixed and LPC predictors, wasted bits, Rice partitions). See {@code fixtures/make_fixtures.py}.
 */
public class SoftwareFlacDecoderFixturesTest {

    @Test
    public void there_are_fixtures() {
        assertTrue("the fixture directory is read", FlacTestFiles.names().size() >= 60);
    }

    @Test
    public void every_frame_of_every_file_decodes_to_the_samples_that_its_md5_names() throws Exception {
        for (String name : FlacTestFiles.names()) {
            byte[] file = FlacTestFiles.read(name);
            FlacStreamInfo info = FlacStreamInfo.parse(FlacTestFiles.header(file));
            SoftwareFlacDecoder decoder = new SoftwareFlacDecoder(info, 65535);
            MessageDigest md5 = MessageDigest.getInstance("MD5");
            long frames = 0;
            int pos = FlacTestFiles.firstFrame(file);
            while (pos < file.length) {
                int used = decoder.decodeFrame(file, pos, file.length);
                int samples = decoder.blockSize() * info.getChannels();
                md5.update(FlacTestFiles.nativeBytes(decoder.samples(), samples, info.getBitsPerSample()));
                frames += decoder.blockSize();
                pos += used;
            }
            assertEquals(name + ": the number of samples", info.getTotalSamples(), frames);
            assertArrayEquals(name + ": the samples", FlacTestFiles.md5(file), md5.digest());
        }
    }

    @Test
    public void the_chunk_decoder_gives_the_same_audio_whole_or_frame_by_frame_as_16_bit_pcm() throws Exception {
        for (String name : FlacTestFiles.names()) {
            byte[] file = FlacTestFiles.read(name);
            FlacStreamInfo info = FlacStreamInfo.parse(FlacTestFiles.header(file));
            int start = FlacTestFiles.firstFrame(file);
            // the expectation, from the core that the md5 test has verified
            SoftwareFlacDecoder core = new SoftwareFlacDecoder(info, 65535);
            List<byte[]> chunks = new ArrayList<byte[]>();
            ByteArrayOutputStream expected = new ByteArrayOutputStream();
            int pos = start;
            while (pos < file.length) {
                int used = core.decodeFrame(file, pos, file.length);
                chunks.add(Arrays.copyOfRange(file, pos, pos + used));
                int count = core.blockSize() * info.getChannels();
                for (int i = 0; i < count; i++) {
                    short s = FlacTestFiles.to16(core.samples()[i], info.getBitsPerSample());
                    expected.write(s & 0xff);
                    expected.write((s >> 8) & 0xff);
                }
                pos += used;
            }
            // whole: one chunk with every frame
            SoftwareFlacDecoder whole = new SoftwareFlacDecoder(info, (int) Math.max(info.getTotalSamples(), 1));
            assertArrayEquals(name + ": one chunk", expected.toByteArray(), whole.decode(Arrays.copyOfRange(file, start, file.length)));
            // frame by frame: a chunk per frame, the way a server sends them
            SoftwareFlacDecoder single = new SoftwareFlacDecoder(info, 65535);
            ByteArrayOutputStream joined = new ByteArrayOutputStream();
            for (byte[] chunk : chunks) {
                byte[] pcm = single.decode(chunk);
                joined.write(pcm, 0, pcm.length);
            }
            assertArrayEquals(name + ": chunk per frame", expected.toByteArray(), joined.toByteArray());
            assertEquals(name + ": nothing dropped", 0, whole.droppedPartialBytes() + single.droppedPartialBytes());
        }
    }
}
