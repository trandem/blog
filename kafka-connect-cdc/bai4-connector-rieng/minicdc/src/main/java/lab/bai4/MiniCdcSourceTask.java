package lab.bai4;

import com.github.shyiko.mysql.binlog.BinaryLogClient;
import com.github.shyiko.mysql.binlog.event.DeleteRowsEventData;
import com.github.shyiko.mysql.binlog.event.Event;
import com.github.shyiko.mysql.binlog.event.EventHeaderV4;
import com.github.shyiko.mysql.binlog.event.EventType;
import com.github.shyiko.mysql.binlog.event.RotateEventData;
import com.github.shyiko.mysql.binlog.event.TableMapEventData;
import com.github.shyiko.mysql.binlog.event.UpdateRowsEventData;
import com.github.shyiko.mysql.binlog.event.WriteRowsEventData;
import com.github.shyiko.mysql.binlog.event.deserialization.EventDeserializer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.config.AbstractConfig;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.connect.data.Schema;
import org.apache.kafka.connect.errors.ConnectException;
import org.apache.kafka.connect.source.SourceRecord;
import org.apache.kafka.connect.source.SourceTask;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ConcurrentSkipListSet;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Task doc binlog va TU GUI du lieu bang mot pool producer rieng.
 * Connect chi nhan tu poll() mot record rong mang offset de luu vao connect-offsets.
 */
public class MiniCdcSourceTask extends SourceTask {

    private Map<String, String> partition;
    private String database;
    private String table;
    private String topic;
    private String checkpointTopic;
    private List<String> columns;

    private BinaryLogClient client;
    private final List<KafkaProducer<byte[], byte[]>> producers = new ArrayList<>();

    // Moi event gui di mang mot so thu tu tang dan.
    private final AtomicLong seq = new AtomicLong();
    // Cac so thu tu da gui nhung broker chua xac nhan.
    private final ConcurrentSkipListSet<Long> inFlight = new ConcurrentSkipListSet<>();
    // Cuoi moi transaction: so thu tu lon nhat da cap -> vi tri binlog ngay sau transaction do.
    private final ConcurrentSkipListMap<Long, Map<String, Object>> txEnds = new ConcurrentSkipListMap<>();
    private final Map<Long, String> tableIds = new HashMap<>();
    private volatile Exception failure;
    private volatile String currentFile;
    private Map<String, Object> lastCheckpoint;

    @Override
    public String version() {
        return "1.0";
    }

    @Override
    public void start(Map<String, String> props) {
        AbstractConfig config = new AbstractConfig(MiniCdcSourceConnector.CONFIG, props);
        String[] dbTable = config.getString("table").split("\\.");
        database = dbTable[0];
        table = dbTable[1];
        topic = config.getString("topic");
        checkpointTopic = config.getString("checkpoint.topic");
        partition = Map.of("table", config.getString("table"));

        String host = config.getString("mysql.host");
        int port = config.getInt("mysql.port");
        String user = config.getString("mysql.user");
        String password = config.getPassword("mysql.password").value();
        String jdbcUrl = "jdbc:mysql://" + host + ":" + port + "/" + database;

        // Schema doc truc tiep tu bang hien tai (khong co schema history): chi dung cho lab.
        columns = loadColumns(jdbcUrl, user, password);

        // N producer, moi producer mot bo connection va mot bo dem in-flight rieng.
        int count = config.getInt("producer.count");
        for (int i = 0; i < count; i++) {
            Properties p = new Properties();
            p.put("bootstrap.servers", config.getString("producer.bootstrap.servers"));
            p.put("key.serializer", ByteArraySerializer.class.getName());
            p.put("value.serializer", ByteArraySerializer.class.getName());
            p.put("client.id", "minicdc-" + i);
            // Cac tham so producer.* con lai (acks, in-flight, idempotence, batch.size...) chuyen thang vao producer.
            props.forEach((k, v) -> {
                if (k.startsWith("producer.") && !k.equals("producer.count") && !k.equals("producer.bootstrap.servers")) {
                    p.put(k.substring("producer.".length()), v);
                }
            });
            producers.add(new KafkaProducer<>(p));
        }

        // Doc lai vi tri da luu trong connect-offsets; chua co thi bat dau tu vi tri hien tai.
        Map<String, Object> offset = context.offsetStorageReader().offset(partition);
        String file;
        long pos;
        if (offset != null) {
            file = (String) offset.get("file");
            pos = ((Number) offset.get("pos")).longValue();
        } else {
            String[] current = currentPosition(jdbcUrl, user, password);
            file = current[0];
            pos = Long.parseLong(current[1]);
        }
        currentFile = file;
        lastCheckpoint = Map.of("file", file, "pos", pos);

        client = new BinaryLogClient(host, port, user, password);
        client.setServerId(config.getLong("mysql.server.id"));
        client.setBinlogFilename(file);
        client.setBinlogPosition(pos);
        EventDeserializer deserializer = new EventDeserializer();
        deserializer.setCompatibilityMode(
            EventDeserializer.CompatibilityMode.DATE_AND_TIME_AS_LONG,
            EventDeserializer.CompatibilityMode.CHAR_AND_BINARY_AS_BYTE_ARRAY);
        client.setEventDeserializer(deserializer);
        client.registerEventListener(this::onEvent);
        try {
            client.connect(10_000);   // tao thread doc binlog rieng
        } catch (Exception e) {
            throw new ConnectException("Khong ket noi duoc binlog", e);
        }
    }

    /** Chay tren thread doc binlog. */
    private void onEvent(Event event) {
        if (failure != null) {
            return;
        }
        EventType type = event.getHeader().getEventType();
        if (type == EventType.ROTATE) {
            currentFile = ((RotateEventData) event.getData()).getBinlogFilename();
        } else if (type == EventType.TABLE_MAP) {
            TableMapEventData d = event.getData();
            tableIds.put(d.getTableId(), d.getDatabase() + "." + d.getTable());
        } else if (EventType.isWrite(type)) {
            WriteRowsEventData d = event.getData();
            if (captured(d.getTableId())) {
                d.getRows().forEach(row -> send("c", null, row));
            }
        } else if (EventType.isUpdate(type)) {
            UpdateRowsEventData d = event.getData();
            if (captured(d.getTableId())) {
                d.getRows().forEach(r -> send("u", r.getKey(), r.getValue()));
            }
        } else if (EventType.isDelete(type)) {
            DeleteRowsEventData d = event.getData();
            if (captured(d.getTableId())) {
                d.getRows().forEach(row -> send("d", row, null));
            }
        } else if (type == EventType.XID) {
            // Transaction da commit: doc lai tu vi tri ngay sau XID la an toan.
            long next = ((EventHeaderV4) event.getHeader()).getNextPosition();
            txEnds.put(seq.get(), Map.of("file", currentFile, "pos", next));
        }
    }

    private boolean captured(long tableId) {
        return (database + "." + table).equals(tableIds.get(tableId));
    }

    private void send(String op, Serializable[] before, Serializable[] after) {
        Serializable[] row = after != null ? after : before;
        String key = String.valueOf(row[0]);                       // cot dau tien la khoa chinh
        long s = seq.incrementAndGet();
        inFlight.add(s);
        // Cung key thi luon cung producer: thu tu cua mot dong duoc giu trong mot producer.
        int index = (key.hashCode() & 0x7fffffff) % producers.size();
        ProducerRecord<byte[], byte[]> record = new ProducerRecord<>(topic,
            key.getBytes(StandardCharsets.UTF_8), json(op, before, after).getBytes(StandardCharsets.UTF_8));
        producers.get(index).send(record, (metadata, error) -> {
            if (error != null) {
                failure = error;
            } else {
                inFlight.remove(s);
            }
        });
    }

    /** Connect goi poll() lien tuc tren thread cua task. */
    @Override
    public List<SourceRecord> poll() throws InterruptedException {
        if (failure != null) {
            throw new ConnectException("Producer gui that bai", failure);
        }
        Thread.sleep(1000);   // moi giay mot checkpoint
        // Moi so thu tu nho hon lowest deu da duoc broker xac nhan.
        long lowest = inFlight.isEmpty() ? Long.MAX_VALUE : inFlight.first();
        Map.Entry<Long, Map<String, Object>> safe = txEnds.headMap(lowest, false).lastEntry();
        if (safe == null || safe.getValue().equals(lastCheckpoint)) {
            return null;
        }
        txEnds.headMap(safe.getKey(), false).clear();
        lastCheckpoint = safe.getValue();
        // Record rong: Connect gui vao checkpoint topic roi luu sourceOffset vao connect-offsets.
        return List.of(new SourceRecord(partition, lastCheckpoint, checkpointTopic, Schema.OPTIONAL_STRING_SCHEMA, null));
    }

    @Override
    public void stop() {
        try {
            if (client != null) {
                client.disconnect();
            }
        } catch (Exception ignored) {
            // dang dung task
        }
        producers.forEach(p -> {
            p.flush();
            p.close();
        });
    }

    private String json(String op, Serializable[] before, Serializable[] after) {
        return "{\"op\":\"" + op + "\",\"before\":" + row(before) + ",\"after\":" + row(after) + "}";
    }

    private String row(Serializable[] values) {
        if (values == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < values.length && i < columns.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(columns.get(i)).append("\":");
            Serializable v = values[i];
            if (v == null) {
                sb.append("null");
            } else if (v instanceof Number) {
                sb.append(v);
            } else {
                String s = v instanceof byte[] ? new String((byte[]) v, StandardCharsets.UTF_8) : v.toString();
                sb.append('"').append(s.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
            }
        }
        return sb.append('}').toString();
    }

    private List<String> loadColumns(String url, String user, String password) {
        List<String> result = new ArrayList<>();
        try (Connection c = DriverManager.getConnection(url, user, password);
             PreparedStatement ps = c.prepareStatement(
                 "SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? "
                     + "ORDER BY ORDINAL_POSITION")) {
            ps.setString(1, database);
            ps.setString(2, table);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(rs.getString(1));
                }
            }
        } catch (Exception e) {
            throw new ConnectException("Khong doc duoc schema cua bang", e);
        }
        return result;
    }

    private String[] currentPosition(String url, String user, String password) {
        try (Connection c = DriverManager.getConnection(url, user, password);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SHOW MASTER STATUS")) {
            rs.next();
            return new String[] {rs.getString(1), rs.getString(2)};
        } catch (Exception e) {
            throw new ConnectException("Khong doc duoc vi tri binlog hien tai", e);
        }
    }
}
