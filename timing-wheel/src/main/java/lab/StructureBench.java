package lab;

import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OperationsPerInvocation;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Chi phí thêm, hủy, lấy lịch khi cấu trúc đang giữ size lịch. Mỗi lượt đo dựng lại dữ liệu từ đầu, rồi gọi GC.
 * Sau lượt GC đó mọi lịch nằm ở old generation, giống một ứng dụng đã chạy lâu và giữ lịch hẹn xa.
 * cancelMany dùng cho mọi cấu trúc trừ PriorityQueue, vì PriorityQueue hủy 50.000 lịch mất hàng chục giây.
 */
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Fork(value = 2, jvmArgs = {"-Xms2g", "-Xmx2g"})
@Warmup(iterations = 6)
@Measurement(iterations = 8)
public class StructureBench {

    static final int MANY = 50_000, FEW = 200;

    @State(Scope.Thread)
    public static class Empty {
        @Param({"PriorityQueue", "TreeMapBuckets", "HashedWheel", "HierarchicalWheel"}) String kind;
        @Param({"100000", "1000000", "2000000"}) int size;
        @Param({"spread"}) String times;                    // spread: rải đều 7 ngày, hours: chỉ rơi vào giờ tròn
        Structures.Node[] extra, victims;
        Structures.Structure s;
        long seed = 1;

        @Setup(Level.Invocation)
        public void setUp() {
            boolean hours = times.equals("hours");
            Structures.Node[] nodes = Structures.nodes(size, seed++, hours);
            extra = Structures.spread(MANY, seed, hours);
            s = Structures.create(kind);
            for (Structures.Node n : nodes) s.add(n);
            victims = new Structures.Node[MANY];            // chọn ngẫu nhiên, không theo thứ tự lúc thêm, trừ nhóm dồn cùng giờ
            var r = new java.util.Random(seed);
            for (int v = 0; v < MANY; ) {
                int i = r.nextInt(size);
                Structures.Node n = nodes[i];
                if (n == null || n.tick == Structures.BURST_TICK) continue;
                victims[v++] = n;
                nodes[i] = null;
            }
            System.gc();                                    // không dọn trước thì GC chen vào giữa, số đo lệch vài lần
        }
    }

    /** Thêm 50.000 lịch vào cấu trúc đang giữ size lịch. */
    @Benchmark
    @OperationsPerInvocation(MANY)
    public void add(Empty st) {
        for (int i = 0; i < MANY; i++) st.s.add(st.extra[i]);
    }

    @Benchmark
    @OperationsPerInvocation(MANY)
    public void cancelMany(Empty st) {
        for (int i = 0; i < MANY; i++) st.s.cancel(st.victims[i]);
    }

    @Benchmark
    @OperationsPerInvocation(FEW)
    public void cancelFew(Empty st) {
        for (int i = 0; i < FEW; i++) st.s.cancel(st.victims[i]);
    }

    /**
     * Một tick có 50.000 lịch đến hạn. Phần tua các tick rảnh phía trước nằm ngoài phép đo.
     * Riêng wheel nhiều tầng bắt đầu đo từ tick 5.888, để tính cả bước chia phiếu từ tầng 2 xuống tầng 1.
     */
    @State(Scope.Thread)
    public static class ReadyToDrain {
        @Param({"PriorityQueue", "TreeMapBuckets", "HashedWheel", "HierarchicalWheel"}) String kind;
        @Param({"100000", "1000000", "2000000"}) int size;
        Structures.Structure s;
        long seed = 1;

        @Setup(Level.Invocation)
        public void setUp() {
            s = Structures.create(kind);
            for (Structures.Node n : Structures.nodes(size, seed++, false)) s.add(n);
            long before = kind.equals("HierarchicalWheel") ? 5_887 : Structures.BURST_TICK - 1;
            if (s.drainUntil(before) != 0) throw new IllegalStateException();
            System.gc();
        }
    }

    @Benchmark
    @OperationsPerInvocation(Structures.BURST)
    public int drain(ReadyToDrain st) {
        int c = st.s.drainUntil(Structures.BURST_TICK);
        if (c != Structures.BURST) throw new IllegalStateException("lấy sai số lịch: " + c);
        return c;
    }
}
