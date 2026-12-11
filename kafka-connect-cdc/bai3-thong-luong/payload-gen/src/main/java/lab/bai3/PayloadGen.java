package lab.bai3;

import com.google.protobuf.util.JsonFormat;
import lab.bai3.proto.Attribute;
import lab.bai3.proto.Product;
import lab.bai3.proto.ProductBatch;
import lab.bai3.proto.Variant;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.Random;
import java.util.UUID;

/**
 * Sinh payload product_request giong nhau o hai dinh dang JSON va protobuf.
 *
 *   java -jar payload-gen.jar sizes
 *       In kich thuoc payload cua 1, 200, 1000 san pham o hai dinh dang.
 *
 *   java -jar payload-gen.jar json N
 *       In mot dong JSON cua N san pham.
 *
 *   java -jar payload-gen.jar insert JDBC_URL json|proto IMPORT_ID TONG_SO_SP SO_SP_MOI_MESSAGE
 *       Ghi mot lan import vao bang outbox_json hoac outbox_proto trong MOT transaction,
 *       cat thanh cac event moi event chua SO_SP_MOI_MESSAGE san pham.
 */
public class PayloadGen {

    private static final String[] COLORS = {"Den", "Trang", "Xanh navy", "Do do", "Xam"};
    private static final String[] SIZES = {"S", "M", "L", "XL"};
    private static final String[] ATTR_CODES = {
        "material", "origin", "brand", "warranty_months", "weight_gram", "style", "season",
        "collar", "sleeve", "fit", "pattern", "care", "thickness", "elasticity", "lining",
        "pocket", "closure", "occasion", "gender", "age_group"};
    private static final String DESCRIPTION =
        "Ao thun cotton 100 phan tram, det kim mat do cao, tham hut mo hoi tot, giu form sau nhieu lan giat. "
      + "Duong may doi o vai va tay giup ao ben hon khi mac hang ngay. Phu hop di lam, di choi, tap the thao nhe. "
      + "Huong dan bao quan: giat nuoc lanh, khong dung chat tay, phoi trong bong ram, ui o nhiet do thap. "
      + "San pham duoc kiem tra chat luong truoc khi giao, doi tra trong 30 ngay neu loi tu nha san xuat.";

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("insert")) {
            insert(args[1], args[2], args[3], Integer.parseInt(args[4]), Integer.parseInt(args[5]));
        } else if (args.length > 1 && args[0].equals("json")) {
            // In ra mot dong JSON cua N san pham, dung de thu gioi han kich thuoc bang console producer
            System.out.println(json(batch("import-1", 1, 1, 1, Integer.parseInt(args[1]))));
        } else {
            sizes();
        }
    }

    static Product product(int i) {
        Random rnd = new Random(i);
        Product.Builder p = Product.newBuilder()
            .setId(i)
            .setSku(String.format("SKU-%06d", i))
            .setName("Ao thun cotton co tron mau so " + i)
            .setDescription(DESCRIPTION)
            .setPrice(10_000L * (10 + rnd.nextInt(500)))
            .setCategoryId(100 + rnd.nextInt(50));
        for (String code : ATTR_CODES) {
            p.addAttributes(Attribute.newBuilder().setCode(code).setValue(code + "-gia-tri-" + rnd.nextInt(20)));
        }
        for (int v = 0; v < 4; v++) {
            Variant.Builder vb = Variant.newBuilder()
                .setSku(String.format("SKU-%06d-%d", i, v))
                .setColor(COLORS[rnd.nextInt(COLORS.length)])
                .setSize(SIZES[v])
                .setPrice(p.getPrice() + 10_000L * v)
                .setStock(rnd.nextInt(500));
            for (int a = 0; a < 3; a++) {
                vb.addAttributes(Attribute.newBuilder().setCode(ATTR_CODES[a]).setValue("bien-the-" + rnd.nextInt(10)));
            }
            p.addVariants(vb);
        }
        for (int k = 0; k < 4; k++) {
            p.addImageUrls(String.format("https://cdn.example.com/p/%06d/%d.jpg", i, k));
        }
        return p.build();
    }

    static ProductBatch batch(String importId, int part, int totalParts, int from, int count) {
        ProductBatch.Builder b = ProductBatch.newBuilder()
            .setImportId(importId).setPartIndex(part).setTotalParts(totalParts);
        for (int i = from; i < from + count; i++) {
            b.addProducts(product(i));
        }
        return b.build();
    }

    static String json(ProductBatch b) throws Exception {
        return JsonFormat.printer().omittingInsignificantWhitespace().print(b);
    }

    static void sizes() throws Exception {
        System.out.printf("%-12s %14s %14s %8s%n", "so san pham", "JSON (byte)", "protobuf (byte)", "ti le");
        for (int n : new int[] {1, 200, 1000}) {
            ProductBatch b = batch("import-1", 1, 1, 1, n);
            int j = json(b).getBytes(StandardCharsets.UTF_8).length;
            int p = b.toByteArray().length;
            System.out.printf("%-12d %14d %14d %7.2fx%n", n, j, p, (double) j / p);
        }
    }

    static void insert(String url, String format, String importId, int total, int perMessage) throws Exception {
        String table = format.equals("proto") ? "outbox_proto" : "outbox_json";
        int parts = (total + perMessage - 1) / perMessage;
        long bytes = 0;
        try (Connection c = DriverManager.getConnection(url)) {
            c.setAutoCommit(false);
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO " + table + " (id, aggregatetype, aggregateid, type, payload) VALUES (?, ?, ?, ?, ?)")) {
                for (int part = 1; part <= parts; part++) {
                    int from = 1 + (part - 1) * perMessage;
                    int count = Math.min(perMessage, total - from + 1);
                    ProductBatch b = batch(importId, part, parts, from, count);
                    ps.setString(1, UUID.randomUUID().toString());
                    ps.setString(2, "product_request");
                    ps.setString(3, "tenant-1");
                    ps.setString(4, "ProductRequestImported");
                    if (format.equals("proto")) {
                        byte[] payload = b.toByteArray();
                        bytes += payload.length;
                        ps.setBytes(5, payload);
                    } else {
                        String payload = json(b);
                        bytes += payload.getBytes(StandardCharsets.UTF_8).length;
                        ps.setString(5, payload);
                    }
                    ps.addBatch();
                }
                ps.executeBatch();
            }
            c.commit();
        }
        System.out.printf("%s: %d san pham, %d event, tong payload %d byte, trung binh %d byte/event%n",
            table, total, parts, bytes, bytes / parts);
    }
}
