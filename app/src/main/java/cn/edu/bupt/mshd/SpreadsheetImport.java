package cn.edu.bupt.mshd;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.apache.commons.csv.CSVFormat;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

@Component
class SpreadsheetImport {
    private static final Map<String, String> HEADERS = Map.ofEntries(
            Map.entry("id", "business_code"), Map.entry("业务编码", "business_code"),
            Map.entry("business_code", "business_code"), Map.entry("描述", "description"),
            Map.entry("description", "description"), Map.entry("指标值", "indicator_value"),
            Map.entry("indicator_value", "indicator_value"), Map.entry("单位", "unit"), Map.entry("unit", "unit"),
            Map.entry("观测时间", "observed_at"), Map.entry("observed_at", "observed_at"),
            Map.entry("上报时间", "reported_at"), Map.entry("reported_at", "reported_at"));
    private final ObjectMapper json;

    SpreadsheetImport(ObjectMapper json) {
        this.json = json;
    }

    ArrayNode read(MultipartFile file) {
        if (file.isEmpty()) throw ApiProblem.invalid("请选择有数据的表格");
        String name = java.util.Objects.toString(file.getOriginalFilename(), "").toLowerCase(Locale.ROOT);
        try {
            if (name.endsWith(".csv")) return csv(file);
            if (name.endsWith(".xls") || name.endsWith(".xlsx")) return excel(file);
        } catch (ApiProblem problem) {
            throw problem;
        } catch (IOException | RuntimeException e) {
            throw ApiProblem.invalid("无法读取表格，请检查文件格式和内容");
        }
        throw ApiProblem.invalid("仅支持 .csv、.xls 和 .xlsx");
    }

    private ArrayNode csv(MultipartFile file) throws IOException {
        var result = json.createArrayNode();
        try (var reader = new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8.newDecoder());
             var parser = CSVFormat.DEFAULT.parse(reader)) {
            var records = parser.iterator();
            if (!records.hasNext()) throw ApiProblem.invalid("表格缺少表头");
            var first = records.next();
            var columns = columns(first.size(), first::get);
            while (records.hasNext()) {
                var row = records.next();
                if (row.stream().allMatch(String::isBlank)) continue;
                var item = json.createObjectNode().put("line_no", row.getRecordNumber());
                columns.forEach((index, key) -> {
                    if (row.isSet(index)) item.put(key, row.get(index));
                });
                add(result, item);
            }
        }
        return result;
    }

    private ArrayNode excel(MultipartFile file) throws IOException {
        var result = json.createArrayNode();
        var formatter = new DataFormatter(Locale.ROOT);
        try (var data = file.getInputStream(); var book = WorkbookFactory.create(data)) {
            if (book.getNumberOfSheets() == 0) throw ApiProblem.invalid("工作簿没有工作表");
            var sheet = book.getSheetAt(0);
            var first = sheet.getRow(0);
            if (first == null) throw ApiProblem.invalid("第一行应包含表头");
            var columns = columns(first.getLastCellNum(), index -> formatter.formatCellValue(first.getCell(index)));
            for (var row : sheet) {
                if (row.getRowNum() == 0) continue;
                var item = json.createObjectNode().put("line_no", row.getRowNum() + 1);
                columns.forEach((index, key) -> copyCell(item, key, row.getCell(index), formatter));
                if (item.size() > 1) add(result, item);
            }
        }
        return result;
    }

    private void copyCell(ObjectNode item, String key, Cell cell, DataFormatter formatter) {
        if (cell == null || cell.getCellType() == CellType.BLANK) return;
        if (key.equals("business_code") && cell.getCellType() != CellType.STRING) {
            item.putObject(key).put("original_display", formatter.formatCellValue(cell));
        } else if (cell.getCellType() == CellType.NUMERIC && key.endsWith("_at") && DateUtil.isCellDateFormatted(cell)) {
            item.put(key, cell.getLocalDateTimeCellValue().toString());
        } else {
            String value = formatter.formatCellValue(cell);
            if (!value.isBlank()) item.put(key, value);
        }
    }

    private Map<Integer, String> columns(int count, java.util.function.IntFunction<String> name) {
        var result = new HashMap<Integer, String>();
        for (int i = 0; i < count; i++) {
            String normalized = name.apply(i).replace("\uFEFF", "").strip().toLowerCase(Locale.ROOT);
            String field = HEADERS.get(normalized);
            if (field == null) continue;
            if (result.containsValue(field)) throw ApiProblem.invalid("列重复：" + normalized);
            result.put(i, field);
        }
        if (!result.containsValue("business_code")
                || (!result.containsValue("description") && !result.containsValue("indicator_value"))) {
            throw ApiProblem.invalid("表头需要业务编码，以及描述或指标值");
        }
        return result;
    }

    private void add(ArrayNode result, ObjectNode item) {
        if (result.size() >= IngestService.MAX_ITEMS) throw ApiProblem.invalid("单批最多导入 1000 条");
        result.add(item);
    }
}
