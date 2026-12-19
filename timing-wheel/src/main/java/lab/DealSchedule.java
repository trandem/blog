package lab;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Gom deal theo mốc giờ: mỗi mốc một ngăn, mỗi ngăn chỉ đặt một lịch cho executor của JDK.
 * Hợp với lịch dồn vào giờ tròn: hàng triệu deal nhưng chỉ có vài nghìn mốc giờ khác nhau.
 */
final class DealSchedule implements AutoCloseable {

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private final ConcurrentHashMap<Instant, Set<Long>> buckets = new ConcurrentHashMap<>();
    private final Consumer<Set<Long>> onDue;

    /** onDue nhận trọn một ngăn, chạy trên thread của timer nên chỉ được giao việc, không được chờ. */
    DealSchedule(Consumer<Set<Long>> onDue) { this.onDue = onDue; }

    void add(long dealId, Instant at) {
        buckets.compute(at, (key, ids) -> {
            if (ids == null) {                      // deal đầu tiên của mốc giờ này: mở ngăn và đặt lịch
                ids = new HashSet<>();
                long delay = Duration.between(Instant.now(), at).toMillis() + 1;    // cộng 1 ms vì toMillis làm tròn xuống
                timer.schedule(() -> fire(key), delay, TimeUnit.MILLISECONDS);
            }
            ids.add(dealId);
            return ids;
        });
    }

    void remove(long dealId, Instant at) {
        buckets.computeIfPresent(at, (key, ids) -> {
            ids.remove(dealId);
            return ids;
        });
    }

    /** Deal đổi giờ: bỏ vào ngăn mới trước, gỡ khỏi ngăn cũ sau, để không có lúc nào deal vắng mặt ở cả hai ngăn. */
    void move(long dealId, Instant from, Instant to) {
        if (from.equals(to)) return;                // giờ không đổi mà vẫn chạy tiếp thì deal bị gỡ mất
        add(dealId, to);
        remove(dealId, from);
    }

    private void fire(Instant at) {
        Set<Long> ids = buckets.remove(at);         // ngăn đã lấy ra thì lần add sau mở ngăn mới và chạy ngay
        if (ids != null && !ids.isEmpty()) deliver(ids);
    }

    private void deliver(Set<Long> ids) {
        try {
            onDue.accept(ids);
        } catch (RuntimeException e) {              // hàng đợi của worker đầy: giao lại sau, không để mất cả ngăn
            timer.schedule(() -> deliver(ids), 100, TimeUnit.MILLISECONDS);
        }
    }

    int bucketCount() { return buckets.size(); }

    @Override
    public void close() { timer.shutdownNow(); }
}
