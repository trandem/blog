package lab;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Một instance đầy đủ: nạp lịch từ database, giữ lease, chỉ leader mới giao phiếu cho worker.
 * Phiếu chỉ mang mã sản phẩm. Worker đọc lại deal từ database rồi tính lại, nên phiếu cũ hay phiếu trùng không gây hại.
 *
 * Instance prepare LEAD                 hẹn 100.000 deal vào LEAD giây nữa, in ra mốc giờ
 * Instance run TÊN LEASE_MS T [SỰ_CỐ MS]   SỰ_CỐ xảy ra sau T đúng MS mili giây: kill, stop (đứng 15 giây rồi chạy tiếp), lost (đứng hẳn, kết nối tới database vẫn mở), term (tắt êm)
 * Instance report T                     đếm kết quả trong database và trong sổ audit
 */
public class Instance {

    static String name;
    static long leaseMs, t;
    static volatile long leaderUntil = System.nanoTime() - 1;
    static volatile boolean stopping;
    static final BlockingQueue<List<Long>> queue = new LinkedBlockingQueue<>();
    static final AtomicInteger changed = new AtomicInteger(), dropped = new AtomicInteger(), working = new AtomicInteger();
    static final AtomicLong lastCommit = new AtomicLong(), slowest = new AtomicLong();

    /**
     * Việc dở dang lúc lên thay. NOW() của MySQL bỏ phần lẻ của giây, và đồng hồ hai bên có thể lệch nhau, nên lấy dư 2 giây về phía tương lai.
     * Sản phẩm nào chưa tới giờ thì worker đặt lại phiếu.
     */
    static final String TAKEOVER = """
            SELECT product_id FROM deals WHERE status = 'scheduled' AND start_at <= NOW() + INTERVAL 2 SECOND
            UNION
            SELECT product_id FROM deals WHERE status IN ('running', 'paused') AND end_at <= NOW() + INTERVAL 2 SECOND""";
    static TimingWheel<Long> wheel;

    static boolean leading() { return !stopping && leaderUntil - System.nanoTime() > 0; }

    public static void main(String[] a) throws Exception {
        PeakBench.open(18, System.getProperty("session", ""));
        switch (a[0]) {
            case "prepare" -> prepare(Integer.parseInt(a[1]));
            case "report" -> report(Long.parseLong(a[1]));
            case "run" -> {
                name = a[1]; leaseMs = Long.parseLong(a[2]); t = Long.parseLong(a[3]);
                run(a.length > 4 ? a[4] : "", a.length > 5 ? Long.parseLong(a[5]) : 0);
            }
            default -> throw new IllegalArgumentException(a[0]);
        }
        System.exit(0);
    }

    static void run(String incident, long afterMs) throws Exception {
        long begin = System.nanoTime();
        wheel = new TimingWheel<>(PeakBench.TICK, 2048, Instance::onDue);
        int tickets = load(wheel);
        log("nạp %,d lịch trong %,d ms", tickets, (System.nanoTime() - begin) / 1_000_000);
        PeakBench.daemon(Instance::keepLease);
        for (int i = 0; i < 16; i++) PeakBench.daemon(Instance::work);
        if (!incident.isEmpty()) PeakBench.daemon(() -> {
            PeakBench.pause(Math.max(0, t + afterMs - System.currentTimeMillis()));
            log("gặp sự cố: %s", incident);
            long pid = ProcessHandle.current().pid();
            try {
                switch (incident) {
                    case "kill" -> new ProcessBuilder("kill", "-9", "" + pid).start();
                    case "stop" -> new ProcessBuilder("sh", "-c", "kill -STOP " + pid + "; sleep 15; kill -CONT " + pid).start();
                    case "lost" -> new ProcessBuilder("kill", "-STOP", "" + pid).start();
                    case "term" -> release();
                }
            } catch (Exception e) { e.printStackTrace(); }
        });
        while (System.currentTimeMillis() < t + Long.getLong("live", 40_000)) Thread.sleep(200);
        log("đổi trạng thái %,d deal, lô cuối commit sau T %,d ms, bỏ %,d phiếu vì không phải leader | lô chờ lâu nhất %,d ms, %d lô đang xử lý chưa xong", changed.get(), lastCommit.get(), dropped.get(), slowest.get(), working.get());
    }

    static int load(TimingWheel<Long> wheel) throws Exception {
        int n = 0;
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            st.setFetchSize(Integer.MIN_VALUE);
            try (ResultSet rs = st.executeQuery("SELECT product_id, status, UNIX_TIMESTAMP(start_at) * 1000, UNIX_TIMESTAMP(end_at) * 1000 FROM deals WHERE status IN ('scheduled', 'running', 'paused')")) {
                while (rs.next()) {
                    if (rs.getString(2).equals("scheduled")) { PeakBench.at(wheel, rs.getLong(1), rs.getLong(3)); n++; }
                    PeakBench.at(wheel, rs.getLong(1), rs.getLong(4));
                    n++;
                }
            }
        }
        return n;
    }

    static void onDue(List<Long> products) {
        if (leading()) enqueue(products); else dropped.addAndGet(products.size());
    }

    static void enqueue(List<Long> products) {
        List<Long> distinct = new ArrayList<>(new LinkedHashSet<>(products));
        java.util.Collections.sort(distinct);
        queue.addAll(PeakBench.parts(distinct, 500));
    }

    static void work() {
        while (true) {
            try {
                List<Long> products = queue.take();
                if (!leading()) { dropped.addAndGet(products.size()); continue; }      // mất quyền thì bỏ, leader mới sẽ đối soát lại
                working.incrementAndGet();
                int n;
                long b = System.nanoTime();
                try (Connection c = DealBench.pool.getConnection()) { n = PeakBench.recomputeBatch(c, products, (product, dueMs) -> PeakBench.at(wheel, product, dueMs)); } finally { working.decrementAndGet(); }
                long late = System.currentTimeMillis() - t;
                changed.addAndGet(n);
                if (n > 0) lastCommit.accumulateAndGet(late, Math::max);
                slowest.accumulateAndGet((System.nanoTime() - b) / 1_000_000, Math::max);
            } catch (Exception e) { log("lô lỗi: %s", e.getMessage()); }
        }
    }

    // ---------- Lease: một dòng trong database ----------

    static void keepLease() {
        while (!stopping) {
            try {
                boolean was = leading();
                long asked = System.nanoTime();
                if (lease("UPDATE leader SET owner = ?, expires_at = NOW(3) + INTERVAL " + leaseMs * 1000 + " MICROSECOND WHERE id = 1 AND (owner = ? OR expires_at < NOW(3))", name, name)) {
                    leaderUntil = asked + leaseMs * 1_000_000;      // tính từ lúc hỏi, nên phía này luôn hết hạn trước database
                    if (!was) {
                        long b = System.nanoTime();
                        List<Long> overdue;
                        try (Connection c = DealBench.pool.getConnection()) { overdue = DealBench.ids(c, TAKEOVER); }
                        enqueue(overdue);
                        log("thành leader, đối soát thấy %,d sản phẩm quá giờ trong %,d ms", overdue.size(), (System.nanoTime() - b) / 1_000_000);
                    }
                }
            } catch (Exception e) { log("không gia hạn được lease: %s", e.getMessage()); }
            PeakBench.pause(leaseMs / 5);
        }
    }

    /** Tắt êm: ngừng nhận lô mới, chờ lô đang ghi xong, rồi trả lease ngay để bên dự phòng không phải chờ hết hạn. */
    static void release() throws Exception {
        stopping = true;
        while (working.get() > 0) Thread.sleep(5);
        lease("UPDATE leader SET owner = '', expires_at = '2000-01-01' WHERE id = 1 AND owner = ?", name);
        log("đã trả lease");
    }

    static boolean lease(String sql, String... args) throws Exception {
        try (Connection c = DealBench.pool.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) ps.setString(i + 1, args[i]);
            return ps.executeUpdate() == 1;
        }
    }

    // ---------- Chuẩn bị và kiểm tra ----------

    static void prepare(int lead) throws Exception {
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) {
            st.execute("DROP TRIGGER IF EXISTS deal_audit_trigger");
            st.execute("TRUNCATE deal_audit");
            st.executeUpdate("UPDATE leader SET owner = '', expires_at = '2000-01-01'");
        }
        DealBench.prepare(PeakBench.ALL, lead);
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE TRIGGER deal_audit_trigger AFTER UPDATE ON deals FOR EACH ROW BEGIN IF NEW.status <> OLD.status THEN INSERT INTO deal_audit (deal_id, from_status, to_status, at) VALUES (NEW.id, OLD.status, NEW.status, NOW(3)); END IF; END");
        }
        System.out.println(DealBench.t0);
    }

    static void report(long t) throws Exception {
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) {
            System.out.printf("sau cùng: đúng trạng thái và giá %,d/100.000 | số lần đổi trạng thái ghi trong audit %,d, deal bị đổi từ hai lần trở lên %,d | deal cuối cùng đổi sau T %,d ms%n",
                    PeakBench.count(c, "SELECT COUNT(*) FROM deals d JOIN products p ON p.id = d.product_id WHERE d.id >= " + DealBench.FIRST + " AND d.status = 'running' AND p.price = d.deal_price"),
                    PeakBench.count(c, "SELECT COUNT(*) FROM deal_audit"),
                    PeakBench.count(c, "SELECT COUNT(*) FROM (SELECT deal_id FROM deal_audit GROUP BY deal_id HAVING COUNT(*) > 1) x"),
                    PeakBench.count(c, "SELECT ROUND(UNIX_TIMESTAMP(MAX(at)) * 1000) - " + t + " FROM deal_audit"));
            st.execute("DROP TRIGGER IF EXISTS deal_audit_trigger");
        }
    }

    static void log(String format, Object... args) {
        System.out.printf("[%s] T%+,d ms: %s%n", name, System.currentTimeMillis() - t, String.format(format, args));
        System.out.flush();
    }
}
