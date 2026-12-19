package lab;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Deal A đang chạy và hết hạn lúc T. Deal B của cùng sản phẩm, ưu tiên cao hơn, bắt đầu đúng lúc T.
 * Lịch tắt A chạy đúng giờ, lịch bật B bị xử lý trễ. Hỏi: A có được tắt không?
 * "Theo lệnh" là bản viết lại để minh họa lỗi, không phải code gốc.
 */
public class LateStartCheck {

    static final long T = 1_000_000_000L, TOLERANCE_MS = 10_000;

    public static void main(String[] args) {
        System.out.println("lịch bật B trễ | theo lệnh: A, B             | tính lại: A, B");
        for (long late : new long[]{0, 5_000, 9_000, 11_000, 180_000}) {
            var byCommand = deals();
            stop(byCommand, 1, T);
            start(byCommand, 2, T + late);
            var recomputed = deals();
            recompute(recomputed, T);           // phiếu tắt A
            recompute(recomputed, T + late);    // phiếu bật B
            System.out.printf("%8d giây  | %-27s | %s%n", late / 1000, show(byCommand), show(recomputed));
        }
        System.out.println("chỉ có phiếu bật B chạy, trễ 180 giây, phiếu tắt A bị mất: " + onlyB());
    }

    static Map<Long, Recompute.Deal> deals() {
        var m = new HashMap<Long, Recompute.Deal>();
        m.put(1L, new Recompute.Deal(1, 7, 80_000, 100, "running", T - 86_400_000, T));
        m.put(2L, new Recompute.Deal(2, 7, 70_000, 200, "scheduled", T, T + 86_400_000));
        return m;
    }

    // ---------- Theo lệnh: mỗi phiếu tự lo một việc, và nhường nhau khi trùng giờ ----------

    static void stop(Map<Long, Recompute.Deal> deals, long id, long now) {
        var a = deals.get(id);
        for (var other : deals.values())
            if (other.priority() > a.priority() && other.startMs() == a.endMs()) return;    // deal kia sẽ tắt giúp
        set(deals, a, "ended");
    }

    static void start(Map<Long, Recompute.Deal> deals, long id, long now) {
        var b = deals.get(id);
        long at = now - b.startMs() > TOLERANCE_MS ? now : b.startMs();     // trễ quá lâu thì lấy giờ hiện tại
        List<Recompute.Deal> live = new ArrayList<>();
        for (var d : deals.values()) if (d.open() && d.startMs() <= at && at <= d.endMs()) live.add(d);     // A đã quá hạn nên không lọt vào đây
        var best = live.stream().max(Comparator.comparingInt(Recompute.Deal::priority)).orElseThrow();
        for (var d : live) set(deals, d, d == best ? "running" : d.endMs() <= at ? "ended" : "paused");
    }

    // ---------- Tính lại ----------

    static void recompute(Map<Long, Recompute.Deal> deals, long now) {
        for (var c : Recompute.changes(List.copyOf(deals.values()), now)) set(deals, c.deal(), c.to());
    }

    static String onlyB() {
        var m = deals();
        recompute(m, T + 180_000);
        return show(m);
    }

    static void set(Map<Long, Recompute.Deal> deals, Recompute.Deal d, String status) {
        deals.put(d.id(), new Recompute.Deal(d.id(), d.productId(), d.price(), d.priority(), status, d.startMs(), d.endMs()));
    }

    static String show(Map<Long, Recompute.Deal> deals) { return "A " + deals.get(1L).status() + ", B " + deals.get(2L).status(); }
}
