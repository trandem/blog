package lab;

import java.util.Arrays;
import java.util.List;
import java.util.Random;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.Pipeline;

/**
 * Giữ lịch trong một sorted set của Redis: điểm số là giờ hẹn, phần tử là mã lịch.
 * Đo thêm, hủy, lấy lô 500 bằng Lua script khi đang giữ 2 triệu lịch, 100.000 lịch trong đó đã đến hạn.
 */
public class RedisZset {

    static final String KEY = "schedule";
    static final String POP_DUE = """
            local ids = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, ARGV[2])
            if #ids > 0 then redis.call('ZREM', KEYS[1], unpack(ids)) end
            return ids""";

    public static void main(String[] args) {
        int n = 2_000_000, due = 100_000, calls = 20_000;
        try (Jedis redis = new Jedis("redis", 6379)) {
            redis.flushAll();
            long before = usedMemory(redis), now = System.currentTimeMillis();
            var r = new Random(1);
            long b = System.nanoTime();
            Pipeline p = redis.pipelined();
            for (int i = 0; i < n; i++) {
                p.zadd(KEY, i < due ? now : now + 3_600_000L + r.nextInt(7 * 86_400_000), "deal:" + (4_000_000 + i) + ":start");
                if (i % 1_000 == 999) p.sync();
            }
            p.sync();
            System.out.printf("nạp 2 triệu lịch theo pipeline 1.000 lệnh: %d ms, %d byte mỗi lịch%n", (System.nanoTime() - b) / 1_000_000, (usedMemory(redis) - before) / n);

            double[] add = new double[calls], cancel = new double[calls], idle = new double[calls];
            for (int i = 0; i < calls; i++) {
                b = System.nanoTime();
                redis.zadd(KEY, now + 3_600_000L + r.nextInt(7 * 86_400_000), "deal:" + (9_000_000 + i) + ":start");
                add[i] = (System.nanoTime() - b) / 1e3;
            }
            for (int i = 0; i < calls; i++) {
                b = System.nanoTime();
                redis.zrem(KEY, "deal:" + (4_000_000 + due + r.nextInt(n - due)) + ":start");
                cancel[i] = (System.nanoTime() - b) / 1e3;
            }
            System.out.printf("thêm 1 lịch: trung vị %.0f us, p99 %.0f us | hủy 1 lịch: trung vị %.0f us, p99 %.0f us%n", at(add, .5), at(add, .99), at(cancel, .5), at(cancel, .99));

            String sha = redis.scriptLoad(POP_DUE);
            int taken = 0, trips = 0;
            b = System.nanoTime();
            for (List<?> ids; !(ids = (List<?>) redis.evalsha(sha, List.of(KEY), List.of(String.valueOf(now), "500"))).isEmpty(); trips++) taken += ids.size();
            System.out.printf("lấy %,d lịch đến hạn theo lô 500: %d ms, %d lượt gọi%n", taken, (System.nanoTime() - b) / 1_000_000, trips);

            for (int i = 0; i < calls; i++) {
                b = System.nanoTime();
                redis.evalsha(sha, List.of(KEY), List.of(String.valueOf(now), "500"));
                idle[i] = (System.nanoTime() - b) / 1e3;
            }
            System.out.printf("hỏi khi không có gì đến hạn: trung vị %.0f us%n", at(idle, .5));
            redis.flushAll();
        }
    }

    static long usedMemory(Jedis redis) {
        for (String line : redis.info("memory").split("\r\n")) if (line.startsWith("used_memory:")) return Long.parseLong(line.substring(12));
        throw new IllegalStateException();
    }

    static double at(double[] x, double q) {
        double[] y = x.clone();
        Arrays.sort(y);
        return y[(int) (q * (y.length - 1))];
    }
}
