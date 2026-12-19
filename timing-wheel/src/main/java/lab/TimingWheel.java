package lab;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;

/**
 * Hashed timing wheel tối giản, đủ để hiểu cơ chế.
 * Chỉ thread "timing-wheel" chạm vào các ngăn. Thread khác gửi yêu cầu qua hai hàng chờ inbox và toUnlink.
 *
 * Chạy thật thì nên dùng HashedWheelTimer của Netty. Bản này còn hai giới hạn: cancel() không báo được phiếu đã kịp chạy
 * hay chưa, và hàng chờ không có trần nên các thread đặt lịch nhanh hơn thread của wheel kịp cất thì mọi lịch sẽ trễ theo.
 */
final class TimingWheel<T> implements AutoCloseable {

    static final class Ticket<T> {
        final T payload;
        final long dueTick;             // tick tuyệt đối, làm tròn lên nên phiếu không bao giờ chạy sớm
        Ticket<T> prev, next;
        int slot = -1;                  // -1: chưa vào ngăn, đã chạy hoặc đã gỡ ra
        volatile boolean cancelled;

        Ticket(T payload, long dueTick) {
            this.payload = payload;
            this.dueTick = dueTick;
        }
    }

    private final Ticket<T>[] slots;    // mỗi ngăn là đầu của một danh sách liên kết đôi
    private final int mask;
    private final long tickNanos;
    private final long startNanos = System.nanoTime();
    private final Queue<Ticket<T>> inbox = new ConcurrentLinkedQueue<>();
    private final Queue<Ticket<T>> toUnlink = new ConcurrentLinkedQueue<>();
    private final Consumer<List<T>> onDue;
    private final Thread thread = new Thread(this::loop, "timing-wheel");
    private volatile boolean running = true;
    private long tick = 0;              // đếm bằng long: int tràn sau 248 ngày với tick 10 ms

    /** slotCount phải là lũy thừa của 2. onDue chạy trên thread của wheel nên chỉ được giao việc, không được chờ. */
    @SuppressWarnings("unchecked")
    TimingWheel(long tickNanos, int slotCount, Consumer<List<T>> onDue) {
        this.slots = new Ticket[slotCount];
        this.mask = slotCount - 1;
        this.tickNanos = tickNanos;
        this.onDue = onDue;
        thread.setDaemon(true);
        thread.start();
    }

    Ticket<T> schedule(T payload, long delayNanos) {
        if (!running) throw new IllegalStateException("wheel đã đóng");
        long delay = Math.min(Math.max(0, delayNanos), Long.MAX_VALUE / 2);     // hẹn quá xa thì chặn lại, không để tràn số
        long dueNanos = System.nanoTime() - startNanos + delay;
        Ticket<T> t = new Ticket<>(payload, (dueNanos + tickNanos - 1) / tickNanos);
        inbox.add(t);
        return t;
    }

    void cancel(Ticket<T> t) {
        t.cancelled = true;             // phiếu còn nằm trong inbox thì cờ này chặn lại
        toUnlink.add(t);                // phiếu đã vào ngăn thì thread của wheel gỡ ra
    }

    private void loop() {
        while (running) {
            sleepUntil(startNanos + tick * tickNanos);
            List<T> due = new ArrayList<>();
            Ticket<T> t;
            while ((t = inbox.poll()) != null) {
                if (t.cancelled) continue;
                if (t.dueTick <= tick) due.add(t.payload); else link(t);
            }
            while ((t = toUnlink.poll()) != null) {
                if (t.slot >= 0) unlink(t);
            }
            for (Ticket<T> p = slots[(int) (tick & mask)], next; p != null; p = next) {
                next = p.next;
                if (p.dueTick <= tick) {        // chưa tới hạn thì nằm lại, chờ vòng sau
                    unlink(p);
                    if (!p.cancelled) due.add(p.payload);
                }
            }
            try {
                if (!due.isEmpty()) onDue.accept(due);
            } catch (Throwable e) {
                e.printStackTrace();        // callback lỗi không được làm dừng thread hẹn giờ
            }
            tick++;
        }
    }

    private void link(Ticket<T> t) {
        t.slot = (int) (t.dueTick & mask);
        t.next = slots[t.slot];
        if (t.next != null) t.next.prev = t;
        slots[t.slot] = t;
    }

    private void unlink(Ticket<T> t) {
        if (t.prev != null) t.prev.next = t.next; else slots[t.slot] = t.next;
        if (t.next != null) t.next.prev = t.prev;
        t.prev = t.next = null;
        t.slot = -1;
    }

    private void sleepUntil(long nanos) {
        for (long left; running && (left = nanos - System.nanoTime()) > 0; ) LockSupport.parkNanos(left);
    }

    @Override
    public void close() {
        running = false;
        LockSupport.unpark(thread);
    }
}
