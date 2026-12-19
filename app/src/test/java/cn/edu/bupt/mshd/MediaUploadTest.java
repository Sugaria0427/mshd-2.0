package cn.edu.bupt.mshd;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class MediaUploadTest {
    private static final String IMG_CODE = "632626200206202105220204001011302001";
    private static final String AUD_CODE = "632626200206202105220204001012203002";
    private static final String VID_CODE = "632626200206202105220204001013302001";
    private static final String TXT_CODE = "632626200206202105220204001014302001";

    @Test
    @DisplayName("合法 PNG 与 JPEG 图像通过魔数与尺寸校验")
    void acceptsValidPngAndJpeg() throws Exception {
        byte[] png = encodeImage("png");
        var pngAsset = MediaUpload.inspect(IMG_CODE,
                new MockMultipartFile("file", IMG_CODE + ".png", "image/png", png));
        assertThat(pngAsset.mime()).isEqualTo("image/png");
        assertThat(pngAsset.carrier()).isEqualTo("1");

        byte[] jpg = encodeImage("jpg");
        var jpgAsset = MediaUpload.inspect(IMG_CODE,
                new MockMultipartFile("file", IMG_CODE + ".jpg", "image/jpeg", jpg));
        assertThat(jpgAsset.mime()).isEqualTo("image/jpeg");
        assertThat(jpgAsset.carrier()).isEqualTo("1");
    }

    @Test
    @DisplayName("DEF-05 回归：拒绝 8 字节伪 WAV，接受合法 12+ 字节 WAV 头")
    void enforcesWavHeaderLengthAndOffsets() throws Exception {
        byte[] forgedShortWav = "RIFFWAVE".getBytes(StandardCharsets.ISO_8859_1);
        assertThatThrownBy(() -> MediaUpload.inspect(AUD_CODE,
                new MockMultipartFile("file", AUD_CODE + ".wav", "audio/wav", forgedShortWav)))
                .isInstanceOf(ApiProblem.class);

        byte[] validWav = new byte[]{'R', 'I', 'F', 'F', 0x24, 0, 0, 0, 'W', 'A', 'V', 'E', 'f', 'm', 't', ' '};
        var wavAsset = MediaUpload.inspect(AUD_CODE,
                new MockMultipartFile("file", AUD_CODE + ".wav", "audio/wav", validWav));
        assertThat(wavAsset.carrier()).isEqualTo("2");
    }

    @Test
    @DisplayName("合法 MP4 与 UTF-8 文本通过；非法 UTF-8、损坏图片及不匹配文件名被拒绝")
    void validatesMp4Utf8AndFilenameBinding() throws Exception {
        byte[] mp4 = new byte[]{0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'};
        assertThat(MediaUpload.inspect(VID_CODE,
                new MockMultipartFile("file", VID_CODE + ".mp4", "video/mp4", mp4)).carrier()).isEqualTo("3");

        byte[] utf8 = "现场补充说明：果洛新村房屋受损。".getBytes(StandardCharsets.UTF_8);
        assertThat(MediaUpload.inspect(TXT_CODE,
                new MockMultipartFile("file", TXT_CODE + ".txt", "text/plain", utf8)).carrier()).isEqualTo("4");

        byte[] invalidUtf8 = new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0x80};
        assertThatThrownBy(() -> MediaUpload.inspect(TXT_CODE,
                new MockMultipartFile("file", TXT_CODE + ".txt", "text/plain", invalidUtf8)))
                .isInstanceOf(ApiProblem.class);

        assertThatThrownBy(() -> MediaUpload.inspect(IMG_CODE,
                new MockMultipartFile("file", "wrong-name.png", "image/png", encodeImage("png"))))
                .isInstanceOf(ApiProblem.class);

        assertThatThrownBy(() -> MediaUpload.inspect(IMG_CODE,
                new MockMultipartFile("file", IMG_CODE + ".png", "image/png", "not-an-image".getBytes())))
                .isInstanceOf(ApiProblem.class);
    }

    private static byte[] encodeImage(String format) throws Exception {
        var img = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }
}
