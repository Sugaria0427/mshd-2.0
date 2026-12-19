package cn.edu.bupt.mshd;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import org.springframework.web.multipart.MultipartFile;

final class MediaUpload {
    private static final Map<String,String> EXT = Map.of("png","image/png","jpg","image/jpeg",
            "jpeg","image/jpeg","gif","image/gif","mp3","audio/mpeg","wav","audio/wav","mp4","video/mp4","txt","text/plain");

    static Asset inspect(String code, MultipartFile upload) throws IOException {
        var filename=java.util.Objects.toString(upload.getOriginalFilename(),"");
        if (!filename.matches("[0-9]{36}\\.[A-Za-z0-9]{2,5}") || !filename.startsWith(code+".")) {
            throw ApiProblem.invalid("媒体文件名必须为业务编码加扩展名");
        }
        byte[] data=upload.getBytes();
        String mime=EXT.get(filename.substring(37).toLowerCase(Locale.ROOT));
        if (mime==null || !matches(mime,data)) throw ApiProblem.invalid("文件损坏或媒体格式不受支持");
        return new Asset(filename,mime,carrier(mime),data);
    }

    static String carrier(String mime) {
        return switch (mime.split("/")[0]) {
            case "image" -> "1";
            case "audio" -> "2";
            case "video" -> "3";
            default -> "4";
        };
    }

    private static boolean matches(String mime, byte[] data) {
        String prefix = new String(data, 0, Math.min(data.length, 12), StandardCharsets.ISO_8859_1);
        return switch (mime) {
            case "image/png", "image/jpeg", "image/gif" -> validImage(mime, data);
            case "audio/mpeg" -> prefix.startsWith("ID3")
                    || (data.length >= 4 && (data[0] & 255) == 255 && (data[1] & 224) == 224);
            case "audio/wav" -> data.length >= 12 && prefix.startsWith("RIFF")
                    && prefix.substring(8, 12).equals("WAVE");
            case "video/mp4" -> data.length >= 8 && prefix.substring(4, 8).equals("ftyp");
            case "text/plain" -> isValidUtf8(data);
            default -> false;
        };
    }

    private static boolean isValidUtf8(byte[] data) {
        if (data.length == 0) {
            return false;
        }
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    private static boolean validImage(String mime, byte[] data) {
        try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(new java.io.ByteArrayInputStream(data))) {
            var readers = javax.imageio.ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return false;
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if ("jpg".equals(format)) {
                    format = "jpeg";
                }
                return ("image/" + format).equals(mime)
                        && (long) reader.getWidth(0) * reader.getHeight(0) <= 12_000_000
                        && reader.read(0) != null;
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    record Asset(String name,String mime,String carrier,byte[] data) {}
}
