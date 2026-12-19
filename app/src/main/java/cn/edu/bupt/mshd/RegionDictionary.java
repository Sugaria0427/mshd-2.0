package cn.edu.bupt.mshd;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

@Component
class RegionDictionary {
    private final Map<String, String> names = new HashMap<>(800_000);
    private final TreeMap<String, String> provinces = new TreeMap<>();
    private final TreeMap<String, String> cities = new TreeMap<>();
    private final TreeMap<String, String> counties = new TreeMap<>();
    private final TreeMap<String, String> towns = new TreeMap<>();
    private String[] sortedCodes = new String[0];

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
        finalizeIndex();
        LoggerFactory.getLogger(getClass()).info("Loaded {} region codes ({} provinces, {} counties)",
                names.size(), provinces.size(), counties.size());
    }

    RegionDictionary(Map<String, String> entries) {
        entries.forEach((code, fullName) -> {
            if (code != null && code.matches("[0-9]{12}") && fullName != null && !fullName.isBlank()) {
                names.put(code, fullName.strip());
                indexFromFullName(code, fullName.strip());
            }
        });
        finalizeIndex();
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
                    indexFromFullName(code, name);
                }
            }
        }
    }

    private void finalizeIndex() {
        sortedCodes = names.keySet().toArray(new String[0]);
        Arrays.sort(sortedCodes);
    }

    String name(String code) {
        return names.get(code);
    }

    int size() {
        return names.size();
    }

    Map<String, String> parts(String code) {
        String full = names.get(code);
        if (full == null) {
            return Map.of();
        }
        String p2 = code.substring(0, 2);
        String p4 = code.substring(0, 4);
        String p6 = code.substring(0, 6);
        String p9 = code.substring(0, 9);
        String[] tokens = full.split("\\s+");
        String village = tokens.length > 0 ? tokens[tokens.length - 1] : full;
        Map<String, String> out = new LinkedHashMap<>();
        out.put("province", provinces.getOrDefault(p2, tokens.length > 0 ? tokens[0] : ""));
        out.put("city", cities.getOrDefault(p4, ""));
        out.put("county", counties.getOrDefault(p6, ""));
        out.put("town", towns.getOrDefault(p9, ""));
        out.put("village", village);
        return out;
    }

    List<Map<String, String>> children(String parentPrefix) {
        String prefix = parentPrefix == null ? "" : parentPrefix.strip();
        if (!prefix.isEmpty() && !prefix.matches("(?:[0-9]{2}|[0-9]{4}|[0-9]{6}|[0-9]{9})")) {
            throw ApiProblem.invalid("parent 须为空或 2、4、6、9 位行政区前缀");
        }
        return switch (prefix.length()) {
            case 0 -> mapSlice(provinces, "", "province");
            case 2 -> mapSlice(cities, prefix, "city");
            case 4 -> mapSlice(counties, prefix, "county");
            case 6 -> mapSlice(towns, prefix, "town");
            case 9 -> villageSlice(prefix);
            default -> List.of();
        };
    }

    List<Map<String, String>> search(String query, int limit) {
        String q = query == null ? "" : query.strip();
        int cap = Math.max(1, Math.min(limit, 50));
        if (q.isEmpty()) {
            return children("");
        }
        List<Map<String, String>> results = new ArrayList<>(cap);
        if (q.matches("[0-9]{1,12}")) {
            if (q.length() <= 2) addMatchingPrefix(results, provinces, q, "province", cap);
            if (q.length() <= 4 && results.size() < cap) addMatchingPrefix(results, cities, q, "city", cap);
            if (q.length() <= 6 && results.size() < cap) addMatchingPrefix(results, counties, q, "county", cap);
            if (q.length() <= 9 && results.size() < cap) addMatchingPrefix(results, towns, q, "town", cap);
            if (results.size() < cap) addMatchingVillagePrefix(results, q, cap);
            return results;
        }
        String lower = q.toLowerCase(Locale.ROOT);
        addKeywordMatches(results, provinces, lower, "province", cap);
        addKeywordMatches(results, cities, lower, "city", cap);
        addKeywordMatches(results, counties, lower, "county", cap);
        addKeywordMatches(results, towns, lower, "town", cap);
        if (results.size() < cap) {
            for (String code : sortedCodes) {
                String full = names.get(code);
                if (full != null && full.toLowerCase(Locale.ROOT).contains(lower)) {
                    results.add(regionItem(code, extractLastToken(full), full, "village"));
                    if (results.size() >= cap) break;
                }
            }
        }
        return results;
    }

    private List<Map<String, String>> mapSlice(TreeMap<String, String> map, String prefix, String level) {
        List<Map<String, String>> list = new ArrayList<>();
        if (prefix.isEmpty()) {
            map.forEach((k, v) -> list.add(regionItem(k, v, fullPathForPrefix(k), level)));
            return list;
        }
        for (var entry : map.tailMap(prefix, true).entrySet()) {
            if (!entry.getKey().startsWith(prefix)) break;
            list.add(regionItem(entry.getKey(), entry.getValue(), fullPathForPrefix(entry.getKey()), level));
        }
        return list;
    }

    private List<Map<String, String>> villageSlice(String prefix9) {
        List<Map<String, String>> list = new ArrayList<>();
        int idx = lowerBound(prefix9);
        for (int i = idx; i < sortedCodes.length; i++) {
            String code = sortedCodes[i];
            if (!code.startsWith(prefix9)) break;
            String full = names.get(code);
            list.add(regionItem(code, extractLastToken(full), full, "village"));
        }
        return list;
    }

    private void addMatchingPrefix(List<Map<String, String>> out, TreeMap<String, String> map,
                                   String prefix, String level, int cap) {
        for (var entry : map.tailMap(prefix, true).entrySet()) {
            if (!entry.getKey().startsWith(prefix) || out.size() >= cap) break;
            out.add(regionItem(entry.getKey(), entry.getValue(), fullPathForPrefix(entry.getKey()), level));
        }
    }

    private void addMatchingVillagePrefix(List<Map<String, String>> out, String prefix, int cap) {
        int idx = lowerBound(prefix);
        for (int i = idx; i < sortedCodes.length && out.size() < cap; i++) {
            String code = sortedCodes[i];
            if (!code.startsWith(prefix)) break;
            String full = names.get(code);
            out.add(regionItem(code, extractLastToken(full), full, "village"));
        }
    }

    private void addKeywordMatches(List<Map<String, String>> out, TreeMap<String, String> map,
                                   String lower, String level, int cap) {
        if (out.size() >= cap) return;
        for (var entry : map.entrySet()) {
            String full = fullPathForPrefix(entry.getKey());
            if (entry.getValue().toLowerCase(Locale.ROOT).contains(lower)
                    || full.toLowerCase(Locale.ROOT).contains(lower)) {
                out.add(regionItem(entry.getKey(), entry.getValue(), full, level));
                if (out.size() >= cap) return;
            }
        }
    }

    private int lowerBound(String prefix) {
        int idx = Arrays.binarySearch(sortedCodes, prefix);
        return idx >= 0 ? idx : -(idx + 1);
    }

    private String fullPathForPrefix(String code) {
        var parts = new ArrayList<String>(4);
        if (code.length() >= 2) appendUnique(parts, provinces.get(code.substring(0, 2)));
        if (code.length() >= 4) appendUnique(parts, cities.get(code.substring(0, 4)));
        if (code.length() >= 6) appendUnique(parts, counties.get(code.substring(0, 6)));
        if (code.length() >= 9) appendUnique(parts, towns.get(code.substring(0, 9)));
        return String.join(" ", parts);
    }

    private static void appendUnique(List<String> parts, String value) {
        if (value == null || value.isBlank()) return;
        if (parts.isEmpty() || !parts.get(parts.size() - 1).equals(value)) {
            parts.add(value);
        }
    }

    private static String extractLastToken(String full) {
        if (full == null || full.isBlank()) return "";
        int space = full.lastIndexOf(' ');
        return space >= 0 ? full.substring(space + 1) : full;
    }

    private static Map<String, String> regionItem(String code, String name, String fullName, String level) {
        Map<String, String> item = new LinkedHashMap<>();
        item.put("code", code);
        item.put("name", name == null ? "" : name);
        item.put("full_name", fullName == null ? "" : fullName);
        item.put("level", level);
        return item;
    }

    private void indexLevels(String code, String prov, String city, String county, String town) {
        String p = cleanPart(prov);
        String c = cleanPart(city);
        String co = cleanPart(county);
        String t = cleanPart(town);
        if (c.isEmpty()) c = p;
        if (co.isEmpty()) co = c;
        if (!p.isEmpty()) provinces.putIfAbsent(code.substring(0, 2), p);
        if (!c.isEmpty()) cities.putIfAbsent(code.substring(0, 4), c);
        if (!co.isEmpty()) counties.putIfAbsent(code.substring(0, 6), co);
        if (!t.isEmpty()) towns.putIfAbsent(code.substring(0, 9), t);
    }

    private void indexFromFullName(String code, String fullName) {
        String[] tokens = fullName.split("\\s+");
        if (tokens.length >= 5) {
            indexLevels(code, tokens[0], tokens[1], tokens[2], tokens[3]);
        } else if (tokens.length == 4) {
            indexLevels(code, tokens[0], tokens[0], tokens[1], tokens[2]);
        } else if (tokens.length == 3) {
            indexLevels(code, tokens[0], tokens[0], tokens[1], tokens[1]);
        } else if (tokens.length >= 1) {
            indexLevels(code, tokens[0], tokens[0], tokens[0], tokens[0]);
        }
    }

    private static String cleanPart(String s) {
        return s == null ? "" : s.strip();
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
                indexLevels(cells[0], cells[1], cells[2], cells[3], cells[4]);
            }
            java.util.Arrays.fill(cells, null);
        }
    }
}
