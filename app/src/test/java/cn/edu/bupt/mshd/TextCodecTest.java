package cn.edu.bupt.mshd;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TextCodecTest {
    private static final String PREFIX = "63262620020620210522020400";
    private static final OffsetDateTime RECEIVED = OffsetDateTime.of(2026, 12, 19, 12, 0, 0, 0, ZoneOffset.ofHours(8));

    private TextCodec codec;

    @BeforeEach
    void setUp() {
        var regions = new RegionDictionary(Map.of(
                "632626200206", "青海省 果洛藏族自治州 玛多县 黄河乡 果洛新村",
                "110101001001", "北京市 东城区 东华门街道 多福巷社区"
        ));
        codec = new TextCodec(regions, version -> version >= 2L
                ? Map.of("source:101", "后方指挥部 V2", "source:102", "扩展应急分队")
                : Map.of());
    }

    @Test
    @DisplayName("标准 36 位编码样例完整解码（AC-04）")
    void decodesStandardSampleAccurately() {
        var result = codec.check(PREFIX + "1010302001", null, null, "500平方米", RECEIVED, 1L, null);
        assertThat(result.errors()).isEmpty();
        assertThat(result.decoded()).isNotNull();
        assertThat(result.decoded().regionName()).contains("果洛新村");
        assertThat(result.decoded().sourceName()).isEqualTo("后方地震应急指挥部");
        assertThat(result.decoded().carrierName()).isEqualTo("文字");
        assertThat(result.decoded().majorName()).isEqualTo("房屋破坏");
        assertThat(result.decoded().subtypeName()).isEqualTo("砖木");
        assertThat(result.decoded().indicatorName()).isEqualTo("一般损坏面积");
        assertThat(result.decoded().indicatorValue()).isEqualTo("500");
        assertThat(result.decoded().unit()).isEqualTo("平方米");
    }

    @Test
    @DisplayName("编码长度与字符集边界隔离（AC-02）")
    void rejectsInvalidLengthAndCharset() {
        assertThat(codec.check(PREFIX + "101030200", "500", "平方米", null, RECEIVED, 1L, null)
                .errors().get(0).segment()).isEqualTo("LENGTH");
        assertThat(codec.check(PREFIX + "10103020019", "500", "平方米", null, RECEIVED, 1L, null)
                .errors().get(0).segment()).isEqualTo("LENGTH");
        assertThat(codec.check(PREFIX + "101030200A", "500", "平方米", null, RECEIVED, 1L, null)
                .errors().get(0).segment()).isEqualTo("CHARSET");
    }

    @Test
    @DisplayName("未知地区码、非法日期、未来地震时间、非法组合隔离（AC-02）")
    void rejectsUnknownDictionaryAndInvalidDates() {
        var unknownRegion = codec.check("130127200206202105220204001010302001", "500", "平方米", null, RECEIVED, 1L, null);
        assertThat(unknownRegion.decoded()).isNull();
        assertThat(unknownRegion.errors()).anyMatch(e -> "REGION".equals(e.segment()));

        var badLeapDate = codec.check("632626200206202102290204001010302001", "500", "平方米", null, RECEIVED, 1L, null);
        assertThat(badLeapDate.decoded()).isNull();
        assertThat(badLeapDate.errors()).anyMatch(e -> "QUAKE_TIME".equals(e.segment()));

        var futureQuake = codec.check("632626200206202701010000001010302001", "500", "平方米", null, RECEIVED, 1L, null);
        assertThat(futureQuake.decoded()).isNull();
        assertThat(futureQuake.errors()).anyMatch(e -> "QUAKE_TIME".equals(e.segment()));

        var badIndicator = codec.check(PREFIX + "1010203005", "5", "人", null, RECEIVED, 1L, null);
        assertThat(badIndicator.decoded()).isNull();
        assertThat(badIndicator.errors()).anyMatch(e -> "INDICATOR".equals(e.segment()));
    }

    @Test
    @DisplayName("两级校验：语义/单位/数值边界错误进入待校核（AC-03）")
    void marksSemanticErrorsAsReviewWhileKeepingDecodedRecord() {
        var wrongUnit = codec.check(PREFIX + "1010203001", null, null, "500平方米", RECEIVED, 1L, null);
        assertThat(wrongUnit.decoded()).isNotNull();
        assertThat(wrongUnit.errors()).extracting(TextCodec.FieldError::segment).containsExactly("UNIT");

        var negativeCount = codec.check(PREFIX + "1010201001", "-3", "人", null, RECEIVED, 1L, null);
        assertThat(negativeCount.decoded()).isNotNull();
        assertThat(negativeCount.errors()).extracting(TextCodec.FieldError::segment).containsExactly("VALUE");

        var decimalCount = codec.check(PREFIX + "1010201001", "3.5", "人", null, RECEIVED, 1L, null);
        assertThat(decimalCount.decoded()).isNotNull();
        assertThat(decimalCount.errors()).extracting(TextCodec.FieldError::segment).containsExactly("VALUE");

        var badMagnitude = codec.check(PREFIX + "1010101003", "10.5", "级", null, RECEIVED, 1L, null);
        assertThat(badMagnitude.decoded()).isNotNull();
        assertThat(badMagnitude.errors()).extracting(TextCodec.FieldError::segment).containsExactly("VALUE");

        var badIntensity = codec.check(PREFIX + "1010101005", "13", "度", null, RECEIVED, 1L, null);
        assertThat(badIntensity.decoded()).isNotNull();
        assertThat(badIntensity.errors()).extracting(TextCodec.FieldError::segment).containsExactly("VALUE");

        var badLevel = codec.check(PREFIX + "1010203002", "很重", null, null, RECEIVED, 1L, null);
        assertThat(badLevel.decoded()).isNotNull();
        assertThat(badLevel.errors()).extracting(TextCodec.FieldError::segment).containsExactly("VALUE");
    }

    @Test
    @DisplayName("极端大指数整数与载体入口边界")
    void handlesExtremeCountAndCarrierMismatch() {
        var extreme = codec.check(PREFIX + "1010203001", "100e+2147483647", "人", null, RECEIVED, 1L, null);
        assertThat(extreme.errors()).isEmpty();

        var mediaThroughText = codec.check(PREFIX + "1011302001", "500", "平方米", null, RECEIVED, 1L, null);
        assertThat(mediaThroughText.decoded()).isNull();
        assertThat(mediaThroughText.errors()).anyMatch(e -> "CARRIER".equals(e.segment()));

        var wrongFileCarrier = codec.check(PREFIX + "1012203002", null, null, null, RECEIVED, 1L, "3");
        assertThat(wrongFileCarrier.decoded()).isNotNull();
        assertThat(wrongFileCarrier.errors()).extracting(TextCodec.FieldError::segment).containsExactly("FILE_TYPE");
    }

    @Test
    @DisplayName("字典版本覆盖：历史版本保留旧名，新版本生效扩展来源（FR-17 / NFR-08）")
    void appliesDictionaryVersionSnapshots() {
        var v1 = codec.check(PREFIX + "1010302001", "500", "平方米", null, RECEIVED, 1L, null);
        assertThat(v1.decoded().sourceName()).isEqualTo("后方地震应急指挥部");

        var v2 = codec.check(PREFIX + "1010302001", "500", "平方米", null, RECEIVED, 2L, null);
        assertThat(v2.decoded().sourceName()).isEqualTo("后方指挥部 V2");

        var extV1 = codec.check(PREFIX + "1020302001", "500", "平方米", null, RECEIVED, 1L, null);
        assertThat(extV1.decoded()).isNull();
        assertThat(extV1.errors()).anyMatch(e -> "SOURCE".equals(e.segment()));

        var extV2 = codec.check(PREFIX + "1020302001", "500", "平方米", null, RECEIVED, 2L, null);
        assertThat(extV2.errors()).isEmpty();
        assertThat(extV2.decoded().sourceName()).isEqualTo("扩展应急分队");
    }

    @Test
    @DisplayName("字典发布项准入校验")
    void validatesDictionaryPublishRules() {
        assertThat(codec.canPublish("source", "102")).isTrue();
        assertThat(codec.canPublish("source", "999")).isFalse();
        assertThat(codec.canPublish("region", "632626200206")).isTrue();
        assertThat(codec.canPublish("region", "999999999999")).isFalse();
        assertThat(codec.canPublish("indicator", "3001")).isTrue();
        assertThat(codec.canPublish("indicator", "3999")).isFalse();
    }
}
