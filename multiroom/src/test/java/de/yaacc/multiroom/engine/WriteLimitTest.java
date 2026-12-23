package de.yaacc.multiroom.engine;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** The limit that keeps a blocking {@code AudioTrack.write} (below Android 6) from blocking: only what fits is handed over. */
public class WriteLimitTest {

    private static final int FRAME = 4; // 16 bit stereo

    @Test
    public void an_empty_buffer_takes_the_whole_buffer_but_not_more() {
        assertEquals(1000 * FRAME, WriteLimit.allowedBytes(0, 0, 1000, FRAME, 5000 * FRAME));
    }

    @Test
    public void a_short_request_is_taken_whole() {
        assertEquals(40, WriteLimit.allowedBytes(0, 0, 1000, FRAME, 40));
    }

    @Test
    public void the_frames_still_queued_reduce_the_room() {
        // 600 written, 100 played: 500 queued, 500 frames free
        assertEquals(500 * FRAME, WriteLimit.allowedBytes(600, 100, 1000, FRAME, 5000 * FRAME));
    }

    @Test
    public void a_full_buffer_takes_nothing() {
        assertEquals(0, WriteLimit.allowedBytes(1000, 0, 1000, FRAME, 100));
        assertEquals(0, WriteLimit.allowedBytes(1100, 100, 1000, FRAME, 100));
    }

    @Test
    public void the_result_is_a_whole_number_of_frames() {
        assertEquals(10 * FRAME, WriteLimit.allowedBytes(0, 0, 10, FRAME, 10 * FRAME + 3));
        assertEquals(2 * FRAME, WriteLimit.allowedBytes(0, 0, 1000, FRAME, 2 * FRAME + 3));
    }

    @Test
    public void the_head_position_wraps_at_32_bits_and_the_written_count_does_not() {
        long written = (1L << 32) + 500; // 500 past the first wrap
        long head = 100;                  // the head wrapped too and reads 100 (as a masked value)
        assertEquals(1000 - (500 - 100), WriteLimit.allowedBytes(written, head, 1000, FRAME, 5000 * FRAME) / FRAME);
    }

    @Test
    public void more_than_65535_frames_queued_are_counted_in_full() {
        assertEquals(30000, WriteLimit.allowedBytes(70000, 0, 100000, FRAME, 1000000 * FRAME) / FRAME);
    }

    @Test
    public void the_mask_is_32_bits_wide() {
        assertEquals(10_000_000, WriteLimit.allowedBytes(20_000_000L, 0, 30_000_000, 1, 100_000_000));
    }

    @Test
    public void a_head_that_reads_ahead_of_what_was_written_takes_nothing_the_safe_answer() {
        // the adapter resyncs its counter on a flush, so this is not a state of a running track; it must not block either way
        assertEquals(0, WriteLimit.allowedBytes(0, 300, 1000, FRAME, 5000 * FRAME));
    }

    @Test
    public void nothing_is_taken_for_a_request_of_zero() {
        assertEquals(0, WriteLimit.allowedBytes(0, 0, 1000, FRAME, 0));
    }
}
