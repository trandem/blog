package lab;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;

/**
 * Nạp 1 triệu deal trong lúc người bán vẫn đang tạo, đổi giờ và hủy deal. Sau cùng so lịch trong bộ nhớ với database.
 * latest: nạp xong mới subscribe, đọc từ cuối topic.
 * idpatch: như latest, rồi nạp thêm các deal có id mới sinh trong lúc khởi động.
 * seek: hỏi offset cuối trước, nạp, rồi assign và seek về đúng offset đó.
 */
public class StartupGap {

    static final String TOPIC = "cdc.demo.deals";
    static final Map<Long, long[]> memory = new HashMap<>();       // id -> {giờ bắt đầu, giờ kết thúc}
    static final AtomicInteger changes = new AtomicInteger();
    static volatile boolean writing = true;
    static int applied;

    public static void main(String[] a) throws Exception {
        String strategy = a[0];
        int rate = Integer.parseInt(a[1]);
        PeakBench.open(4, "");
        Thread writer = new Thread(() -> write(rate));
        writer.start();
        Thread.sleep(3_000);

        try (var consumer = new KafkaConsumer<>(Map.<String, Object>of("bootstrap.servers", "kafka:9092", "group.id", "lab-" + UUID.randomUUID(), "auto.offset.reset", "latest", "enable.auto.commit", false), new StringDeserializer(), new StringDeserializer())) {
            List<TopicPartition> partitions = consumer.partitionsFor(TOPIC).stream().map(p -> new TopicPartition(TOPIC, p.partition())).toList();
            long maxId = maxId();
            int before = changes.get();
            long begin = System.nanoTime();
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);        // chỉ bản seek dùng tới
            int loaded = load("status IN ('scheduled', 'running', 'paused')");
            long loadMs = (System.nanoTime() - begin) / 1_000_000;
            if (strategy.equals("seek")) {
                consumer.assign(partitions);
                end.forEach(consumer::seek);
            } else {
                consumer.subscribe(List.of(TOPIC));
                while (consumer.assignment().isEmpty()) apply(consumer, 100);
                partitions.forEach(consumer::position);
                if (strategy.equals("idpatch")) load("status IN ('scheduled', 'running', 'paused') AND id > " + maxId);
            }
            int during = changes.get() - before;
            long readyMs = (System.nanoTime() - begin) / 1_000_000;
            if (strategy.equals("seek")) {      // đọc hết đoạn tồn đọng rồi mới coi là sẵn sàng
                Map<TopicPartition, Long> now = consumer.endOffsets(partitions);
                while (partitions.stream().anyMatch(p -> consumer.position(p) < now.get(p))) apply(consumer, 100);
                readyMs = (System.nanoTime() - begin) / 1_000_000;
            }
            int replayed = applied;
            long until = System.currentTimeMillis() + 4_000;
            while (System.currentTimeMillis() < until) apply(consumer, 100);
            writing = false;
            writer.join();
            for (int quiet = 0; quiet < 50; ) quiet = apply(consumer, 100) == 0 ? quiet + 1 : 0;       // 5 giây không có event nào thì coi như đã đọc hết
            System.out.printf("%-7s: nạp %,d deal trong %,d ms, sẵn sàng sau %,d ms, có %,d thay đổi xen vào, áp lại %,d event | %s%n", strategy, loaded, loadMs, readyMs, during, replayed, compare());
        }
        System.exit(0);
    }

    static int apply(KafkaConsumer<String, String> consumer, int ms) throws Exception {
        var json = new ObjectMapper();
        int n = 0;
        for (ConsumerRecord<String, String> r : consumer.poll(Duration.ofMillis(ms))) {
            if (r.value() == null) continue;
            JsonNode after = json.readTree(r.value()).path("after");
            if (after.isMissingNode() || after.isNull()) continue;
            if (after.get("status").asText().equals("ended")) memory.remove(after.get("id").asLong());
            else memory.put(after.get("id").asLong(), new long[]{after.get("start_at").asLong(), after.get("end_at").asLong()});
            applied++;
            n++;
        }
        return n;
    }

    /** Người bán: 60% đổi giờ một deal đang chờ, 25% tạo deal mới, 15% hủy deal. */
    static void write(int rate) {
        var r = new Random();          // mỗi lượt chạm vào những deal khác nhau
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement()) {
            long begin = System.nanoTime();
            for (int i = 0; writing; i++) {
                long left = begin + i * 1_000_000_000L / rate - System.nanoTime();
                if (left > 1_000_000) Thread.sleep(left / 1_000_000);
                long id = 4_200_001 + r.nextInt(700_000);
                int dice = r.nextInt(100);
                int n = st.executeUpdate(dice < 60 ? "UPDATE deals SET start_at = start_at + INTERVAL " + (1 + r.nextInt(3600)) + " SECOND, updated_at = NOW() WHERE id = " + id + " AND status = 'scheduled'"
                        : dice < 85 ? "INSERT INTO deals (product_id, deal_price, start_at, end_at, status, priority, qty_max, updated_at) VALUES (" + (200_001 + r.nextInt(700_000)) + ", 50000, NOW() + INTERVAL " + (24 + r.nextInt(300)) + " HOUR, NOW() + INTERVAL 400 HOUR, 'scheduled', 10, 100, NOW())"
                        : "UPDATE deals SET status = 'ended', updated_at = NOW() WHERE id = " + id + " AND status = 'scheduled'");
                changes.addAndGet(n);
            }
        } catch (Exception e) { e.printStackTrace(); System.exit(1); }
    }

    static int load(String where) throws Exception {
        int n = 0;
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            st.setFetchSize(Integer.MIN_VALUE);
            try (ResultSet rs = st.executeQuery("SELECT id, UNIX_TIMESTAMP(start_at) * 1000, UNIX_TIMESTAMP(end_at) * 1000 FROM deals WHERE " + where)) {
                while (rs.next()) { memory.put(rs.getLong(1), new long[]{rs.getLong(2), rs.getLong(3)}); n++; }
            }
        }
        return n;
    }

    static String compare() throws Exception {
        int missing = 0, wrong = 0, seen = 0;
        try (Connection c = DealBench.pool.getConnection(); Statement st = c.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            st.setFetchSize(Integer.MIN_VALUE);
            try (ResultSet rs = st.executeQuery("SELECT id, UNIX_TIMESTAMP(start_at) * 1000, UNIX_TIMESTAMP(end_at) * 1000 FROM deals WHERE status IN ('scheduled', 'running', 'paused')")) {
                while (rs.next()) {
                    long[] m = memory.get(rs.getLong(1));
                    if (m == null) { missing++; continue; }
                    seen++;
                    if (m[0] != rs.getLong(2) || m[1] != rs.getLong(3)) wrong++;
                }
            }
        }
        return String.format("thiếu %,d deal, sai giờ %,d deal, thừa %,d deal đã hủy", missing, wrong, memory.size() - seen);
    }

    static long maxId() throws Exception {
        try (Connection c = DealBench.pool.getConnection()) { return PeakBench.count(c, "SELECT MAX(id) FROM deals"); }
    }
}
