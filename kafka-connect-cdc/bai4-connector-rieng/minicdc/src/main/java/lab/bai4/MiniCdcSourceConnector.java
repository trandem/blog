package lab.bai4;

import org.apache.kafka.common.config.ConfigDef;
import org.apache.kafka.connect.connector.Task;
import org.apache.kafka.connect.source.SourceConnector;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Connector chi lam ba viec: khai bao cau hinh, kiem tra cau hinh, va chia viec cho task.
 * Binlog la mot day co thu tu duy nhat, nen luon chia cho dung 1 task.
 */
public class MiniCdcSourceConnector extends SourceConnector {

    static final ConfigDef CONFIG = new ConfigDef()
        .define("mysql.host", ConfigDef.Type.STRING, ConfigDef.Importance.HIGH, "Host MySQL")
        .define("mysql.port", ConfigDef.Type.INT, 3306, ConfigDef.Importance.HIGH, "Cong MySQL")
        .define("mysql.user", ConfigDef.Type.STRING, ConfigDef.Importance.HIGH, "User doc binlog")
        .define("mysql.password", ConfigDef.Type.PASSWORD, ConfigDef.Importance.HIGH, "Mat khau")
        .define("mysql.server.id", ConfigDef.Type.LONG, ConfigDef.Importance.HIGH, "server_id rieng cua connector")
        .define("table", ConfigDef.Type.STRING, ConfigDef.Importance.HIGH, "Bang can capture, dang db.table")
        .define("topic", ConfigDef.Type.STRING, ConfigDef.Importance.HIGH, "Topic nhan du lieu")
        .define("checkpoint.topic", ConfigDef.Type.STRING, "minicdc.checkpoints", ConfigDef.Importance.MEDIUM,
            "Topic nhan record rong mang offset, khong ai doc")
        .define("producer.count", ConfigDef.Type.INT, 1, ConfigDef.Range.atLeast(1), ConfigDef.Importance.HIGH,
            "So producer tu tao")
        .define("producer.bootstrap.servers", ConfigDef.Type.STRING, ConfigDef.Importance.HIGH, "Kafka cho producer tu tao");

    private Map<String, String> props;

    @Override
    public void start(Map<String, String> props) {
        this.props = new HashMap<>(props);
    }

    @Override
    public Class<? extends Task> taskClass() {
        return MiniCdcSourceTask.class;
    }

    @Override
    public List<Map<String, String>> taskConfigs(int maxTasks) {
        return List.of(props);
    }

    @Override
    public void stop() {
    }

    @Override
    public ConfigDef config() {
        return CONFIG;
    }

    @Override
    public String version() {
        return "1.0";
    }
}
