package de.yaacc.logging;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Test;

public class LibLogTest {

    private final List<String> lines = new ArrayList<String>();
    private Throwable lastError;

    private final LibLog.Sink sink = new LibLog.Sink() {
        @Override
        public void log(LibLog.Level level, String tag, String message, Throwable error) {
            lines.add(level + "/" + tag + "/" + message);
            lastError = error;
        }
    };

    @After
    public void tearDown() {
        LibLog.setSink(null);
    }

    @Test
    public void nothing_happens_without_a_sink() {
        LibLog.d("t", "m");
        LibLog.e("t", "m", new RuntimeException());
        assertEquals(0, lines.size());
    }

    @Test
    public void every_level_and_overload_reaches_the_sink_with_its_level() {
        LibLog.setSink(sink);
        LibLog.v("t", "1");
        LibLog.d("t", "2");
        LibLog.i("t", "3");
        LibLog.w("t", "4");
        LibLog.e("t", "5");
        assertEquals("[VERBOSE/t/1, DEBUG/t/2, INFO/t/3, WARN/t/4, ERROR/t/5]", lines.toString());
        RuntimeException x = new RuntimeException();
        LibLog.d("t", "6", x);
        assertSame(x, lastError);
        LibLog.w("t", "7", x);
        assertEquals("WARN/t/7", lines.get(lines.size() - 1));
        LibLog.e("t", "8", x);
        assertEquals("ERROR/t/8", lines.get(lines.size() - 1));
        assertSame(x, lastError);
        LibLog.i("t", "9");
        assertEquals(null, lastError);
    }

    @Test
    public void a_null_sink_switches_the_log_off() {
        LibLog.setSink(sink);
        LibLog.setSink(null);
        LibLog.d("t", "m");
        assertEquals(0, lines.size());
    }

    @Test
    public void a_sink_that_throws_is_ignored() {
        LibLog.setSink(new LibLog.Sink() {
            @Override
            public void log(LibLog.Level level, String tag, String message, Throwable error) {
                throw new IllegalStateException("broken log");
            }
        });
        LibLog.d("t", "m");
        LibLog.setSink(sink);
        LibLog.d("t", "after");
        assertEquals(1, lines.size());
    }
}
