package lab;

import java.lang.management.ManagementFactory;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;

/** Kiểm tra DealSchedule: 2 triệu lịch vào giờ tròn, 7 thread cùng thêm và đổi giờ trong lúc các ngăn đang chạy, và onDue bị lỗi. */
public class DealScheduleCheck {

    public static void main(String[] args) throws Exception {
        hours();
        concurrent();
        failures();
        System.exit(0);
    }

    static void hours() throws Exception {
        int n = 2_000_000, burst = 500_000;
        var got = new AtomicInteger();
        var last = new AtomicLong();
        try (var s = new DealSchedule(ids -> { got.addAndGet(ids.size()); last.set(System.currentTimeMillis()); })) {
            Instant hour = Instant.now().truncatedTo(ChronoUnit.HOURS).plus(2, ChronoUnit.HOURS), due = Instant.now().plusSeconds(8).truncatedTo(ChronoUnit.SECONDS);
            var r = new Random(1);
            long heap = used(), b = System.nanoTime();
            for (int i = 0; i < n; i++) s.add(i, i < burst ? due : hour.plus(r.nextInt(14 * 24), ChronoUnit.HOURS));
            long ms = (System.nanoTime() - b) / 1_000_000;
            System.out.printf("nạp 2 triệu lịch: %d ms, %d mốc giờ nên chỉ có %d lịch trong executor, %d byte mỗi lịch%n", ms, s.bucketCount(), s.bucketCount(), (used() - heap) / n);
            while (got.get() < burst) Thread.sleep(10);
            System.out.printf("500.000 lịch cùng giờ: giao trọn một ngăn, sau giờ hẹn %d ms%n", last.get() - due.toEpochMilli());
        }
    }

    /** Mỗi deal được thêm một lần, một nửa bị đổi giờ. Cuối cùng deal nào cũng phải chạy ở giờ mới của mình. */
    static void concurrent() throws Exception {
        int threads = 7, each = 100_000, n = threads * each;
        var finalAt = new AtomicLong[n];
        var ranAtFinal = new AtomicIntegerArray(n);
        var early = new AtomicInteger();
        for (int i = 0; i < n; i++) finalAt[i] = new AtomicLong();
        try (var s = new DealSchedule(ids -> {
            long now = System.currentTimeMillis();
            for (long id : ids) {
                long at = finalAt[(int) id].get();
                if (now >= at) ranAtFinal.incrementAndGet((int) id); else early.incrementAndGet();      // chạy ở giờ cũ, trước khi kịp đổi giờ
            }
        })) {
            Instant base = Instant.now().truncatedTo(ChronoUnit.SECONDS);
            Thread[] t = new Thread[threads];
            for (int k = 0; k < threads; k++) {
                int from = k * each;
                t[k] = new Thread(() -> {
                    var r = ThreadLocalRandom.current();
                    for (int i = from; i < from + each; i++) {
                        Instant first = base.plusSeconds(1 + r.nextInt(6));
                        finalAt[i].set(first.toEpochMilli());
                        s.add(i, first);
                        if (i % 2 == 0) {
                            Instant next = base.plusSeconds(8 + r.nextInt(6));
                            finalAt[i].set(next.toEpochMilli());
                            s.move(i, first, next);
                        }
                        if (i % 200 == 0) try { Thread.sleep(8); } catch (InterruptedException e) { return; }
                    }
                });
                t[k].start();
            }
            for (Thread x : t) x.join();
            while (s.bucketCount() > 0) Thread.sleep(50);
            Thread.sleep(500);
        }
        int lost = 0;
        for (int i = 0; i < n; i++) if (ranAtFinal.get(i) == 0) lost++;
        System.out.printf("7 thread, 700.000 deal, một nửa bị đổi giờ: mất %d, số lần chạy theo giờ cũ vì ngăn cũ đã mở trước khi kịp đổi: %d%n", lost, early.get());
    }

    /** onDue từ chối hai lần đầu như một hàng đợi đầy, và một deal bị "đổi" sang đúng giờ cũ. */
    static void failures() throws Exception {
        var got = new AtomicInteger();
        var calls = new AtomicInteger();
        try (var s = new DealSchedule(ids -> {
            if (calls.incrementAndGet() <= 2) throw new java.util.concurrent.RejectedExecutionException("hàng đợi đầy");
            got.addAndGet(ids.size());
        })) {
            Instant due = Instant.now().plusSeconds(1);
            for (int i = 0; i < 100_000; i++) s.add(i, due);
            s.move(7, due, due);
            Thread.sleep(2_500);
        }
        System.out.printf("onDue lỗi hai lần rồi mới nhận: giao đủ %d trên 100000 deal sau %d lần gọi%n", got.get(), calls.get());
    }

    static long used() {
        for (int i = 0; i < 3; i++) System.gc();
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
    }
}
