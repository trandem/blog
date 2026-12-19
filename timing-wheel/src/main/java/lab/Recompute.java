package lab;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Trạng thái đúng của mọi deal thuộc một sản phẩm tại thời điểm now.
 * Hàm thuần: không đọc đồng hồ, không chạm database, không cần biết ai đã gọi. Chạy trễ, chạy thừa, chạy sai thứ tự đều ra cùng kết quả.
 */
final class Recompute {

    record Deal(long id, long productId, long price, int priority, String status, long startMs, long endMs) {
        boolean open() { return !status.equals("ended"); }
        boolean running() { return status.equals("running"); }
        boolean inWindow(long now) { return startMs <= now && now < endMs; }
    }

    record Change(Deal deal, String to) {}

    /** Cùng độ ưu tiên thì giữ deal đang chạy, rồi tới deal có id nhỏ hơn. Phải có luật cố định, nếu không hai lần tính ra hai kết quả. */
    private static final Comparator<Deal> STRONGER = Comparator.comparingInt(Deal::priority)
            .thenComparing(Deal::running)
            .thenComparing(Comparator.comparingLong(Deal::id).reversed());

    static List<Change> changes(Collection<Deal> dealsOfProduct, long now) {
        Deal best = dealsOfProduct.stream().filter(d -> d.open() && d.inWindow(now)).max(STRONGER).orElse(null);
        List<Change> out = new ArrayList<>();
        for (Deal d : dealsOfProduct) {
            if (!d.open()) continue;                        // deal đã đóng thì không mở lại
            String want = now >= d.endMs() ? "ended"        // quá hạn thì đóng, dù trễ bao lâu
                    : now < d.startMs() ? "scheduled"       // chưa tới giờ, kể cả khi vừa bị dời lịch lúc đang chạy
                    : d == best ? "running" : "paused";
            if (!want.equals(d.status())) out.add(new Change(d, want));
        }
        return out;
    }
}
