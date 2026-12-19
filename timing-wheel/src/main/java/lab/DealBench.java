package lab;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Nhiều deal cùng đến giờ bật: so ba cách tìm và xử lý.
 * scan: một lượt quét tốn gì khi không có deal nào đến hạn.
 * naive N: bản quét cũ, một câu query gộp mọi điều kiện, xử lý từng deal trên một thread.
 * poll W B MS: bản quét viết tốt, W worker tự tìm và tự ghi bằng SKIP LOCKED, lô B, MS mili giây hỏi lại một lần.
 * dispatch W B MS: một worker đi tìm, giao lô B cho W worker ghi.
 * memory W B: giữ lịch trong timing wheel, W worker, lô B.
 *
 * poll, dispatch và memory dùng chung hàm startBatch, nên chênh lệch chỉ nằm ở bước tìm deal đến hạn.
 */
public class DealBench {

    static final long FIRST = 4_900_001, LAST = 5_000_000;
    static final String NAIVE_SCAN = """
            SELECT d.id FROM deals d LEFT JOIN products p ON p.id = d.product_id
            WHERE (d.status = 'scheduled' AND d.start_at <= NOW())
               OR (d.status = 'running' AND d.end_at <= NOW())
               OR (d.status = 'paused' AND d.end_at <= NOW())
               OR (d.status = 'running' AND d.deal_price <> p.price)
               OR (d.status = 'running' AND d.qty_sold >= d.qty_max)""";
    /** Bỏ hai nhánh không phụ thuộc giờ: vẫn là OR, và cùng ý nghĩa viết bằng UNION ALL. */
    static final String THREE_OR = """
            SELECT id FROM deals
            WHERE (status = 'scheduled' AND start_at <= NOW())
               OR (status = 'running' AND end_at <= NOW())
               OR (status = 'paused' AND end_at <= NOW())""";
    static final String THREE_UNION = """
            SELECT id FROM deals WHERE status = 'scheduled' AND start_at <= NOW()
            UNION ALL SELECT id FROM deals WHERE status = 'running' AND end_at <= NOW()
            UNION ALL SELECT id FROM deals WHERE status = 'paused' AND end_at <= NOW()""";
    static final String DUE_START = "SELECT id FROM deals WHERE status = 'scheduled' AND start_at <= NOW() ORDER BY start_at, id LIMIT ";
    static final String DUE_END = "SELECT id FROM deals WHERE status = 'running' AND end_at <= NOW() ORDER BY end_at, id LIMIT ";

    static HikariDataSource pool;
    static int due;
    static long t0;                                     // giờ hẹn, tính bằng mili giây
    static final AtomicInteger done = new AtomicInteger(), retries = new AtomicInteger();
    static final java.util.concurrent.atomic.LongAdder foundNanos = new java.util.concurrent.atomic.LongAdder(), found = new java.util.concurrent.atomic.LongAdder();
    static final List<long[]> commits = new ArrayList<>();   // {độ trễ so với giờ hẹn, số deal trong lô}

    public static void main(String[] args) throws Exception {
        int workers = args.length > 1 && !args[0].equals("naive") ? Integer.parseInt(args[1]) : 1;
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl("jdbc:mysql://mysql:3306/demo?rewriteBatchedStatements=true&useServerPrepStmts=true&cachePrepStmts=true");
        cfg.setUsername("root");
        cfg.setPassword("demo");
        cfg.setMaximumPoolSize(workers + 1);
        cfg.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        pool = new HikariDataSource(cfg);
        switch (args[0]) {
            case "scan" -> scan();
            case "naive" -> { prepare(Integer.parseInt(args[1]), 5); naive(); }
            case "poll" -> { prepare((int) (LAST - FIRST + 1), 5); poll(workers, Integer.parseInt(args[2]), Integer.parseInt(args[3])); }
            case "dispatch" -> { prepare((int) (LAST - FIRST + 1), 5); dispatch(workers, Integer.parseInt(args[2]), Integer.parseInt(args[3])); }
            case "memory" -> memory(workers, Integer.parseInt(args[2]));
            default -> throw new IllegalArgumentException(args[0]);
        }
        pool.close();
        System.exit(0);
    }

    /** Đưa nhóm deal về trạng thái chờ, hẹn cùng một giây, cách hiện tại leadSeconds giây. */
    static void prepare(int count, int leadSeconds) throws SQLException {
        due = count;
        try (Connection c = pool.getConnection(); Statement st = c.createStatement()) {
            st.execute("SET SESSION sql_log_bin = 0");
            st.executeUpdate("UPDATE products SET price = base_price WHERE id > 900000");
            st.executeUpdate("UPDATE deals SET status = 'scheduled', start_at = NOW() + INTERVAL 15 DAY WHERE id >= " + FIRST);
            t0 = (System.currentTimeMillis() / 1000 + leadSeconds + 10) * 1000;
            st.executeUpdate("UPDATE deals SET start_at = FROM_UNIXTIME(" + t0 / 1000 + ") WHERE id BETWEEN " + FIRST + " AND " + (FIRST + count - 1));
            st.execute("SET SESSION sql_log_bin = 1");
        }
        long left = t0 - System.currentTimeMillis();
        if (left < leadSeconds * 1000L) throw new IllegalStateException("chuẩn bị dữ liệu quá lâu, tăng leadSeconds");
    }

    // ---------- 1. Bản quét cũ ----------

    static void naive() throws Exception {
        try (Connection c = pool.getConnection()) {
            while (done.get() < due) {
                long begin = System.nanoTime();
                List<Long> ids = ids(c, NAIVE_SCAN);
                if (!ids.isEmpty()) System.out.printf("một lượt quét tìm được %d deal, riêng câu query mất %d ms%n", ids.size(), (System.nanoTime() - begin) / 1_000_000);
                for (long id : ids) {
                    startOne(c, id);
                    committed(1);
                }
                if (ids.isEmpty()) Thread.sleep(Math.max(0, 5_000 - (System.nanoTime() - begin) / 1_000_000));
            }
        }
        report("bản quét cũ, từng deal, 1 thread");
    }

    /** Năm câu cho mỗi deal, mỗi câu tự commit. */
    static void startOne(Connection c, long id) throws SQLException {
        one(c, "SELECT SUM(qty) FROM deal_orders WHERE deal_id = ?", id);
        long[] deal = one(c, "SELECT product_id, deal_price FROM deals WHERE id = ?", id);
        one(c, "SELECT available, price FROM products WHERE id = ?", deal[0]);
        update(c, "UPDATE products SET price = ? WHERE id = ?", deal[1], deal[0]);
        update(c, "UPDATE deals SET status = 'running', updated_at = NOW() WHERE id = ?", id);
    }

    // ---------- 2. Bản quét viết tốt ----------

    static void poll(int workers, int batch, int intervalMs) throws Exception {
        run(workers, () -> {
            try (Connection c = pool.getConnection()) {
                c.setAutoCommit(false);
                while (done.get() < due) {
                    long b = System.nanoTime();
                    List<Long> ids = ids(c, DUE_START + batch + " FOR UPDATE SKIP LOCKED");
                    if (!ids.isEmpty()) { foundNanos.add(System.nanoTime() - b); found.increment(); }
                    if (ids.isEmpty()) {
                        c.commit();
                        Thread.sleep(intervalMs);
                    } else {
                        committed(startBatch(c, ids));
                    }
                }
            }
        });
        report("quét viết tốt, " + workers + " worker, lô " + batch + ", mỗi " + intervalMs + " ms");
        System.out.printf("    câu SELECT ... SKIP LOCKED khi có dòng: %d lượt, trung bình %.1f ms%n", found.sum(), foundNanos.sum() / 1e6 / found.sum());
    }

    /**
     * Một worker đi tìm, không khóa dòng, chỉ nhớ đã giao tới deal nào. W worker còn lại chỉ ghi.
     * Deal giao rồi mà ghi lỗi thì cần một lượt quét lại từ đầu, lab bỏ qua phần này.
     */
    static void dispatch(int workers, int batch, int intervalMs) throws Exception {
        BlockingQueue<List<Long>> queue = new LinkedBlockingQueue<>();
        Thread finder = new Thread(() -> {
            String sql = "SELECT id, UNIX_TIMESTAMP(start_at) FROM deals WHERE status = 'scheduled' AND start_at <= NOW() AND start_at >= FROM_UNIXTIME(?) AND (start_at > FROM_UNIXTIME(?) OR id > ?) ORDER BY start_at, id LIMIT 10000";
            long lastAt = 0, lastId = 0;
            try (Connection c = pool.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
                while (done.get() < due) {
                    ps.setLong(1, lastAt);
                    ps.setLong(2, lastAt);
                    ps.setLong(3, lastId);
                    List<Long> ids = new ArrayList<>();
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) { ids.add(lastId = rs.getLong(1)); lastAt = rs.getLong(2); }
                    }
                    for (int i = 0; i < ids.size(); i += batch) queue.add(ids.subList(i, Math.min(i + batch, ids.size())));
                    if (ids.size() < 10_000) Thread.sleep(intervalMs);
                }
            } catch (Exception e) { e.printStackTrace(); System.exit(1); }
        }, "finder");
        finder.start();
        write(workers, queue);
        finder.join();
        report("một worker tìm, " + workers + " worker ghi, lô " + batch + ", mỗi " + intervalMs + " ms");
    }

    // ---------- 3. Lịch trong bộ nhớ ----------

    static void memory(int workers, int batch) throws Exception {
        prepare((int) (LAST - FIRST + 1), 25);
        BlockingQueue<List<Long>> queue = new LinkedBlockingQueue<>();
        var wheel = new TimingWheel<Long>(10_000_000L, 2048, ids -> {
            for (int i = 0; i < ids.size(); i += batch) queue.add(ids.subList(i, Math.min(i + batch, ids.size())));
        });
        long begin = System.nanoTime();
        int tickets = 0;
        try (Connection c = pool.getConnection(); Statement st = c.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            st.setFetchSize(Integer.MIN_VALUE);         // đọc từng dòng, không gom cả bảng vào bộ nhớ
            try (ResultSet rs = st.executeQuery("SELECT id, status, UNIX_TIMESTAMP(start_at) * 1000, UNIX_TIMESTAMP(end_at) * 1000 FROM deals WHERE status IN ('scheduled', 'running', 'paused')")) {
                while (rs.next()) {
                    long now = System.currentTimeMillis();      // đọc lại ở từng dòng: nạp mất vài giây, đọc một lần thì lịch trễ theo
                    if (rs.getString(2).equals("scheduled")) { wheel.schedule(rs.getLong(1), TimeUnit.MILLISECONDS.toNanos(rs.getLong(3) - now)); tickets++; }
                    wheel.schedule(-rs.getLong(1), TimeUnit.MILLISECONDS.toNanos(rs.getLong(4) - now));     // số âm: lịch tắt deal
                    tickets++;
                }
            }
        }
        System.out.printf("nạp %,d lịch từ database vào wheel: %d ms, còn %d ms tới giờ hẹn%n", tickets, (System.nanoTime() - begin) / 1_000_000, t0 - System.currentTimeMillis());
        write(workers, queue);
        wheel.close();
        report("lịch trong bộ nhớ, " + workers + " worker, lô " + batch);
    }

    // ---------- Phần dùng chung ----------

    static void write(int workers, BlockingQueue<List<Long>> queue) throws InterruptedException {
        run(workers, () -> {
            try (Connection c = pool.getConnection()) {
                c.setAutoCommit(false);
                while (done.get() < due) {
                    List<Long> ids = queue.poll(200, TimeUnit.MILLISECONDS);
                    if (ids != null) committed(startBatch(c, ids));
                }
            }
        });
    }

    /**
     * Bật một lô trong một transaction. Deal nào không còn ở trạng thái chờ, hoặc vừa bị đổi sang giờ khác, thì bỏ qua.
     * Chừa một giây vì đồng hồ của ứng dụng và của database có thể lệch nhau.
     */
    static int startBatch(Connection c, List<Long> ids) throws SQLException {
        for (int attempt = 1; ; attempt++) {
            try {
                return startOnce(c, ids);
            } catch (SQLException e) {
                c.rollback();
                if (attempt == 5) throw e;
                retries.incrementAndGet();
            }
        }
    }

    static int startOnce(Connection c, List<Long> ids) throws SQLException {
        String in = in(ids);
        try (Statement st = c.createStatement()) {
            int n = st.executeUpdate("UPDATE deals SET status = 'running', updated_at = NOW() WHERE id IN (" + in + ") AND status = 'scheduled' AND start_at <= NOW() + INTERVAL 1 SECOND");
            st.executeUpdate("UPDATE products p JOIN deals d ON d.product_id = p.id SET p.price = d.deal_price WHERE d.id IN (" + in + ") AND d.status = 'running'");
            c.commit();
            return n;
        }
    }

    static String in(List<Long> ids) { return ids.stream().map(String::valueOf).collect(Collectors.joining(",")); }

    static void scan() throws Exception {
        try (Connection c = pool.getConnection(); Statement st = c.createStatement()) {
            st.execute("SET SESSION sql_log_bin = 0");
            st.executeUpdate("UPDATE products SET price = base_price WHERE id > 900000");
            st.executeUpdate("UPDATE deals SET status = 'scheduled', start_at = NOW() + INTERVAL 15 DAY WHERE id >= " + FIRST);
            for (String[] q : new String[][]{{"một câu 5 nhánh OR", NAIVE_SCAN}, {"OR, chỉ 3 nhánh theo giờ", THREE_OR}, {"UNION ALL 3 nhánh", THREE_UNION}, {"tìm deal cần bật", DUE_START + 500}, {"tìm deal cần tắt", DUE_END + 500}}) {
                double[] ms = new double[9];
                long rows = 0;
                for (int i = 0; i < ms.length; i++) {
                    st.execute("FLUSH STATUS");
                    long b = System.nanoTime();
                    int found = ids(c, q[1]).size();
                    ms[i] = (System.nanoTime() - b) / 1e6;
                    if (found != 0) throw new IllegalStateException("đáng lẽ không có deal nào đến hạn: " + found);
                    rows = handlerReads(c);
                }
                Arrays.sort(ms);
                System.out.printf("%-25s không có deal đến hạn: trung vị %,.2f ms (min %,.2f, max %,.2f), đọc %,d dòng hoặc mục index%n", q[0], ms[4], ms[0], ms[8], rows);
            }
            for (String q : new String[]{NAIVE_SCAN, THREE_OR, DUE_START + 500}) {
                try (ResultSet rs = st.executeQuery("EXPLAIN FORMAT=TREE " + q)) { rs.next(); System.out.println(rs.getString(1)); }
            }
        }
    }

    static long handlerReads(Connection c) throws SQLException {
        long sum = 0;
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SHOW SESSION STATUS LIKE 'Handler_read%'")) {
            while (rs.next()) sum += rs.getLong(2);
        }
        return sum;
    }

    interface Job { void run() throws Exception; }

    static void run(int workers, Job job) throws InterruptedException {
        Thread[] t = new Thread[workers];
        for (int i = 0; i < workers; i++) {
            t[i] = new Thread(() -> {
                try { job.run(); } catch (Exception e) { e.printStackTrace(); System.exit(1); }
            }, "worker-" + i);
            t[i].start();
        }
        for (Thread x : t) x.join();
    }

    static void committed(int n) {
        long late = System.currentTimeMillis() - t0;
        synchronized (commits) { commits.add(new long[]{late, n}); }
        done.addAndGet(n);
    }

    static void report(String name) throws SQLException {
        commits.sort((a, b) -> Long.compare(a[0], b[0]));
        long half = 0, seen = 0, total = commits.stream().mapToLong(x -> x[1]).sum();
        for (long[] x : commits) { seen += x[1]; if (seen >= total / 2) { half = x[0]; break; } }
        long first = commits.get(0)[0], last = commits.get(commits.size() - 1)[0];
        try (Connection c = pool.getConnection()) {
            long ok = one(c, "SELECT COUNT(*) FROM deals d JOIN products p ON p.id = d.product_id WHERE d.id >= ? AND d.status = 'running' AND p.price = d.deal_price", FIRST)[0];
            System.out.printf("%s: lô đầu xong sau %,d ms, một nửa sau %,d ms, hết %,d deal sau %,d ms, %,.0f deal mỗi giây | đúng trạng thái và giá: %,d | retry: %d%n",
                    name, first, half, total, last, total * 1000.0 / Math.max(1, last - Math.max(0, first)), ok, retries.get());
        }
    }

    static List<Long> ids(Connection c, String sql) throws SQLException {
        List<Long> r = new ArrayList<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            while (rs.next()) r.add(rs.getLong(1));
        }
        return r;
    }

    static long[] one(Connection c, String sql, long arg) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setLong(1, arg);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long[] r = new long[rs.getMetaData().getColumnCount()];
                for (int i = 0; i < r.length; i++) r[i] = rs.getLong(i + 1);
                return r;
            }
        }
    }

    static void update(Connection c, String sql, long... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setLong(i + 1, args[i]);
            ps.executeUpdate();
        }
    }
}
