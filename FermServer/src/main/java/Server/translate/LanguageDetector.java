package Server.translate;

/**
 * 번역문이 어느 언어인지 글자 종류로 고른다 (en, ja, zh, ru).
 * DB 에 번역 언어를 따로 저장하지 않으므로 이력 화면은 번역문을 보고 언어를 알려 준다 (예전 결과도 그대로 된다).
 * 다른 언어 번역에도 괄호 속 영어 용어와 남은 한글이 섞이므로 글자 수로 비교한다 (한글은 세지 않는다).
 * UI 의 ResultPage.detectLanguage 와 같은 규칙.
 */
public final class LanguageDetector {

    private LanguageDetector() {
    }

    /** 번역문이 없으면 null. */
    public static String detect(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        int kana = 0, han = 0, cyrillic = 0, latin = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            switch (Character.UnicodeScript.of(cp)) {
                case HIRAGANA, KATAKANA -> kana++;
                case HAN -> han++;
                case CYRILLIC -> cyrillic++;
                case LATIN -> latin++;
                default -> { }
            }
        }
        if (kana >= 3) {
            return "ja";
        }
        if (cyrillic >= 5 && cyrillic * 2 >= latin && cyrillic >= han) {
            return "ru";
        }
        // 한자 한 글자는 영어 몇 글자 몫이라 한자는 4배로 친다
        if (han >= 5 && han * 4 >= latin) {
            return "zh";
        }
        return "en";
    }
}
