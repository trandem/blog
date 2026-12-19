package lab;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Một lượt quét của bài 1 khi chưa có deal nào tới giờ: câu gốc 5 nhánh OR, hoặc tách thành từng câu.
 * Tham số: bảng deal, bảng sản phẩm, số lượt. Lượt 1 chạy ngay sau khi MySQL khởi động nên bộ nhớ đệm còn trống.
 */
public class ScanBench {

    record Scan(String name, String sql) {}

    public static void main(String[] a) throws Exception {
        String deals = a[0], products = a[1], what = a[2];
        int rounds = Integer.parseInt(a[3]);
        PeakBench.open(5, "");
        List<Scan> split = List.of(
                new Scan("tới giờ bật", "SELECT id FROM " + deals + " WHERE status = 'scheduled' AND start_at <= NOW()"),
                new Scan("tới giờ tắt", "SELECT id FROM " + deals + " WHERE status IN ('running', 'paused') AND end_at <= NOW()"),
                new Scan("bán hết suất", "SELECT id FROM " + deals + " WHERE status = 'running' AND qty_sold >= qty_max"),
                new Scan("giá lệch", "SELECT d.id FROM " + deals + " d JOIN " + products + " p ON p.id = d.product_id WHERE d.status = 'running' AND d.deal_price <> p.price"));
        switch (what) {
            case "or" -> rounds("câu gốc, 5 nhánh OR", rounds, () -> one(DealBench.NAIVE_SCAN.replace("deals d", deals + " d").replace("products p", products + " p")));
            case "sequential" -> rounds("tách 4 câu, chạy lần lượt", rounds, () -> { for (Scan s : split) one(s.sql); return 0; });
            case "parallel" -> {
                ExecutorService pool = Executors.newFixedThreadPool(split.size());
                rounds("tách 4 câu, chạy song song", rounds, () -> {
                    List<Callable<Integer>> jobs = new ArrayList<>();
                    for (Scan s : split) jobs.add(() -> one(s.sql));
                    for (Future<Integer> f : pool.invokeAll(jobs)) f.get();
                    return 0;
                });
            }
            case "each" -> { for (Scan s : split) rounds("riêng câu " + s.name, rounds, () -> one(s.sql)); }
            case "price" -> rounds("giá lệch, " + (a.length > 4 ? "ép dùng " + a[4] : "MySQL tự chọn index"), rounds, () -> one(split.get(3).sql.replace("p ON", a.length > 4 ? "p FORCE INDEX (" + a[4] + ") ON" : "p ON")));
            case "reprice" -> rounds("sửa giá 100.000 sản phẩm, lô 500", rounds, () -> reprice(products));
            default -> throw new IllegalArgumentException(what);
        }
        System.exit(0);
    }

    static int one(String sql) throws SQLException {
        try (Connection c = DealBench.pool.getConnection()) {
            int found = DealBench.ids(c, sql).size();
            if (found > 0 && !sql.contains("price")) throw new IllegalStateException("đáng lẽ chưa có deal nào tới giờ: " + found);
            return found;
        }
    }

    /** Đổi giá 100.000 sản phẩm nằm rải đều trong bảng, mỗi lô 500 sản phẩm một lần commit. Chạy hai lượt thì giá trở lại như cũ. */
    static int reprice(String products) throws SQLException {
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) {
            for (int batch = 0; batch < 200; batch++) {
                List<Long> ids = new ArrayList<>();
                for (int i = 0; i < 500; i++) ids.add((batch * 500L + i) * 10 + 1);
                st.executeUpdate("UPDATE " + products + " SET price = price ^ 1 WHERE id IN (" + DealBench.in(ids) + ")");
            }
        }
        return 0;
    }

    static void rounds(String name, int rounds, Callable<Integer> scan) throws Exception {
        double[] ms = new double[rounds];
        int found = 0;
        for (int i = 0; i < rounds; i++) {
            long b = System.nanoTime();
            found = scan.call();
            ms[i] = (System.nanoTime() - b) / 1e6;
        }
        double first = ms[0];
        double[] rest = Arrays.copyOfRange(ms, 1, rounds);
        Arrays.sort(rest);
        System.out.printf("%-28s lượt đầu %,10.1f ms | các lượt sau: trung vị %,10.1f ms (min %,.1f, max %,.1f) | tìm thấy %d%n", name, first, rest[rest.length / 2], rest[0], rest[rest.length - 1], found);
    }
}
