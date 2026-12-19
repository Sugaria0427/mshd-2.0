package cn.edu.bupt.mshd;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
class TextCodec {
    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter QUAKE_FORMAT =
            DateTimeFormatter.ofPattern("uuuuMMddHHmmss").withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern DIGITS = Pattern.compile("[0-9]{36}");
    private static final Pattern VALUE_UNIT = Pattern.compile("([+-]?[0-9]+(?:\\.[0-9]+)?)\\s*(\\S.*)?");
    private static final Set<String> LEVELS = Set.of("无", "轻微", "中等", "严重", "特别严重");
    private static final Set<String> AREA = Set.of("平方米", "㎡", "m2", "平方千米", "平方公里");
    private static final Set<String> MONEY = Set.of("元", "万元", "亿元");

    private static final Map<String, String> SOURCES = Map.ofEntries(
            Map.entry("100", "前方地震应急指挥部"), Map.entry("101", "后方地震应急指挥部"),
            Map.entry("120", "应急指挥技术系统"), Map.entry("121", "社会服务工程应急救援系统"),
            Map.entry("140", "危险区预评估工作组"), Map.entry("141", "地震应急指挥技术协调组"),
            Map.entry("142", "震后政府信息支持工作项目组"), Map.entry("180", "灾情快速上报接收处理系统"),
            Map.entry("181", "地方地震局应急信息服务相关技术系统"), Map.entry("199", "其他业务报送"),
            Map.entry("200", "互联网感知"), Map.entry("201", "通信网感知"), Map.entry("202", "舆情网感知"),
            Map.entry("203", "电力系统感知"), Map.entry("204", "交通系统感知"),
            Map.entry("205", "其他泛在感知"), Map.entry("300", "其他数据"));
    private static final Map<String, List<String>> TYPES = Map.of(
            "1", List.of("震情信息"),
            "2", List.of("死亡", "受伤", "失踪"),
            "3", List.of("土木", "砖木", "砖混", "框架", "其他"),
            "4", List.of("交通", "供水", "输油", "燃气", "电力", "通信", "水利"),
            "5", List.of("崩塌", "滑坡", "泥石流", "岩溶塌陷", "地裂缝", "地面沉降", "其他"));
    private static final Map<String, String> MAJORS = Map.of(
            "1", "震情", "2", "人员伤亡及失踪", "3", "房屋破坏", "4", "生命线工程灾情", "5", "次生灾害");
    private static final Map<String, List<Indicator>> INDICATORS = Map.of(
            "1", List.of(text("地理位置"), text("时间"), new Indicator("震级", Kind.MAGNITUDE, Set.of("级", "M"), "级"),
                    decimal("震源深度", Set.of("千米", "公里", "km")),
                    new Indicator("烈度", Kind.INTENSITY, Set.of("度"), "度")),
            "2", List.of(new Indicator("受灾人数", Kind.COUNT, Set.of("人"), "人"), level("受灾程度")),
            "3", List.of(decimal("一般损坏面积", AREA), decimal("严重损坏面积", AREA), level("受灾程度")),
            "4", List.of(new Indicator("受灾设施数", Kind.COUNT, Set.of("个", "处", "座", "条", "台"), "个"),
                    text("受灾范围"), level("受灾程度")),
            "5", List.of(decimal("灾害损失", MONEY), text("灾害范围"), level("受灾程度")));

    private final RegionDictionary regions;
    private final LongFunction<Map<String, String>> overridesLookup;
    private static final Map<String,String> CARRIERS = Map.of("0","文字","1","图片","2","音频","3","视频","4","其他");

    @Autowired
    TextCodec(RegionDictionary regions, DeliverySettings settings) {
        this(regions, settings::overrides);
    }

    TextCodec(RegionDictionary regions, LongFunction<Map<String, String>> overridesLookup) {
        this.regions = regions;
        this.overridesLookup = overridesLookup;
    }

    boolean canPublish(String type, String code) {
        return switch (type) {
            case "region" -> code.matches("[0-9]{12}") && regions.name(code) != null;
            case "source" -> code.matches("[1-3][0-9]{2}");
            case "carrier" -> CARRIERS.containsKey(code);
            case "type" -> code.matches("[1-5][0-9]{2}") &&
                    itemAt(TYPES.get(code.substring(0,1)),Integer.parseInt(code.substring(1))) != null;
            case "indicator" -> code.matches("[1-5][0-9]{3}") &&
                    itemAt(INDICATORS.get(code.substring(0,1)),Integer.parseInt(code.substring(1))) != null;
            default -> false;
        };
    }

    Map<String, Object> catalog(long dictionaryVersion) {
        var labels = overridesLookup.apply(dictionaryVersion);
        var sources = new java.util.TreeMap<String, String>(SOURCES);
        var carriers = new java.util.TreeMap<String, String>(CARRIERS);
        var subtypes = new java.util.LinkedHashMap<String, List<Map<String, String>>>();
        var indicators = new java.util.LinkedHashMap<String, List<Map<String, Object>>>();

        labels.forEach((key, value) -> {
            if (key.startsWith("source:")) sources.put(key.substring(7), value);
            else if (key.startsWith("carrier:")) carriers.put(key.substring(8), value);
        });

        for (String major : List.of("1", "2", "3", "4", "5")) {
            List<String> rawSubs = TYPES.get(major);
            List<Map<String, String>> subList = new ArrayList<>();
            for (int i = 0; i < rawSubs.size(); i++) {
                String code = major + String.format("%02d", i + 1);
                String name = labels.getOrDefault("type:" + code, rawSubs.get(i));
                subList.add(Map.of("code", code, "name", name, "major", major));
            }
            subtypes.put(major, subList);

            List<Indicator> rawInds = INDICATORS.get(major);
            List<Map<String, Object>> indList = new ArrayList<>();
            for (int i = 0; i < rawInds.size(); i++) {
                Indicator ind = rawInds.get(i);
                String indCode = String.format("%03d", i + 1);
                String name = labels.getOrDefault("indicator:" + major + indCode, ind.name());
                var row = new java.util.LinkedHashMap<String, Object>();
                row.put("code", indCode);
                row.put("name", name);
                row.put("kind", ind.kind().name());
                row.put("units", ind.units().stream().sorted().toList());
                row.put("default_unit", ind.defaultUnit());
                indList.add(row);
            }
            indicators.put(major, indList);
        }

        var out = new java.util.LinkedHashMap<String, Object>();
        out.put("version", dictionaryVersion);
        out.put("region_count", regions.size());
        out.put("sources", sources);
        out.put("carriers", carriers);
        out.put("majors", new java.util.TreeMap<>(MAJORS));
        out.put("subtypes", subtypes);
        out.put("indicators", indicators);
        out.put("levels", List.of("无", "轻微", "中等", "严重", "特别严重"));
        return out;
    }

    Map<String, Object> inspect(String code, String value, String unit, String description,
                                OffsetDateTime receivedAt, long dictionaryVersion, String classifiedCarrier) {
        String effectiveCarrier = classifiedCarrier;
        if (effectiveCarrier == null && code != null && code.length() == 36 && code.matches("[0-9]{36}")) {
            String c = code.substring(29, 30);
            if (!"0".equals(c) && CARRIERS.containsKey(c)) {
                effectiveCarrier = c;
            }
        }
        Validation v = check(code, value, unit, description, receivedAt, dictionaryVersion, effectiveCarrier);
        var out = new java.util.LinkedHashMap<String, Object>();
        out.put("business_code", code);
        out.put("dictionary_version", dictionaryVersion);
        out.put("status", v.decoded() == null ? "失败" : (v.errors().isEmpty() ? "有效" : "待校核"));
        out.put("decoded", v.decoded());
        out.put("errors", v.errors());
        if (v.decoded() != null) {
            out.put("region_parts", regions.parts(v.decoded().regionCode()));
            out.put("segments", Map.of(
                    "region", code.substring(0, 12),
                    "quake_time", code.substring(12, 26),
                    "source", code.substring(26, 29),
                    "carrier", code.substring(29, 30),
                    "disaster", code.substring(30, 36)));
        }
        return out;
    }

    Validation check(String code, String value, String unit, String description, OffsetDateTime receivedAt,
                     long dictionaryVersion, String classifiedCarrier) {
        if (code == null || code.length() != 36) {
            return Validation.hard("LENGTH", "业务编码必须为 36 位");
        }
        if (!DIGITS.matcher(code).matches()) {
            return Validation.hard("CHARSET", "业务编码只能包含 ASCII 数字");
        }
        var errors = new ArrayList<FieldError>();
        var labels = overridesLookup.apply(dictionaryVersion);
        var regionCode = code.substring(0, 12);
        var regionName = labels.getOrDefault("region:"+regionCode,regions.name(regionCode));
        if (regionName == null) errors.add(error("REGION", "地区编码不在课程字典中"));
        OffsetDateTime quakeTime = parseQuakeTime(code.substring(12, 26), receivedAt, errors);
        var source = code.substring(26, 29);
        var sourceName = labels.getOrDefault("source:"+source,SOURCES.get(source));
        if (sourceName == null) errors.add(error("SOURCE", "来源码不在字典中"));
        var carrier = code.substring(29, 30);
        if (!CARRIERS.containsKey(carrier)) errors.add(error("CARRIER", "未知载体码"));
        if (classifiedCarrier == null && !carrier.equals("0")) errors.add(error("CARRIER", "该编码须通过媒体入口上传"));
        if (classifiedCarrier != null && carrier.equals("0")) errors.add(error("CARRIER", "文字记录请使用文字接入"));
        var major = code.substring(30, 31);
        var subtype = itemAt(TYPES.get(major), Integer.parseInt(code.substring(31, 33)));
        if (subtype == null) errors.add(error("DISASTER_TYPE", "灾情大类和子类组合无效"));
        var indicatorCode = code.substring(33);
        var indicator = itemAt(INDICATORS.get(major), Integer.parseInt(indicatorCode));
        if (indicator == null) errors.add(error("INDICATOR", "指标不适用于该灾情大类"));
        if (!errors.isEmpty()) return new Validation(null, List.copyOf(errors));

        if (value == null && description != null) {
            var split = VALUE_UNIT.matcher(description.strip());
            if (split.matches()) {
                value = split.group(1);
                if (unit == null) unit = split.group(2);
            } else {
                value = description;
            }
        }
        if (classifiedCarrier != null && !carrier.equals(classifiedCarrier)) {
            errors.add(error("FILE_TYPE", "文件实际类型与载体码不符"));
        }
        if (value != null && !value.isBlank()) {
            value = value.strip();
            unit = unit == null || unit.isBlank() ? indicator.defaultUnit() : unit.strip();
            validateValue(indicator, value, unit, errors);
        } else if (classifiedCarrier == null) {
            return Validation.hard("VALUE", "缺少指标值");
        }
        var decoded = new Decoded(code, regionCode, regionName, quakeTime, source, sourceName,
                carrier, labels.getOrDefault("carrier:"+carrier,CARRIERS.get(carrier)), code.substring(30, 33),
                MAJORS.get(major), labels.getOrDefault("type:"+code.substring(30,33),subtype), indicatorCode,
                labels.getOrDefault("indicator:"+major+indicatorCode,indicator.name()),
                value, unit, description);
        return new Validation(decoded, List.copyOf(errors));
    }

    private static OffsetDateTime parseQuakeTime(String raw, OffsetDateTime receivedAt, List<FieldError> errors) {
        try {
            var quake = LocalDateTime.parse(raw, QUAKE_FORMAT).atZone(BUSINESS_ZONE).toOffsetDateTime();
            if (quake.getYear() < 1 || quake.isAfter(receivedAt)) {
                errors.add(error("QUAKE_TIME", "地震时间须在接收时间之前或与其相同"));
            }
            return quake;
        } catch (java.time.DateTimeException e) {
            errors.add(error("QUAKE_TIME", "地震时间不是有效的日期时刻"));
            return null;
        }
    }

    private static void validateValue(Indicator indicator, String value, String unit, List<FieldError> errors) {
        if (indicator.kind() == Kind.TEXT) return;
        if (indicator.kind() == Kind.LEVEL) {
            if (!LEVELS.contains(value)) errors.add(error("VALUE", "程度不在等级字典中"));
            return;
        }
        BigDecimal number;
        try {
            number = new BigDecimal(value);
        } catch (NumberFormatException e) {
            errors.add(error("VALUE", "指标值须为数字"));
            return;
        }
        if (unit == null || !indicator.units().contains(unit)) {
            errors.add(error("UNIT", unit == null ? "缺少指标单位" : "单位不适用于此指标"));
            return;
        }
        if (number.signum() < 0) {
            errors.add(error("VALUE", "指标值须为非负数"));
        } else if (indicator.kind() == Kind.COUNT && !isInteger(number)) {
            errors.add(error("VALUE", "计数须为整数"));
        } else if (indicator.kind() == Kind.MAGNITUDE && number.compareTo(BigDecimal.TEN) > 0) {
            errors.add(error("VALUE", "震级须在 0 至 10 之间"));
        } else if (indicator.kind() == Kind.INTENSITY
                && (!isInteger(number) || number.compareTo(BigDecimal.ONE) < 0
                || number.compareTo(BigDecimal.valueOf(12)) > 0)) {
            errors.add(error("VALUE", "烈度须为 1 至 12 的整数"));
        }
    }

    private static boolean isInteger(BigDecimal number) {
        return number.signum() == 0 || number.scale() <= 0
                || (number.scale() < number.precision() && number.stripTrailingZeros().scale() <= 0);
    }

    private static <T> T itemAt(List<T> options, int oneBasedIndex) {
        return options != null && oneBasedIndex > 0 && oneBasedIndex <= options.size()
                ? options.get(oneBasedIndex - 1) : null;
    }

    static FieldError error(String segment, String reason) {
        return new FieldError(segment, reason, "核对原始录入值和 MSHD 2.0 编码字典");
    }

    private static Indicator text(String name) { return new Indicator(name, Kind.TEXT, Set.of(), null); }
    private static Indicator level(String name) { return new Indicator(name, Kind.LEVEL, Set.of(), null); }
    private static Indicator decimal(String name, Set<String> units) {
        return new Indicator(name, Kind.DECIMAL, units, null);
    }

    enum Kind { TEXT, LEVEL, COUNT, DECIMAL, MAGNITUDE, INTENSITY }
    record Indicator(String name, Kind kind, Set<String> units, String defaultUnit) {}
    record FieldError(String segment, String reason, String hint) {}
    record Decoded(String businessCode, String regionCode, String regionName, OffsetDateTime quakeTime,
                   String sourceCode, String sourceName, String carrierCode, String carrierName,
                   String disasterTypeCode, String majorName, String subtypeName, String indicatorCode,
                   String indicatorName, String indicatorValue, String unit, String originalDescription) {}
    record Validation(Decoded decoded, List<FieldError> errors) {
        static Validation hard(String segment, String reason) {
            return new Validation(null, List.of(error(segment, reason)));
        }
    }
}
