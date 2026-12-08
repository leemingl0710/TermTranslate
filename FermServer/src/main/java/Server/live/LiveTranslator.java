package Server.live;

import Server.extract.Item;
import Server.translate.Translation;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** 강의 하나의 번역·요약. 실제 구현은 {@link Server.translate.LlmLiveTranslator}. */
public interface LiveTranslator {

    /** 띄어쓰기와 잘못 들은 단어를 바로잡은 한국어와 그 번역 */
    record Sentence(String korean, String english) {
    }

    /**
     * 새로 들은 문장들을 번역한다.
     *
     * @param context 바로 앞 문장들 (번역하지 않고 문맥으로만 씀)
     * @return sentences 와 개수·순서가 같은 번역
     */
    List<Sentence> translate(List<String> sentences, List<String> context) throws IOException, InterruptedException;

    /** 강의가 끝난 뒤 한 번: 이미 만든 번역(페이지별)으로 요약·퀴즈를 만든다. 요약에 실패해도 번역은 담아 돌려준다. */
    Translation summarize(List<Item> items, Map<Integer, String> translations) throws InterruptedException;

    /** 저장이 끝나 문서 번호가 정해졌을 때 (사용량 기록을 문서에 잇는다) */
    default void saved(int documentId) {
    }
}
