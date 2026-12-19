package cn.edu.bupt.mshd;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.apache.poi.hssf.eventusermodel.HSSFEventFactory;
import org.apache.poi.hssf.eventusermodel.HSSFListener;
import org.apache.poi.hssf.eventusermodel.HSSFRequest;
import org.apache.poi.hssf.eventusermodel.MissingRecordAwareHSSFListener;
import org.apache.poi.hssf.eventusermodel.dummyrecord.LastCellOfRowDummyRecord;
import org.apache.poi.hssf.record.BOFRecord;
import org.apache.poi.hssf.record.EOFRecord;
import org.apache.poi.hssf.record.LabelRecord;
import org.apache.poi.hssf.record.LabelSSTRecord;
import org.apache.poi.hssf.record.NumberRecord;
import org.apache.poi.hssf.record.RKRecord;
import org.apache.poi.hssf.record.Record;
import org.apache.poi.hssf.record.SSTRecord;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class RegionDictionary {
    private final Map<String, String> names = new HashMap<>(800_000);

    @Autowired
    RegionDictionary(@Value("${mshd.regions}") String filename) throws IOException {
        if (filename.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            loadCsv(filename);
        } else {
            Path path = Path.of(filename).toAbsolutePath().normalize();
            try (var file = new POIFSFileSystem(path.toFile(), true)) {
                var request = new HSSFRequest();
                request.addListenerForAllRecords(new MissingRecordAwareHSSFListener(new SheetReader()));
                new HSSFEventFactory().processWorkbookEvents(request, file);
            }
        }
        if (names.isEmpty()) {
            throw new IOException("地区字典没有可用的 12 位编码：" + filename);
        }
        LoggerFactory.getLogger(getClass()).info("Loaded {} region codes", names.size());
    }

    RegionDictionary(Map<String, String> entries) {
        names.putAll(entries);
    }

    private void loadCsv(String location) throws IOException {
        try (InputStream stream = location.startsWith("classpath:")
                ? new ClassPathResource(location.substring("classpath:".length())).getInputStream()
                : Files.newInputStream(Path.of(location).toAbsolutePath().normalize());
             var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String clean = line.replace("\uFEFF", "").strip();
                if (clean.isEmpty() || clean.startsWith("#")) continue;
                int comma = clean.indexOf(',');
                if (comma != 12) continue;
                String code = clean.substring(0, 12);
                String name = clean.substring(13).strip();
                if (code.matches("[0-9]{12}") && !name.isEmpty()) {
                    names.put(code, name);
                }
            }
        }
    }

    String name(String code) {
        return names.get(code);
    }

    private class SheetReader implements HSSFListener {
        private SSTRecord shared;
        private boolean inSheet;
        private final String[] cells = new String[6];

        @Override
        public void processRecord(Record record) {
            if (record instanceof SSTRecord table) {
                shared = table;
            } else if (record instanceof BOFRecord bof && bof.getType() == BOFRecord.TYPE_WORKSHEET) {
                inSheet = true;
            } else if (record instanceof EOFRecord) {
                inSheet = false;
            } else if (inSheet && record instanceof LabelSSTRecord label && label.getColumn() < cells.length) {
                cells[label.getColumn()] = shared.getString(label.getSSTIndex()).getString().strip();
            } else if (inSheet && record instanceof LabelRecord label && label.getColumn() < cells.length) {
                cells[label.getColumn()] = label.getValue().strip();
            } else if (inSheet && record instanceof NumberRecord number && number.getColumn() == 0) {
                cells[0] = String.format(java.util.Locale.ROOT, "%012d", (long) number.getValue());
            } else if (inSheet && record instanceof RKRecord number && number.getColumn() == 0) {
                cells[0] = String.format(java.util.Locale.ROOT, "%012d", (long) number.getRKNumber());
            } else if (inSheet && record instanceof LastCellOfRowDummyRecord) {
                storeRow();
            }
        }

        private void storeRow() {
            if (cells[0] != null && cells[0].matches("[0-9]{12}")) {
                var location = new StringBuilder();
                for (int i = 1; i < cells.length; i++) {
                    if (cells[i] != null && !cells[i].isBlank()) {
                        if (!location.isEmpty()) location.append(' ');
                        location.append(cells[i]);
                    }
                }
                names.put(cells[0], location.toString());
            }
            java.util.Arrays.fill(cells, null);
        }
    }
}
