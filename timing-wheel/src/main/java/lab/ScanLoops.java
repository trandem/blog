package lab;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

/**
 * Bốn câu quét chạy song song, mỗi câu một nhịp riêng.
 * Kiểm tra: người bán liên tục đặt deal bắt đầu sau 5 tới 30 giây, hỏi deal được bật trễ bao nhiêu ở từng chu kỳ quét.
 */
final class ScanLoops implements AutoCloseable {

    record Scan(String name, Duration every, String sql) {}

    static final String DEALS = System.getProperty("deals", "deals"), PRODUCTS = System.getProperty("products", "products");

    static List<Scan> scans(Duration timeScan) {
        return List.of(
                new Scan("tới giờ bật", timeScan, "SELECT id FROM " + DEALS + " WHERE status = 'scheduled' AND start_at <= NOW() ORDER BY start_at, id LIMIT 10000"),
                new Scan("tới giờ tắt", timeScan, "SELECT id FROM " + DEALS + " WHERE status IN ('running', 'paused') AND end_at <= NOW() LIMIT 10000"),
                new Scan("bán hết suất", Duration.ofMinutes(1), "SELECT id FROM " + DEALS + " WHERE status = 'running' AND qty_sold >= qty_max LIMIT 10000"),
                new Scan("giá lệch", Duration.ofMinutes(5), "SELECT d.id FROM " + DEALS + " d JOIN " + PRODUCTS + " p ON p.id = d.product_id WHERE d.status = 'running' AND d.deal_price <> p.price LIMIT 10000"));
    }

    private final ScheduledExecutorService pool;
    private final Set<Long> pending = ConcurrentHashMap.newKeySet();       // deal đã giao mà worker chưa ghi xong
    private final BlockingQueue<Long> queue;
    private final DataSource db;

    ScanLoops(DataSource db, BlockingQueue<Long> queue, List<Scan> scans) {
        this.db = db;
        this.queue = queue;
        this.pool = Executors.newScheduledThreadPool(scans.size());
        for (Scan s : scans) pool.scheduleWithFixedDelay(() -> scanOnce(s), 0, s.every().toMillis(), TimeUnit.MILLISECONDS);
    }

    private void scanOnce(Scan s) {
        long begin = System.nanoTime();
        try (Connection c = db.getConnection(); Statement st = c.createStatement(); ResultSet rs = st.executeQuery(s.sql())) {
            while (rs.next()) {
                long id = rs.getLong(1);
                if (pending.add(id)) queue.add(id);     // lượt sau gặp lại deal đang chờ thì bỏ qua
            }
            long ms = (System.nanoTime() - begin) / 1_000_000;
            if (ms > 1_000) System.out.printf("    câu \"%s\" mất %,d ms%n", s.name(), ms);
        } catch (Exception e) {
            System.err.println("câu quét \"" + s.name() + "\" lỗi: " + e);     // để lọt ra ngoài thì executor ngừng chạy câu này, không báo gì
        }
    }

    /** Worker gọi sau khi ghi xong hoặc bỏ cuộc, để deal được quét lại nếu vẫn chưa đổi trạng thái. */
    void done(List<Long> ids) { ids.forEach(pending::remove); }

    @Override
    public void close() { pool.shutdownNow(); }

    public static void main(String[] a) throws Exception {
        long everyMs = Long.parseLong(a[0]);
        int deals = Integer.parseInt(a[1]);
        PeakBench.open(8, "");
        BlockingQueue<Long> queue = new LinkedBlockingQueue<>();
        List<Long> late = new ArrayList<>();
        List<Long> ids;
        try (Connection c = DealBench.pool.getConnection()) { ids = DealBench.ids(c, "SELECT id FROM " + DEALS + " WHERE status = 'scheduled' AND start_at > NOW() + INTERVAL 1 DAY LIMIT " + deals); }
        Set<Long> own = Set.copyOf(ids);
        try (var loops = new ScanLoops(DealBench.pool, queue, scans(Duration.ofMillis(everyMs)))) {
            PeakBench.daemon(() -> {        // người bán: trong 30 giây, mỗi lúc lại đặt một deal bắt đầu sau 5 tới 30 giây
                var r = new Random(5);
                try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) {
                    for (int i = 0; i < deals; i++) {
                        long b = System.nanoTime();
                        st.executeUpdate("UPDATE " + DEALS + " SET start_at = NOW() + INTERVAL " + (5 + r.nextInt(26)) + " SECOND WHERE id = " + ids.get(i));
                        long ms = (System.nanoTime() - b) / 1_000_000;
                        if (ms > 1_000) System.out.printf("    một lần đặt deal mất %,d ms%n", ms);
                        Thread.sleep(30_000 / deals);
                    }
                } catch (Exception e) { e.printStackTrace(); System.exit(1); }
            });
            while (late.size() < deals) {
                List<Long> batch = new ArrayList<>();
                batch.add(queue.take());
                queue.drainTo(batch, 499);
                List<Long> mine = batch.stream().filter(own::contains).toList();       // deal sót lại của lượt đo trước thì không tính
                try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) {
                    try (ResultSet rs = st.executeQuery("SELECT ROUND((UNIX_TIMESTAMP(NOW(3)) - UNIX_TIMESTAMP(start_at)) * 1000) FROM " + DEALS + " WHERE status = 'scheduled' AND id IN (" + (mine.isEmpty() ? "0" : DealBench.in(mine)) + ")")) { while (rs.next()) late.add(rs.getLong(1)); }
                    st.executeUpdate("UPDATE " + DEALS + " SET status = 'running', updated_at = NOW() WHERE id IN (" + DealBench.in(batch) + ") AND status = 'scheduled'");
                }
                loops.done(batch);
            }
        }
        Collections.sort(late);
        System.out.printf("quét mỗi %,d ms, %d deal đặt sát giờ: trễ trung vị %,d ms, p99 %,d ms, lớn nhất %,d ms%n", everyMs, deals, late.get(late.size() / 2), late.get(late.size() * 99 / 100), late.get(late.size() - 1));
        System.exit(0);
    }
}
