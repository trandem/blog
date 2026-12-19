package lab;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Cùng một bộ kiểm tra cho ba bộ hẹn giờ: own (TimingWheel trong lab), netty, jdk (ScheduledThreadPoolExecutor).
 * Câu hỏi: có lịch nào chạy sớm, chạy hai lần hoặc bị mất không, và lệch giờ bao nhiêu.
 *
 * Cách chạy: java -cp target/lab.jar lab.TimerChecks own startup
 * Kịch bản: cost, threads, startup, cdc, cpu, freeze, burst, idle, backlog, memory, far. Riêng own có thêm cancel, race.
 */
public class TimerChecks {

    interface TimerUnderTest {
        Object schedule(int id, long delayMs);      // trả về vé để hủy
        void cancel(Object ticket);
        void block(long delayMs, long blockMs);     // một callback chiếm thread của bộ hẹn giờ trong blockMs
        void stop();
    }

    static AtomicIntegerArray fired;
    static int[] errorMs;                           // giờ chạy thật trừ giờ hẹn, số âm là chạy sớm
    static long[] target;
    static final AtomicLong lastFire = new AtomicLong();

    static void onDue(int id, long now) {
        if (id < 0) return;
        if (fired.getAndIncrement(id) == 0) errorMs[id] = (int) Math.floorDiv(now - target[id], 1_000_000L);
    }

    static TimerUnderTest own(long tickNanos, int slots) {
        var w = new TimingWheel<Integer>(tickNanos, slots, batch -> {
            long now = System.nanoTime();
            for (int id : batch) {
                if (id < -1) sleep(-id); else onDue(id, now);
            }
            lastFire.set(System.nanoTime());
        });
        return new TimerUnderTest() {
            public Object schedule(int id, long delayMs) { return w.schedule(id, TimeUnit.MILLISECONDS.toNanos(delayMs)); }
            @SuppressWarnings("unchecked") public void cancel(Object ticket) { w.cancel((TimingWheel.Ticket<Integer>) ticket); }
            public void block(long delayMs, long blockMs) { w.schedule((int) -blockMs, delayMs * 1_000_000L); }
            public void stop() { w.close(); }
        };
    }

    static TimerUnderTest netty(long tickMs, int slots) {
        var t = new io.netty.util.HashedWheelTimer(r -> new Thread(r, "timing-wheel"), tickMs, TimeUnit.MILLISECONDS, slots, false);
        t.start();
        return new TimerUnderTest() {
            public Object schedule(int id, long delayMs) {
                return t.newTimeout(x -> { long now = System.nanoTime(); onDue(id, now); lastFire.lazySet(now); }, delayMs, TimeUnit.MILLISECONDS);
            }
            public void cancel(Object ticket) { ((io.netty.util.Timeout) ticket).cancel(); }
            public void block(long delayMs, long blockMs) { t.newTimeout(x -> sleep(blockMs), delayMs, TimeUnit.MILLISECONDS); }
            public void stop() { t.stop(); }
        };
    }

    static TimerUnderTest jdk() {
        var ex = new ScheduledThreadPoolExecutor(1, r -> new Thread(r, "timing-wheel"));
        ex.setRemoveOnCancelPolicy(true);
        return new TimerUnderTest() {
            public Object schedule(int id, long delayMs) {
                return ex.schedule(() -> { long now = System.nanoTime(); onDue(id, now); lastFire.lazySet(now); }, delayMs, TimeUnit.MILLISECONDS);
            }
            public void cancel(Object ticket) { ((java.util.concurrent.Future<?>) ticket).cancel(false); }
            public void block(long delayMs, long blockMs) { ex.schedule(() -> sleep(blockMs), delayMs, TimeUnit.MILLISECONDS); }
            public void stop() { ex.shutdownNow(); }
        };
    }

    static TimerUnderTest create(String kind) {
        return create(kind, 10, 2048);
    }

    static TimerUnderTest create(String kind, long tickMs, int slots) {
        return switch (kind) {
            case "own" -> own(tickMs * 1_000_000L, slots);
            case "netty" -> netty(tickMs, slots);
            case "jdk" -> jdk();
            default -> throw new IllegalArgumentException(kind);
        };
    }

    /** Ba cấu hình tick và số ngăn để so với nhau. Executor của JDK không có tick. */
    static long[][] configs(String kind) {
        return kind.equals("jdk") ? new long[][]{{0, 0}} : new long[][]{{10, 2048}, {100, 2048}, {1000, 4096}};
    }

    static void init(int n) {
        fired = new AtomicIntegerArray(n);
        errorMs = new int[n];
        target = new long[n];
    }

    static void put(TimerUnderTest t, int id, long delayMs) {
        target[id] = System.nanoTime() + delayMs * 1_000_000L;
        t.schedule(id, delayMs);
    }

    public static void main(String[] args) throws Exception {
        String kind = args[0], scenario = args[1];
        TimerUnderTest t = java.util.List.of("idle", "backlog", "cost").contains(scenario) ? null : create(kind);
        sleep(300);
        switch (scenario) {
            case "cost" -> {                // đặt 2 triệu lịch, rồi hủy 100.000 lịch nằm rải rác
                int n = 2_000_000, cancels = 100_000, rounds = 7;
                double[] add = new double[rounds], cancel = new double[rounds], addCpu = new double[rounds], addGc = new double[rounds], cancelCpu = new double[rounds];
                var mx = ManagementFactory.getThreadMXBean();
                for (int round = 0; round < rounds; round++) {
                    TimerUnderTest x = create(kind);
                    var r = new Random(round);
                    Object[] tickets = new Object[n];
                    sleep(100);
                    long gc = gcMillis(), cpu = mx.getCurrentThreadCpuTime() + timerThreadCpu(), b = System.nanoTime();
                    for (int i = 0; i < n; i++) tickets[i] = x.schedule(i, 3_600_000L + r.nextInt(7 * 86_400_000));
                    add[round] = (System.nanoTime() - b) / (double) n;
                    addGc[round] = (gcMillis() - gc) * 1e6 / n;
                    sleep(2_000);                       // chờ thread hẹn giờ cất hết phiếu vào ngăn
                    addCpu[round] = (mx.getCurrentThreadCpuTime() + timerThreadCpu() - cpu) / (double) n;
                    cpu = mx.getCurrentThreadCpuTime() + timerThreadCpu();
                    b = System.nanoTime();
                    for (int i = 0; i < cancels; i++) x.cancel(tickets[i * 19]);
                    cancel[round] = (System.nanoTime() - b) / (double) cancels;
                    sleep(50);                          // đủ vài tick để thread hẹn giờ gỡ hết phiếu
                    cancelCpu[round] = (mx.getCurrentThreadCpuTime() + timerThreadCpu() - cpu) / (double) cancels;
                    x.stop();
                    sleep(500);
                }
                System.out.printf("%-6s tới 2 triệu lịch: đặt 1 lịch %.0f ns trên thread gọi, trong đó GC dừng %.0f ns (tổng CPU tính cả thread hẹn giờ %.0f ns) | hủy 1 lịch %.0f ns trên thread gọi (tổng CPU %.0f ns)%n",
                        kind, median(add), median(addGc), median(addCpu), median(cancel), median(cancelCpu));
            }
            case "threads" -> {             // 4 thread cùng đặt lịch 15 phút rồi hủy lịch đặt trước đó, ở từng mức tải
                var r = new Random(1);
                for (int i = 0; i < 1_000_000; i++) t.schedule(-1, 3_600_000L + r.nextInt(86_400_000));
                sleep(2_000);
                load(kind, t, 500_000, 3, false);           // chạy nháp để JIT kịp biên dịch
                for (long rate : new long[]{200_000, 500_000, 1_000_000, 2_000_000, 5_000_000}) load(kind, t, rate, 8, true);
            }
            case "startup" -> {             // một thread nạp 2 triệu lịch trong lúc bộ hẹn giờ đang chạy
                int n = 2_000_000;
                init(n);
                var r = new Random(7);
                for (int i = 0; i < n; i++) put(t, i, 21_000 + r.nextInt(40_000));
                sleep(65_000);
                report(kind, "nạp 2 triệu lịch từ 1 thread", n);
            }
            case "cdc" -> {                 // 7 thread cùng đặt lịch, hẹn 0 tới 20 giây
                int n = 700_000;
                init(n);
                parallel(7, k -> {
                    var r = ThreadLocalRandom.current();
                    for (int i = k * 100_000; i < (k + 1) * 100_000; i++) {
                        put(t, i, r.nextInt(20_000));
                        if (i % 500 == 0) sleep(5);
                    }
                });
                sleep(23_000);
                report(kind, "7 thread đặt 700.000 lịch", n);
            }
            case "cpu" -> {                 // số thread tính toán gấp 4 lần số CPU
                int busy = Runtime.getRuntime().availableProcessors() * 4, n = 30_000, used = 0;
                init(n);
                var stop = new AtomicBoolean();
                for (int k = 0; k < busy; k++) burnCpu(stop);
                sleep(500);
                long end = System.nanoTime() + 20_000_000_000L;
                while (used < n && System.nanoTime() < end) {
                    put(t, used++, 1000);
                    if (used % 5 == 0) sleep(1);
                }
                sleep(8_000);
                stop.set(true);
                report(kind, busy + " thread giành " + busy / 4 + " CPU", used);
            }
            case "freeze" -> {              // thread của bộ hẹn giờ bị chiếm 3 giây, lịch đặt trong lúc đó hẹn 4 giây
                int n = 3_000, used = 0;
                init(n);
                t.block(20, 3_000);
                sleep(150);
                long end = System.nanoTime() + 2_600_000_000L;
                while (used < n && System.nanoTime() < end) {
                    put(t, used++, 4_000);
                    sleep(1);
                }
                sleep(6_000);
                report(kind, "thread hẹn giờ dừng 3 giây", used);
            }
            case "burst" -> {               // 500.000 lịch cùng một thời điểm, 1,5 triệu lịch khác nằm chờ
                int n = 500_000;
                init(n);
                var r = new Random(1);
                for (int i = 0; i < 1_500_000; i++) t.schedule(-1, 3_600_000L + r.nextInt(7 * 86_400_000));
                sleep(1_000);
                long due = System.nanoTime() + 8_000_000_000L;
                for (int i = 0; i < n; i++) {
                    target[i] = due;
                    t.schedule(i, Math.max(0, (due - System.nanoTime()) / 1_000_000L) + 1);
                }
                while (count(n) < n) sleep(20);
                System.out.printf("%-6s lấy 500.000 lịch cùng giờ: lịch cuối cùng ra sau giờ hẹn %d ms%n", kind, (lastFire.get() - due) / 1_000_000);
            }
            case "idle" -> {                // 2 triệu lịch nằm chờ, đo CPU của thread hẹn giờ trong 40 giây
                for (long[] c : configs(kind)) {
                    init(1);
                    TimerUnderTest x = create(kind, c[0], (int) c[1]);
                    var r = new Random(1);
                    for (int i = 0; i < 2_000_000; i++) x.schedule(-1, 3_600_000L + r.nextInt(7 * 86_400_000));
                    sleep(Math.max(5_000, 25 * c[0]));      // Netty chỉ nhận 100.000 lịch mỗi tick, chờ 25 tick cho vào hết ngăn
                    System.gc();
                    sleep(2_000);
                    long cpu = timerThreadCpu(), wall = System.nanoTime();
                    sleep(40_000);
                    System.out.printf("%-6s 2 triệu lịch nằm chờ, tick %d ms, %d ngăn: %.3f%% một core%n",
                            kind, c[0], c[1], 100.0 * (timerThreadCpu() - cpu) / (System.nanoTime() - wall));
                    x.stop();
                    sleep(500);
                }
            }
            case "backlog" -> {             // nạp 2 triệu lịch rồi đặt thêm một lịch 1 giây: lịch đó phải chờ bao lâu?
                for (long[] c : configs(kind)) {
                    init(1);
                    TimerUnderTest x = create(kind, c[0], (int) c[1]);
                    var r = new Random(1);
                    sleep(300);
                    for (int i = 0; i < 2_000_000; i++) x.schedule(-1, 3_600_000L + r.nextInt(7 * 86_400_000));
                    put(x, 0, 1_000);
                    while (fired.get(0) == 0) sleep(20);
                    System.out.printf("%-6s nạp 2 triệu lịch rồi đặt thêm một lịch 1 giây, tick %d ms, %d ngăn: lịch đó trễ %d ms%n",
                            kind, c[0], c[1], errorMs[0]);
                    x.stop();
                    sleep(500);
                }
            }
            case "memory" -> {              // bộ nhớ heap cho mỗi lịch, không tính dữ liệu nghiệp vụ
                init(1);
                int n = 2_000_000;
                var r = new Random(1);
                long before = usedHeap();
                for (int i = 0; i < n; i++) t.schedule(1_000 + i, 3_600_000L + r.nextInt(7 * 86_400_000));
                sleep(3_000);
                long after = usedHeap();
                System.out.printf("%-6s bộ nhớ mỗi lịch: %d byte%n", kind, (after - before) / n);
                if (kind.equals("own")) {                 // muốn hủy theo mã deal thì phải giữ thêm map từ mã deal tới vé
                    var byDeal = new java.util.concurrent.ConcurrentHashMap<Long, Object>(n * 2);
                    Object ticket = new Object();
                    for (int i = 0; i < n; i++) byDeal.put(4_000_000L + i, ticket);
                    System.out.printf("       map từ mã deal tới vé: thêm %d byte mỗi lịch%n", (usedHeap() - after) / byDeal.size());
                }
            }
            case "far" -> {                 // giờ hẹn rất xa không được biến thành "chạy ngay"
                init(4);
                long day = 86_400_000L;
                long[] delays = {300 * day, 2 * 365 * day, 7_973L * 365 * day, Long.MAX_VALUE / 1_000_000L};   // gồm ngày 9999-12-31
                for (int i = 0; i < 4; i++) t.schedule(i, delays[i]);
                sleep(2_000);
                System.out.printf("%-6s hẹn 300 ngày, 2 năm, năm 9999 và xa nhất có thể: số lịch chạy ngay = %d%n", kind, count(4));
            }
            case "cancel", "race" -> cancelChecks(scenario);
            default -> throw new IllegalArgumentException(scenario);
        }
        if (t != null) t.stop();
        System.exit(0);
    }

    /**
     * 4 thread, mỗi thread đặt một lịch rồi hủy lịch mình đặt trước đó, giữ nhịp rate cặp mỗi giây cho cả bốn.
     * Cùng lúc có một thread đặt lịch dò 50 ms để xem các lịch khác bị trễ bao nhiêu.
     */
    static void load(String kind, TimerUnderTest t, long rate, int seconds, boolean print) throws InterruptedException {
        int threads = 4, keep = 10_000, probes = seconds * 400;
        init(probes);
        long[] pairs = new long[threads], slow = new long[threads];
        long start = System.nanoTime(), stopAt = start + seconds * 1_000_000_000L;
        Thread probe = new Thread(() -> {
            for (int i = 0; i < probes && System.nanoTime() < stopAt; i++) { put(t, i, 50); sleep(2); }
        });
        probe.start();
        parallel(threads, k -> {
            Object[] mine = new Object[keep];
            long chunk = Math.max(50, rate / threads / 2_000), gap = chunk * 1_000_000_000L * threads / rate, next = start, n = 0;
            while (next < stopAt && System.nanoTime() < stopAt) {
                long left = next - System.nanoTime();
                if (left > 0) java.util.concurrent.locks.LockSupport.parkNanos(left);
                long b = System.nanoTime();
                for (int i = 0; i < chunk; i++) {
                    int at = (int) (n++ % keep);
                    if (mine[at] != null) t.cancel(mine[at]);
                    mine[at] = t.schedule(-1, 900_000);
                    long e = System.nanoTime();
                    if (e - b > 1_000_000) slow[k]++;
                    b = e;
                }
                next += gap;
            }
            pairs[k] = n;
        });
        probe.join();
        sleep(6_000);
        if (!print) return;
        long total = Arrays.stream(pairs).sum();
        int[] late = new int[probes];
        int got = 0, lost = 0;
        for (int i = 0; i < probes; i++) if (target[i] != 0) { if (fired.get(i) > 0) late[got++] = errorMs[i]; else lost++; }
        late = Arrays.copyOf(late, got);
        Arrays.sort(late);
        System.out.printf("%-6s tải %.1f triệu cặp mỗi giây: làm được %.2f triệu, %d lời gọi mất trên 1 ms | lịch khác trễ p50/p99/max = %d/%d/%d ms, chưa chạy sau 6 giây: %d%n",
                kind, rate / 1e6, total / 1e6 / seconds, Arrays.stream(slow).sum(), late[got / 2], late[(int) (got * 0.99)], late[got - 1], lost);
    }

    /** cancel: hủy 90% của 1 triệu lịch từ 4 thread. race: đặt xong hủy ngay, phiếu còn nằm trong inbox. */
    static void cancelChecks(String scenario) throws InterruptedException {
        int n = 1_000_000;
        init(n);
        var w = new TimingWheel<Integer>(10_000_000L, 2048, batch -> { for (int id : batch) onDue(id, System.nanoTime()); });
        boolean race = scenario.equals("race");
        @SuppressWarnings("unchecked") TimingWheel.Ticket<Integer>[] tickets = new TimingWheel.Ticket[n];
        if (!race) {
            var r = new Random(3);
            for (int i = 0; i < n; i++) tickets[i] = w.schedule(i, (8_000L + r.nextInt(6_000)) * 1_000_000L);
        }
        parallel(4, k -> {
            var r = ThreadLocalRandom.current();
            for (int i = k; i < n; i += 4) {
                if (race) tickets[i] = w.schedule(i, (3_000L + r.nextInt(3_000)) * 1_000_000L);
                if (race || i % 10 != 0) w.cancel(tickets[i]);
            }
        });
        sleep(race ? 8_000 : 16_000);
        int wrong = 0;
        for (int i = 0; i < n; i++) {
            int expected = !race && i % 10 == 0 ? 1 : 0;
            if (fired.get(i) != expected) wrong++;
        }
        System.out.printf("own    %s: 1 triệu lịch, số lịch chạy sai so với mong đợi = %d%n", race ? "đặt rồi hủy ngay" : "hủy 90%", wrong);
        w.close();
    }

    static void report(String kind, String name, int n) {
        int lost = 0, twice = 0, early = 0, veryEarly = 0, k = 0;
        int[] e = new int[n];
        for (int i = 0; i < n; i++) {
            int f = fired.get(i);
            if (f == 0) { lost++; continue; }
            if (f > 1) twice++;
            if (errorMs[i] < 0) early++;
            if (errorMs[i] < -1_000) veryEarly++;
            e[k++] = errorMs[i];
        }
        e = Arrays.copyOf(e, k);
        Arrays.sort(e);
        System.out.printf("%-6s %s: n=%d mất=%d chạy hai lần=%d chạy sớm=%d (sớm trên 1 giây: %d) | lệch min/p50/p99/max = %d/%d/%d/%d ms%n",
                kind, name, n, lost, twice, early, veryEarly, e[0], e[k / 2], e[(int) (k * 0.99)], e[k - 1]);
    }

    /** Trung vị, bỏ hai lượt đầu để JIT kịp biên dịch. */
    static double median(double[] x) {
        double[] y = Arrays.copyOfRange(x, 2, x.length);
        Arrays.sort(y);
        return y[y.length / 2];
    }

    static int count(int n) {
        int c = 0;
        for (int i = 0; i < n; i++) if (fired.get(i) > 0) c++;
        return c;
    }

    static long timerThreadCpu() {
        var mx = ManagementFactory.getThreadMXBean();
        for (Thread x : Thread.getAllStackTraces().keySet()) {
            if (x.getName().equals("timing-wheel") && x.isAlive()) return mx.getThreadCpuTime(x.getId());
        }
        return 0;       // executor của JDK chưa tạo thread thì chưa tốn CPU
    }

    /** Tổng thời gian GC đã dừng cả ứng dụng. */
    static long gcMillis() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(g -> Math.max(0, g.getCollectionTime())).sum();
    }

    static long usedHeap() {
        for (int i = 0; i < 3; i++) { System.gc(); sleep(300); }
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }

    interface Part { void run(int k); }

    static void parallel(int threads, Part part) throws InterruptedException {
        Thread[] t = new Thread[threads];
        for (int k = 0; k < threads; k++) {
            int id = k;
            t[k] = new Thread(() -> part.run(id));
            t[k].start();
        }
        for (Thread x : t) x.join();
    }

    static void burnCpu(AtomicBoolean stop) {
        Thread x = new Thread(() -> {
            double z = 0;
            while (!stop.get()) z += Math.sqrt(z + 1);
            if (z < 0) System.out.print("");
        });
        x.setDaemon(true);
        x.start();
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
