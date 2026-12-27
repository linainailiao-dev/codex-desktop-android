import android.os.Debug;
import dalvik.system.PathClassLoader;
import java.util.function.LongSupplier;

/** Run Java and Kotlin translations under the same ART process with balanced AB/BA ordering. */
public final class Paired {
    private static volatile long sink;
    private static final String[] SCENARIOS = {
        "chat-short", "chat-medium", "chat-long", "command-closed", "command-open", "events-1200"
    };
    private static final int[] REPEATS = { 24, 6, 3, 8, 8, 4 };

    private static LongSupplier[] jobs(String path) throws Exception {
        var loader = new PathClassLoader(path, Paired.class.getClassLoader());
        var type = Class.forName("com.ai.codex.nativechat.files.Workloads", true, loader);
        if (type.getClassLoader() != loader) throw new IllegalStateException("shared test class");
        var method = type.getMethod("languageJob", int.class);
        var jobs = new LongSupplier[SCENARIOS.length];
        for (int i = 0; i < jobs.length; i++) jobs[i] = (LongSupplier) method.invoke(null, i);
        return jobs;
    }

    private static long bytes() { return Long.parseLong(Debug.getRuntimeStat("art.gc.bytes-allocated")); }

    public static void main(String[] args) throws Exception {
        int phase = Integer.parseInt(args[2]);
        String[] ids = phase == 0 ? new String[]{"53", "kt"} : new String[]{"kt", "53"};
        LongSupplier[][] job = {jobs(args[0]), jobs(args[1])};
        for (int i = 0; i < SCENARIOS.length; i++) {
            int test = phase == 0 ? i : SCENARIOS.length - 1 - i;
            long expected = job[0][test].getAsLong();
            int repeats = REPEATS[test];
            for (int n = -12; n < 30; n++) {
                for (int slot = 0; slot < 2; slot++) {
                    int variant = (n & 1) ^ slot;
                    var op = job[variant][test];
                    long before = bytes(), active = Debug.threadCpuTimeNanos(), start = System.nanoTime();
                    for (int r = 0; r < repeats; r++) {
                        sink = op.getAsLong();
                        if (sink != expected) throw new AssertionError(SCENARIOS[test]);
                    }
                    long nanos = System.nanoTime() - start, cpu = Debug.threadCpuTimeNanos() - active;
                    long allocated = bytes() - before;
                    if (n >= 0) System.out.println("pair," + phase + "," + slot + "," + ids[variant] + ","
                            + SCENARIOS[test] + "," + n + "," + repeats + "," + nanos + "," + cpu
                            + "," + allocated + "," + expected);
                }
            }
        }
    }
}
