package de.yaacc.multiroom.codec;

import de.yaacc.multiroom.codec.testing.FlacTestFiles;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Measures how fast the software FLAC decoder is (task O7): decodes a FLAC file frame by frame, the way chunks arrive, a number of times and prints how many
 * times faster than real time that is. Not a test (it has a {@code main}); run on the JVM or, for a worst case that no device will see, with
 * {@code java -Xint} (interpreter only: the JIT of Dalvik and ART is far better than that).
 *
 * <pre>java [-Xint] -cp ... de.yaacc.multiroom.codec.SoftwareFlacBenchmark file.flac [rounds]</pre>
 */
public final class SoftwareFlacBenchmark {

    private SoftwareFlacBenchmark() {
    }

    public static void main(String[] args) throws Exception {
        byte[] file = Files.readAllBytes(Paths.get(args[0]));
        int rounds = args.length > 1 ? Integer.parseInt(args[1]) : 5;
        FlacStreamInfo info = FlacStreamInfo.parse(FlacTestFiles.header(file));
        List<byte[]> chunks = new ArrayList<byte[]>();
        SoftwareFlacDecoder core = new SoftwareFlacDecoder(info, 65535);
        long frames = 0;
        int pos = FlacTestFiles.firstFrame(file);
        while (pos < file.length) {
            int used = core.decodeFrame(file, pos, file.length);
            chunks.add(Arrays.copyOfRange(file, pos, pos + used));
            frames += core.blockSize();
            pos += used;
        }
        double seconds = (double) frames / info.getSampleRate();
        System.out.printf("%s: %d Hz, %d channels, %d bit, %.1f s of audio in %d frames, %d bytes%n", args[0], info.getSampleRate(), info.getChannels(),
                info.getBitsPerSample(), seconds, chunks.size(), file.length);
        SoftwareFlacDecoder decoder = new SoftwareFlacDecoder(info, 65535);
        long sink = 0;
        for (int round = 1; round <= rounds; round++) {
            long start = System.nanoTime();
            for (byte[] chunk : chunks) {
                sink += decoder.decode(chunk).length;
            }
            double took = (System.nanoTime() - start) / 1e9;
            System.out.printf("round %d: %.3f s for %.1f s of audio: %.1f times real time (%.1f %% of one core to play)%n", round, took, seconds, seconds / took,
                    100.0 * took / seconds);
        }
        System.out.println("(" + sink + " bytes of PCM)");
    }
}
