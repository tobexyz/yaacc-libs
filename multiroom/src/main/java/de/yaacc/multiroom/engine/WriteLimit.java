/*
 *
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
package de.yaacc.multiroom.engine;

/**
 * How much a blocking {@code AudioTrack.write} may be given without blocking: on Android below 6 there is no non-blocking write, so
 * the adapter hands over only what fits into the free room of the buffer. Pure arithmetic, so it is tested on the JVM.
 */
final class WriteLimit {

    private static final long MASK_32 = 0xffffffffL;

    private WriteLimit() {}

    /**
     * @param writtenFrames  all frames handed to the track so far (counted by the adapter; wraps nowhere)
     * @param headFrames     {@code getPlaybackHeadPosition()} as an unsigned 32 bit value (it wraps)
     * @param bufferFrames   the size of the track's buffer
     * @param frameBytes     bytes per frame
     * @param requestedBytes what the caller wants to write
     * @return the bytes to hand over now: a whole number of frames, at most the free room and the request; 0 if none (also if the
     *         head reads ahead of what was written, which is never the case in a running track and is then the safe answer)
     */
    static int allowedBytes(long writtenFrames, long headFrames, int bufferFrames, int frameBytes, int requestedBytes) {
        long queued = (writtenFrames - headFrames) & MASK_32; // modulo 2^32: the head wraps, the counter does not
        long free = Math.max(0, bufferFrames - queued);
        return (int) (Math.min(free, requestedBytes / frameBytes) * frameBytes);
    }
}
