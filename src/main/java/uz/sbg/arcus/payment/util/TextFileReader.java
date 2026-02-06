package uz.sbg.arcus.payment.util;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Чтение текстового файла из "неизвестной" кодировки (Arcus часто пишет CP866/CP1251).
 * Без внешних зависимостей: пробуем несколько кодировок и выбираем вариант с минимальным числом replacement-символов.
 */
public final class TextFileReader {

    private TextFileReader() {
    }

    public static String readBestEffort(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        if (bytes.length == 0) {
            return "";
        }

        Charset[] candidates = new Charset[] {
                StandardCharsets.UTF_8,
                Charset.forName("CP866"),
                Charset.forName("windows-1251")
        };

        String best = null;
        int bestScore = Integer.MAX_VALUE;

        for (Charset cs : candidates) {
            String s = new String(bytes, cs);
            int score = countReplacementChars(s);
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
            if (score == 0) {
                break;
            }
        }

        return best == null ? new String(bytes, StandardCharsets.UTF_8) : best;
    }

    private static int countReplacementChars(String s) {
        int c = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\uFFFD') {
                c++;
            }
        }
        return c;
    }
}
