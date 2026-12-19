package lab;

import java.util.LinkedHashSet;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.TreeMap;

/** Bốn cấu trúc trần, chung một giao diện để đo bằng JMH: không khóa, không đọc đồng hồ, một thread. Một tick là 10 ms. */
final class Structures {

    static final int BURST = 50_000;            // số lịch dồn vào cùng một tick
    static final long BURST_TICK = 6_000;       // một phút sau lúc bắt đầu
    static final long HORIZON = 7L * 86_400 * 100;

    /** Một lịch. Các trường prev, next, slot chỉ wheel dùng. */
    static final class Node {
        final long tick;
        Node prev, next;
        int slot = -1;

        Node(long tick) { this.tick = tick; }
    }

    interface Structure {
        void add(Node n);
        void cancel(Node n);
        int drainUntil(long tick);              // lấy mọi lịch có tick nhỏ hơn hoặc bằng, trả về số lịch
    }

    static final class Heap implements Structure {
        private final PriorityQueue<Node> q = new PriorityQueue<>((a, b) -> Long.compare(a.tick, b.tick));

        public void add(Node n) { q.add(n); }
        public void cancel(Node n) { q.remove(n); }         // dò từng phần tử rồi mới gỡ
        public int drainUntil(long tick) {
            int c = 0;
            while (!q.isEmpty() && q.peek().tick <= tick) { q.poll(); c++; }
            return c;
        }
    }

    static final class TreeMapBuckets implements Structure {
        private final TreeMap<Long, LinkedHashSet<Node>> m = new TreeMap<>();

        public void add(Node n) { m.computeIfAbsent(n.tick, k -> new LinkedHashSet<>()).add(n); }
        public void cancel(Node n) {
            var bucket = m.get(n.tick);
            if (bucket != null && bucket.remove(n) && bucket.isEmpty()) m.remove(n.tick);
        }
        public int drainUntil(long tick) {
            int c = 0;
            while (!m.isEmpty() && m.firstKey() <= tick) for (Node n : m.pollFirstEntry().getValue()) c += n.tick <= tick ? 1 : 0;
            return c;
        }
    }

    /** Một vòng 2048 ngăn. Phiếu hẹn xa nằm lại trong ngăn qua nhiều vòng. */
    static final class HashedWheel implements Structure {
        private final Node[] slots = new Node[2048];
        private long cur = 0;

        public void add(Node n) { push(slots, n, (int) (n.tick & 2047)); }
        public void cancel(Node n) { remove(slots, n); }
        public int drainUntil(long tick) {
            int c = 0;
            for (; cur <= tick; cur++) {
                for (Node n = slots[(int) (cur & 2047)], next; n != null; n = next) {
                    next = n.next;
                    if (n.tick <= cur) { remove(slots, n); c++; }
                }
            }
            return c;
        }
    }

    /** Năm tầng, mỗi tầng 256 ngăn. Tầng sau quay chậm hơn tầng trước 256 lần. */
    static final class HierarchicalWheel implements Structure {
        private final Node[] slots = new Node[5 * 256];
        private long cur = 0;

        public void add(Node n) {
            long ahead = Math.max(0, n.tick - cur);
            int level = 0;
            while (level < 4 && ahead >= (1L << (8 * (level + 1)))) level++;
            push(slots, n, level * 256 + (int) ((n.tick >>> (8 * level)) & 255));
        }
        public void cancel(Node n) { remove(slots, n); }
        public int drainUntil(long tick) {
            int c = 0;
            for (; cur <= tick; cur++) {
                int i = (int) (cur & 255);
                if (i == 0 && cur > 0) cascade(1);
                for (Node n = take(i); n != null; c++) { Node next = n.next; detach(n); n = next; }
            }
            return c;
        }
        private void cascade(int level) {           // chia phiếu của một ngăn tầng ngoài xuống tầng trong
            int i = (int) ((cur >>> (8 * level)) & 255);
            if (i == 0 && level < 4) cascade(level + 1);
            for (Node n = take(level * 256 + i); n != null; ) { Node next = n.next; detach(n); add(n); n = next; }
        }
        private Node take(int slot) { Node head = slots[slot]; slots[slot] = null; return head; }
        private static void detach(Node n) { n.prev = n.next = null; n.slot = -1; }
    }

    private static void push(Node[] slots, Node n, int slot) {
        n.slot = slot;
        n.prev = null;
        n.next = slots[slot];
        if (n.next != null) n.next.prev = n;
        slots[slot] = n;
    }

    private static void remove(Node[] slots, Node n) {
        if (n.slot < 0) return;
        if (n.prev != null) n.prev.next = n.next; else slots[n.slot] = n.next;
        if (n.next != null) n.next.prev = n.prev;
        n.prev = n.next = null;
        n.slot = -1;
    }

    static Structure create(String kind) {
        return switch (kind) {
            case "PriorityQueue" -> new Heap();
            case "TreeMapBuckets" -> new TreeMapBuckets();
            case "HashedWheel" -> new HashedWheel();
            case "HierarchicalWheel" -> new HierarchicalWheel();
            default -> throw new IllegalArgumentException(kind);
        };
    }

    /** n lịch, trong đó BURST lịch cùng một tick, còn lại nằm trong 7 ngày, thứ tự xáo trộn. hours: chỉ rơi vào giờ tròn. */
    static Node[] nodes(int n, long seed, boolean hours) {
        var r = new Random(seed);
        Node[] a = new Node[n];
        for (int i = 0; i < n; i++) a[i] = new Node(i < BURST ? BURST_TICK : later(r, hours));
        for (int i = n - 1; i > 0; i--) { int j = r.nextInt(i + 1); Node x = a[i]; a[i] = a[j]; a[j] = x; }
        return a;
    }

    /** n lịch không có nhóm dồn cùng giờ. */
    static Node[] spread(int n, long seed, boolean hours) {
        var r = new Random(seed);
        Node[] a = new Node[n];
        for (int i = 0; i < n; i++) a[i] = new Node(later(r, hours));
        return a;
    }

    private static long later(Random r, boolean hours) {
        long tick = BURST_TICK + 1 + (long) (r.nextDouble() * HORIZON), hour = 360_000;
        return hours ? (tick / hour + 1) * hour : tick;
    }

    private Structures() { }
}
