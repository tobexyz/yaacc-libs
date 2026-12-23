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
package de.yaacc.logging;

/**
 * The log of the library: a static front with a pluggable sink, so that the code has no dependency on the app's logger or on {@code android.util.Log}. Nothing
 * is logged until the app sets a sink ({@link #setSink}); a sink that throws is ignored.
 */
public final class LibLog {

    /** Where the lines go (the app puts {@code android.util.Log}, its own logger, or a test list here). */
    public interface Sink {
        void log(Level level, String tag, String message, Throwable error);
    }

    public enum Level { VERBOSE, DEBUG, INFO, WARN, ERROR }

    private static volatile Sink sink;

    private LibLog() {}

    /** Sets the sink; {@code null} switches the log off again. */
    public static void setSink(Sink newSink) {
        sink = newSink;
    }

    public static void v(String tag, String message) {
        log(Level.VERBOSE, tag, message, null);
    }

    public static void d(String tag, String message) {
        log(Level.DEBUG, tag, message, null);
    }

    public static void d(String tag, String message, Throwable error) {
        log(Level.DEBUG, tag, message, error);
    }

    public static void i(String tag, String message) {
        log(Level.INFO, tag, message, null);
    }

    public static void w(String tag, String message) {
        log(Level.WARN, tag, message, null);
    }

    public static void w(String tag, String message, Throwable error) {
        log(Level.WARN, tag, message, error);
    }

    public static void e(String tag, String message) {
        log(Level.ERROR, tag, message, null);
    }

    public static void e(String tag, String message, Throwable error) {
        log(Level.ERROR, tag, message, error);
    }

    private static void log(Level level, String tag, String message, Throwable error) {
        Sink s = sink;
        if (s == null) return;
        try {
            s.log(level, tag, message, error);
        } catch (RuntimeException ignored) {
            // a broken log must never break the code that logs
        }
    }
}
