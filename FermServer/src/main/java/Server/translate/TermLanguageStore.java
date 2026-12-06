package Server.translate;

import java.util.List;
import java.util.Map;

/**
 * 영어가 아닌 언어(ja, zh, ru)의 용어 이름·설명.
 * 팀 DB 의 terms 표에는 한국어·영어·(영어) 설명만 두고, 다른 언어로 분석한 결과의 용어 이름과 설명은 여기에 쌓는다.
 * 팀 DB 에 term_translations 표가 있으면 {@link TermLanguageDb}, 없으면 이 PC 파일 {@link TermLanguageFile}.
 */
public interface TermLanguageStore {

    /** 한 언어의 용어 하나. term·explanation 은 모를 수 있다 (null). */
    record Entry(String korean, String term, String english, String explanation) {
    }

    /**
     * 용어들을 저장한다. 같은 한국어 용어가 있으면 새 값으로 바꾸되, 새 값이 비어 있는 칸은 예전 값을 둔다.
     * 영어(en)는 terms 표가 맡으므로 저장하지 않는다.
     */
    void save(String language, List<Entry> entries);

    /** 한 언어의 용어 (한국어 가나다순). query 가 한국어·그 언어 이름·영어에 들어간 것만. 비우면 전체. */
    List<Entry> search(String language, String query);

    /** 한 언어의 용어 전체 (한국어 → 항목). 결과 화면 Key Terms 를 그 언어로 바꿀 때 쓴다. */
    Map<String, Entry> section(String language);

    /** 어디에 저장하는지 (서버 시작 로그용). */
    String describe();
}
