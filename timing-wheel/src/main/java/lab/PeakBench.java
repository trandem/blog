package lab;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.lang.management.ManagementFactory;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;

/**
 * Phần xử lý lúc cao điểm, lịch đã nằm sẵn trong timing wheel.
 * peak W C B HTTP [BURN]: 100.000 deal cùng giờ, W worker, C connection, lô B, mỗi lô chờ HTTP mili giây, BURN thread tính toán chạy cùng process.
 * trickle R direct|gather: R việc lẻ mỗi giây trong 5 giây, ghi ngay từng việc hoặc gom 20 ms rồi ghi.
 * overlap ticket|recompute: mỗi sản phẩm có ba deal cùng đổi trạng thái lúc T, xử lý theo từng phiếu hoặc tính lại theo sản phẩm.
 * reread yes|no: 100.000 deal của 100.000 sản phẩm, ghi thẳng theo mã deal hoặc đọc lại mọi deal của sản phẩm rồi tính lại.
 * early drop|again: mọi phiếu chạy sớm 1,5 giây, phiếu chưa tới giờ thì bỏ qua hoặc đặt lại.
 * poison forever|split K: K deal luôn bị database từ chối nằm rải trong 100.000 deal.
 * queries: thời gian của câu đối soát và câu nạp lịch theo cửa sổ.
 */
public class PeakBench {

    static final int ALL = (int) (DealBench.LAST - DealBench.FIRST + 1);
    static final long TICK = 10_000_000L;

    static final String OVERDUE = """
            SELECT product_id FROM deals WHERE status = 'scheduled' AND start_at < NOW() - INTERVAL %1$d SECOND
            UNION
            SELECT product_id FROM deals WHERE status IN ('running', 'paused') AND end_at < NOW() - INTERVAL %1$d SECOND""";
    static final String NEXT_WINDOW = """
            SELECT product_id, start_at FROM deals WHERE status = 'scheduled' AND start_at <= NOW() + INTERVAL 2 MINUTE
            UNION ALL
            SELECT product_id, end_at FROM deals WHERE status IN ('running', 'paused') AND end_at <= NOW() + INTERVAL 2 MINUTE""";

    static final String PRICE_MISMATCH = "SELECT d.product_id FROM deals d JOIN products p ON p.id = d.product_id WHERE d.status = 'running' AND p.price <> d.deal_price";

    public static void main(String[] a) throws Exception {
        switch (a[0]) {
            case "peak" -> peak(num(a[1]), num(a[2]), num(a[3]), num(a[4]), a.length > 5 ? num(a[5]) : 0);
            case "trickle" -> trickle(num(a[1]), a[2].equals("gather"));
            case "overlap" -> overlap(a[1].equals("recompute"));
            case "poison" -> poison(a[1].equals("split"), num(a[2]));
            case "reread" -> reread(a[1].equals("yes"));
            case "early" -> early(a[1].equals("again"));
            case "queries" -> queries();
            default -> throw new IllegalArgumentException(a[0]);
        }
        System.exit(0);
    }

    static void open(int connections, String sessionVariables) {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl("jdbc:mysql://mysql:3306/demo?useServerPrepStmts=true&cachePrepStmts=true" + (sessionVariables.isEmpty() ? "" : "&sessionVariables=" + sessionVariables));
        cfg.setUsername("root");
        cfg.setPassword("demo");
        cfg.setMaximumPoolSize(connections);
        cfg.setConnectionTimeout(120_000);
        cfg.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        DealBench.pool = new HikariDataSource(cfg);
    }

    // ---------- 100.000 deal cùng giờ ----------

    static void peak(int workers, int connections, int batch, int httpMs, int burners) throws Exception {
        open(connections, "");
        DealBench.prepare(ALL, 5);
        BlockingQueue<List<Long>> queue = new LinkedBlockingQueue<>();
        var wheel = new TimingWheel<Long>(TICK, 2048, ids -> chunk(ids, batch, queue));
        for (long id = DealBench.FIRST; id <= DealBench.LAST; id++) at(wheel, id, DealBench.t0);
        for (int i = 0; i < burners; i++) daemon(() -> { long x = 1; while (x != 0) x = x * 31 + 7; });

        // Phiếu dò, cứ 20 ms một phiếu hẹn sau 100 ms, để biết riêng kim trễ bao nhiêu
        List<Long> lag = Collections.synchronizedList(new ArrayList<>());
        var probe = new TimingWheel<Long>(TICK, 2048, dues -> { for (long due : dues) lag.add(System.nanoTime() - due); });
        daemon(() -> { while (true) { probe.schedule(System.nanoTime() + 100_000_000L, 100_000_000L); pause(20); } });

        boolean borrowFirst = Boolean.getBoolean("borrowFirst");       // mượn connection rồi mới gọi service: cách làm sai, để so sánh
        LongAdder batchNanos = new LongAdder(), writeNanos = new LongAdder(), batches = new LongAdder();
        Thread.sleep(Math.max(0, DealBench.t0 - 200 - System.currentTimeMillis()));
        long cpu = cpuNanos();
        DealBench.run(workers, () -> {
            while (DealBench.done.get() < DealBench.due) {
                List<Long> ids = queue.poll(100, TimeUnit.MILLISECONDS);
                if (ids == null) continue;
                long b = System.nanoTime();
                if (httpMs > 0 && !borrowFirst) Thread.sleep(httpMs);       // giả lập một lời gọi service sản phẩm cho cả lô
                long w = System.nanoTime();
                try (Connection c = DealBench.pool.getConnection()) {
                    if (httpMs > 0 && borrowFirst) Thread.sleep(httpMs);
                    c.setAutoCommit(false);
                    DealBench.committed(DealBench.startBatch(c, ids));
                }
                writeNanos.add(System.nanoTime() - w);
                batchNanos.add(System.nanoTime() - b);
                batches.increment();
            }
        });
        cpu = cpuNanos() - cpu;
        DealBench.report(workers + " worker, " + connections + " connection, lô " + batch + ", HTTP " + httpMs + " ms, " + burners + " thread tính toán");
        long[] l;
        synchronized (lag) { l = lag.stream().mapToLong(Long::longValue).sorted().toArray(); }     // thread dò vẫn đang ghi thêm
        System.out.printf("    %d lô, mỗi lô trung bình %.0f ms, riêng phần chờ connection và ghi %.0f ms | CPU của ứng dụng %,d ms | phiếu dò trễ p50 %.0f ms, p99 %.0f ms, lớn nhất %.0f ms%n",
                batches.sum(), batchNanos.sum() / 1e6 / batches.sum(), writeNanos.sum() / 1e6 / batches.sum(), cpu / 1_000_000,
                l[l.length / 2] / 1e6, l[l.length * 99 / 100] / 1e6, l[l.length - 1] / 1e6);
    }

    // ---------- Việc lẻ, đến rải rác ----------

    static void trickle(int rate, boolean gather) throws Exception {
        int n = rate * 5;
        open(16, "");
        DealBench.prepare(n, 3);
        long[] born = new long[n];
        BlockingQueue<List<Long>> queue = new LinkedBlockingQueue<>();
        List<Integer> sizes = Collections.synchronizedList(new ArrayList<>());
        var wheel = new TimingWheel<Long>(TICK, 2048, ids -> { sizes.add(ids.size()); chunk(ids, 500, queue); });
        List<Long> late = Collections.synchronizedList(new ArrayList<>());
        Thread.sleep(Math.max(0, DealBench.t0 - System.currentTimeMillis()));
        daemon(() -> {
            long begin = System.nanoTime();
            for (int i = 0; i < n; i++) {
                long due = begin + i * 1_000_000_000L / rate, left = due - System.nanoTime();
                if (left > 1_000_000) pause(left / 1_000_000);
                born[i] = System.nanoTime();
                long id = DealBench.FIRST + i;
                if (gather) wheel.schedule(id, 20_000_000L); else queue.add(List.of(id));
            }
        });
        DealBench.run(16, () -> {
            while (DealBench.done.get() < n) {
                List<Long> ids = queue.poll(100, TimeUnit.MILLISECONDS);
                if (ids == null) continue;
                try (Connection c = DealBench.pool.getConnection()) {
                    c.setAutoCommit(false);
                    DealBench.committed(DealBench.startBatch(c, ids));
                }
                long now = System.nanoTime();
                for (long id : ids) late.add((now - born[(int) (id - DealBench.FIRST)]) / 1_000_000);
            }
        });
        long[] l = late.stream().mapToLong(Long::longValue).sorted().toArray();
        System.out.printf("%,d việc mỗi giây trong 5 giây, 16 worker, %s: từ lúc phát sinh tới lúc commit p50 %,d ms, p99 %,d ms, lớn nhất %,d ms%s%n",
                rate, gather ? "gom 20 ms" : "ghi ngay từng việc", l[l.length / 2], l[l.length * 99 / 100], l[l.length - 1],
                gather ? String.format(" | mỗi lô trung bình %.0f việc", sizes.stream().mapToInt(Integer::intValue).average().orElse(0)) : "");
    }

    // ---------- Giá của bước đọc lại ----------

    static void reread(boolean yes) throws Exception {
        open(16, "");
        DealBench.prepare(ALL, 5);
        BlockingQueue<List<Long>> queue = new LinkedBlockingQueue<>();
        var wheel = new TimingWheel<Long>(TICK, 2048, ids -> chunk(ids, 500, queue));
        for (long id = DealBench.FIRST; id <= DealBench.LAST; id++) at(wheel, yes ? id - 4_000_000 : id, DealBench.t0);     // deal id trừ 4 triệu là mã sản phẩm
        DealBench.run(16, () -> {
            while (DealBench.done.get() < ALL) {
                List<Long> part = queue.poll(100, TimeUnit.MILLISECONDS);
                if (part == null) continue;
                try (Connection c = DealBench.pool.getConnection()) {
                    c.setAutoCommit(false);
                    DealBench.committed(yes ? recomputeBatch(c, part) : DealBench.startBatch(c, part));
                }
            }
        });
        DealBench.report(yes ? "phiếu mang mã sản phẩm, đọc lại rồi tính lại" : "phiếu mang mã deal, ghi thẳng");
    }

    // ---------- Phiếu chạy sớm ----------

    static void early(boolean again) throws Exception {
        open(16, "");
        DealBench.prepare(ALL, 5);
        BlockingQueue<List<Long>> queue = new LinkedBlockingQueue<>();
        var wheel = new TimingWheel<Long>(TICK, 2048, ids -> chunk(new ArrayList<>(new LinkedHashSet<>(ids)), 500, queue));
        for (long product = 900_001; product <= 1_000_000; product++) at(wheel, product, DealBench.t0 - 1_500);
        DealBench.run(16, () -> {
            while (DealBench.done.get() < ALL && System.currentTimeMillis() < DealBench.t0 + 15_000) {
                List<Long> part = queue.poll(100, TimeUnit.MILLISECONDS);
                if (part == null) continue;
                try (Connection c = DealBench.pool.getConnection()) {
                    int n = recomputeBatch(c, part, (product, dueMs) -> { if (again) at(wheel, product, dueMs); });
                    if (n > 0) DealBench.committed(n);
                }
            }
        });
        long last = DealBench.commits.stream().mapToLong(x -> x[0]).max().orElse(-1);
        System.out.printf("100.000 phiếu chạy sớm 1,5 giây, %s: bật được %,d deal%s%n", again ? "đặt lại phiếu" : "bỏ qua", DealBench.done.get(), last < 0 ? "" : String.format(", deal cuối sau giờ hẹn %,d ms", last));
    }

    // ---------- Ba deal chồng giờ trên cùng sản phẩm ----------

    /** 50.000 sản phẩm: deal A hết hạn lúc T, deal B ưu tiên cao bắt đầu lúc T, deal C ưu tiên thấp cũng bắt đầu lúc T. Kết quả đúng: A đóng, B chạy, C tạm dừng, giá là giá của B. */
    static void overlap(boolean recompute) throws Exception {
        open(17, "");
        long at = prepareOverlap();
        BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        // Phiếu có thể rơi vào hai tick liền nhau, nên chỉ dừng khi mọi phiếu đã rời wheel và mọi lô đã ghi xong
        AtomicInteger tickets = new AtomicInteger(150_000), pending = new AtomicInteger(), changed = new AtomicInteger();
        // Payload: số âm là phiếu tắt, số dương là phiếu bật. Bản tính lại chỉ mang mã sản phẩm.
        var wheel = new TimingWheel<Long>(TICK, 2048, payloads -> {
            List<Runnable> jobs = new ArrayList<>();
            if (recompute) {
                List<Long> products = new ArrayList<>(new LinkedHashSet<>(payloads));      // nhiều phiếu của một sản phẩm gộp làm một
                for (List<Long> part : parts(products, 500)) jobs.add(() -> tx(c -> changed.addAndGet(recomputeBatch(c, part))));
            } else {
                for (List<Long> part : parts(payloads.stream().filter(p -> p < 0).map(p -> -p).toList(), 500)) jobs.add(() -> tx(c -> changed.addAndGet(insist(c, () -> endOnce(c, part)))));
                for (List<Long> part : parts(payloads.stream().filter(p -> p > 0).toList(), 500)) jobs.add(() -> tx(c -> changed.addAndGet(insist(c, () -> DealBench.startOnce(c, part)))));
                Collections.shuffle(jobs, new Random(1));       // không có gì bảo đảm thứ tự giữa các lô
            }
            pending.addAndGet(jobs.size());
            tickets.addAndGet(-payloads.size());
            queue.addAll(jobs);
        });
        List<Long> payloads = new ArrayList<>();
        for (int i = 0; i < 50_000; i++) {
            long product = 950_001 + i, dealA = 4_950_001 + i, dealB = 6_000_001 + i, dealC = 6_050_001 + i;
            if (recompute) { for (int k = 0; k < 3; k++) payloads.add(product); }
            else { payloads.add(-dealA); payloads.add(dealB); payloads.add(dealC); }
        }
        Collections.shuffle(payloads, new Random(2));
        for (long p : payloads) wheel.schedule(p, TimeUnit.MILLISECONDS.toNanos(at - System.currentTimeMillis()));
        DealBench.run(16, () -> {
            while (tickets.get() > 0 || pending.get() > 0) {
                Runnable job = queue.poll(100, TimeUnit.MILLISECONDS);
                if (job == null) continue;
                job.run();
                pending.decrementAndGet();
            }
        });
        long took = System.currentTimeMillis() - at;
        try (Connection c = DealBench.pool.getConnection()) {
            System.out.printf("%s: 150.000 phiếu của 50.000 sản phẩm, xong sau %,d ms, đổi trạng thái %,d deal, thử lại %d lần%n", recompute ? "tính lại theo sản phẩm" : "làm theo từng phiếu", took, changed.get(), DealBench.retries.get());
            System.out.printf("    sản phẩm có giá sai: %,d | sản phẩm có từ hai deal cùng chạy: %,d | sản phẩm không có deal nào chạy: %,d%n",
                    count(c, "SELECT COUNT(*) FROM products WHERE id > 950000 AND price <> 70000"),
                    count(c, "SELECT COUNT(*) FROM (SELECT product_id FROM deals WHERE product_id > 950000 AND status = 'running' GROUP BY product_id HAVING COUNT(*) > 1) t"),
                    50_000 - count(c, "SELECT COUNT(DISTINCT product_id) FROM deals WHERE product_id > 950000 AND status = 'running'"));
            cleanOverlap(c);
        }
    }

    static long prepareOverlap() throws Exception {
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) {
            st.execute("SET SESSION sql_log_bin = 0");
            cleanOverlap(c);
            long at = (System.currentTimeMillis() / 1000 + 25) * 1000;
            String t = "FROM_UNIXTIME(" + at / 1000 + ")";
            st.executeUpdate("UPDATE deals SET status = 'running', start_at = NOW() - INTERVAL 1 DAY, end_at = " + t + " WHERE id BETWEEN 4950001 AND 5000000");
            st.executeUpdate("UPDATE products SET price = 80000 WHERE id > 950000");
            String insert = "INSERT INTO deals (id, product_id, deal_price, start_at, end_at, status, priority, qty_max, updated_at) SELECT id + %d, product_id, %d, " + t + ", " + t + " + INTERVAL 1 DAY, 'scheduled', %d, 100, NOW() FROM deals WHERE id BETWEEN 4950001 AND 5000000";
            st.executeUpdate(String.format(insert, 1_050_000, 70_000, 200));
            st.executeUpdate(String.format(insert, 1_100_000, 60_000, 50));
            if (at - System.currentTimeMillis() < 3_000) throw new IllegalStateException("chuẩn bị dữ liệu quá lâu");
            return at;
        }
    }

    static void cleanOverlap(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("SET SESSION sql_log_bin = 0");
            st.executeUpdate("DELETE FROM deals WHERE id BETWEEN 6000001 AND 6100000");
            st.executeUpdate("UPDATE deals SET status = 'scheduled', start_at = NOW() + INTERVAL 15 DAY, end_at = NOW() + INTERVAL 20 DAY WHERE id BETWEEN 4950001 AND 5000000");
            st.executeUpdate("UPDATE products SET price = base_price WHERE id > 950000");
        }
    }

    /** Tắt một lô theo lệnh: đóng deal, trả giá về giá gốc. */
    static int endOnce(Connection c, List<Long> ids) throws SQLException {
        try (Statement st = c.createStatement()) {
            int n = st.executeUpdate("UPDATE deals SET status = 'ended', updated_at = NOW() WHERE id IN (" + DealBench.in(ids) + ") AND status IN ('running', 'paused')");
            st.executeUpdate("UPDATE products p JOIN deals d ON d.product_id = p.id SET p.price = p.base_price WHERE d.id IN (" + DealBench.in(ids) + ")");
            c.commit();
            return n;
        }
    }

    interface Attempt { int run() throws SQLException; }

    /** Gặp deadlock thì thử lại ngay, tối đa 200 lần. */
    static int insist(Connection c, Attempt attempt) throws SQLException {
        for (int i = 1; ; i++) {
            try { return attempt.run(); }
            catch (SQLException e) { c.rollback(); if (i == 200) throw e; DealBench.retries.incrementAndGet(); }
        }
    }

    /**
     * Tính lại một lô sản phẩm: đọc mọi deal còn mở, tính trong ứng dụng, rồi mới mở transaction để ghi phần chênh lệch.
     * Câu UPDATE nào cũng kèm trạng thái cũ. Sửa được ít dòng hơn dự kiến nghĩa là có bên khác vừa đổi, nên bỏ lượt này và đọc lại.
     */
    static int recomputeBatch(Connection c, List<Long> products) throws SQLException { return recomputeBatch(c, products, (product, dueMs) -> { }); }

    /** again: gọi cho mỗi mốc còn nằm trong một phút tới, để phiếu chạy sớm được đặt lại đúng giờ. */
    static int recomputeBatch(Connection c, List<Long> products, BiConsumer<Long, Long> again) throws SQLException {
        String in = DealBench.in(products);
        for (int attempt = 1; ; attempt++) {
            Map<Long, List<Recompute.Deal>> byProduct = new HashMap<>();
            c.setAutoCommit(true);
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT id, product_id, deal_price, priority, status, UNIX_TIMESTAMP(start_at) * 1000, UNIX_TIMESTAMP(end_at) * 1000 FROM deals WHERE product_id IN (" + in + ") AND status IN ('scheduled', 'running', 'paused')")) {
                while (rs.next()) byProduct.computeIfAbsent(rs.getLong(2), k -> new ArrayList<>()).add(new Recompute.Deal(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getInt(4), rs.getString(5), rs.getLong(6), rs.getLong(7)));
            }
            long now = System.currentTimeMillis();
            Map<List<String>, List<Long>> updates = new TreeMap<>((x, y) -> x.toString().compareTo(y.toString()));
            for (var deals : byProduct.values())
                for (var ch : Recompute.changes(deals, now)) updates.computeIfAbsent(List.of(ch.deal().status(), ch.to()), k -> new ArrayList<>()).add(ch.deal().id());
            for (var deals : byProduct.values())
                for (var d : deals)
                    for (long mark : new long[]{d.startMs(), d.endMs()}) if (mark > now && mark <= now + 60_000) again.accept(d.productId(), mark);
            if (updates.isEmpty()) return 0;

            c.setAutoCommit(false);
            try (Statement st = c.createStatement()) {
                int changed = 0, expected = 0;
                for (var u : updates.entrySet()) {
                    Collections.sort(u.getValue());         // mọi worker khóa theo cùng thứ tự
                    expected += u.getValue().size();
                    changed += st.executeUpdate("UPDATE deals SET status = '" + u.getKey().get(1) + "', updated_at = NOW() WHERE id IN (" + DealBench.in(u.getValue()) + ") AND status = '" + u.getKey().get(0) + "'");
                }
                if (changed < expected && attempt < 20) { c.rollback(); DealBench.retries.incrementAndGet(); continue; }
                st.executeUpdate("UPDATE products p LEFT JOIN deals d ON d.product_id = p.id AND d.status = 'running' SET p.price = COALESCE(d.deal_price, p.base_price) WHERE p.id IN (" + in + ")");
                c.commit();
                return changed;
            } catch (SQLException e) {
                c.rollback();
                if (attempt >= 20) throw e;
                DealBench.retries.incrementAndGet();
            }
        }
    }

    // ---------- Một vài deal làm hỏng cả lô ----------

    static void poison(boolean split, int bad) throws Exception {
        open(17, "");
        List<Long> ids = new ArrayList<>();
        for (long id = DealBench.FIRST; id <= DealBench.LAST; id++) ids.add(id);
        Collections.shuffle(ids, new Random(3));
        List<Long> badIds = List.copyOf(ids.subList(0, bad));
        Collections.sort(ids);
        DealBench.prepare(ALL, 5);
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) { st.executeUpdate("UPDATE deals SET deal_price = -1 WHERE id IN (" + DealBench.in(badIds) + ")"); }

        BlockingQueue<List<Long>> queue = new LinkedBlockingQueue<>();
        for (List<Long> part : parts(ids, 500)) queue.add(part);
        Thread.sleep(Math.max(0, DealBench.t0 - System.currentTimeMillis()));
        long stopAt = DealBench.t0 + 30_000;
        AtomicInteger stuck = new AtomicInteger(), transactions = new AtomicInteger();
        ConcurrentLinkedQueue<Long> rejected = new ConcurrentLinkedQueue<>();
        DealBench.run(16, () -> {
            try (Connection c = DealBench.pool.getConnection()) {
                c.setAutoCommit(false);
                for (List<Long> part; (part = queue.poll()) != null && System.currentTimeMillis() < stopAt; ) {
                    if (split) { DealBench.committed(startOrSplit(c, part, transactions, rejected)); continue; }
                    for (boolean first = true; System.currentTimeMillis() < stopAt; first = false) {
                        transactions.incrementAndGet();
                        try { DealBench.committed(DealBench.startOnce(c, part)); if (!first) stuck.decrementAndGet(); break; }
                        catch (SQLException e) { c.rollback(); if (first) stuck.incrementAndGet(); Thread.sleep(4); }
                    }
                }
            }
        });
        long last = DealBench.commits.stream().mapToLong(x -> x[0]).max().orElse(0);
        System.out.printf("%d deal hỏng, %s: xong %,d deal, lô cuối commit sau %,d ms, %,d transaction | %s%n", bad, split ? "thử lại có giới hạn rồi chia đôi lô" : "thử lại mãi, cách nhau 4 ms", DealBench.done.get(), last, transactions.get(),
                split ? rejected.size() + " deal tách riêng, đúng danh sách: " + new java.util.HashSet<>(rejected).equals(new java.util.HashSet<>(badIds))
                        : "sau 30 giây còn " + stuck.get() + "/16 worker kẹt, " + String.format("%,d", ALL - DealBench.done.get()) + " deal chưa xong, " + queue.size() + " lô chưa ai nhận");
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) { st.executeUpdate("UPDATE deals SET deal_price = 80000 WHERE id IN (" + DealBench.in(badIds) + ")"); }
    }

    /** Lỗi tạm thời thì thử lại vài lần. Lỗi nằm ở dữ liệu thì chia đôi cho tới khi tách được đúng deal hỏng. */
    static int startOrSplit(Connection c, List<Long> ids, AtomicInteger transactions, ConcurrentLinkedQueue<Long> rejected) throws SQLException, InterruptedException {
        for (int attempt = 1; ; attempt++) {
            transactions.incrementAndGet();
            try {
                return DealBench.startOnce(c, ids);
            } catch (SQLException e) {
                c.rollback();
                boolean temporary = e.getErrorCode() == 1213 || e.getErrorCode() == 1205;      // deadlock, chờ khóa quá lâu
                if (!temporary) break;
                if (attempt == 3) throw e;                  // để job đối soát nhặt lại
                Thread.sleep(ThreadLocalRandom.current().nextInt(50, 150) * attempt);
            }
        }
        if (ids.size() == 1) {
            rejected.add(ids.get(0));                       // chạy thật thì ghi log và tăng metric ở đây
            return 0;
        }
        int mid = ids.size() / 2;
        return startOrSplit(c, ids.subList(0, mid), transactions, rejected) + startOrSplit(c, ids.subList(mid, ids.size()), transactions, rejected);
    }

    // ---------- Câu query của job đối soát và của bản nạp theo cửa sổ ----------

    static void queries() throws Exception {
        open(2, "");
        DealBench.prepare(1, 5);                            // đưa mọi deal về tương lai, trừ một deal
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE deals SET start_at = NOW() + INTERVAL 15 DAY WHERE id = " + DealBench.FIRST);
            time(c, "đối soát, không có deal nào quá giờ", String.format(OVERDUE, 60));
            time(c, "nạp lịch 2 phút tới, không có lịch nào", NEXT_WINDOW);
            time(c, "đối soát giá, 200.000 deal đang chạy", PRICE_MISMATCH);
            st.execute("SET SESSION sql_log_bin = 0");
            st.executeUpdate("UPDATE deals SET start_at = NOW() - INTERVAL 5 MINUTE WHERE id >= " + DealBench.FIRST);
            time(c, "đối soát, 100.000 deal quá giờ", String.format(OVERDUE, 60));
            time(c, "nạp lịch 2 phút tới, 100.000 lịch", NEXT_WINDOW);
            st.executeUpdate("UPDATE deals SET start_at = NOW() + INTERVAL 15 DAY WHERE id >= " + DealBench.FIRST);
        }
    }

    static void time(Connection c, String name, String sql) throws SQLException {
        double[] ms = new double[9];
        int rows = 0;
        for (int i = 0; i < ms.length; i++) {
            long b = System.nanoTime();
            rows = DealBench.ids(c, sql).size();
            ms[i] = (System.nanoTime() - b) / 1e6;
        }
        Arrays.sort(ms);
        System.out.printf("%-42s %,d dòng, trung vị %,.1f ms (min %,.1f, max %,.1f)%n", name, rows, ms[4], ms[0], ms[8]);
    }

    // ---------- Phần dùng chung ----------

    static void at(TimingWheel<Long> wheel, long payload, long dueMs) { wheel.schedule(payload, TimeUnit.MILLISECONDS.toNanos(dueMs - System.currentTimeMillis())); }

    static <T> List<List<T>> parts(List<T> all, int size) {
        List<List<T>> r = new ArrayList<>();
        for (int i = 0; i < all.size(); i += size) r.add(all.subList(i, Math.min(i + size, all.size())));
        return r;
    }

    static void chunk(List<Long> ids, int batch, BlockingQueue<List<Long>> queue) {
        List<Long> sorted = new ArrayList<>(ids);
        Collections.sort(sorted);
        queue.addAll(parts(sorted, batch));
    }

    interface Work { void run(Connection c) throws SQLException; }

    static void tx(Work work) {
        try (Connection c = DealBench.pool.getConnection()) { c.setAutoCommit(false); work.run(c); } catch (SQLException e) { throw new IllegalStateException(e); }
    }

    static long count(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) { rs.next(); return rs.getLong(1); }
    }

    static void daemon(Runnable r) { Thread t = new Thread(r); t.setDaemon(true); t.start(); }

    static void pause(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }

    static long cpuNanos() { return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getProcessCpuTime(); }

    static int num(String s) { return Integer.parseInt(s); }
}
