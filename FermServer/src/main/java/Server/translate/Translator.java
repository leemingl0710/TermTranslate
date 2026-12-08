package Server.translate;

import Server.extract.Item;
import com.termtranslator.core.TranslationPipeline;

import java.util.List;

/**
 * 추출된 글자 → 번역·요약·개념·시험 문제·용어 ({@link Server.service.DefaultAnalysisService} 의 3단계).
 * 실제 구현은 {@link LlmTranslator}, 테스트에서는 가짜로 바꿔 끼운다.
 *
 * <p>LLM 을 부르므로 몇 분 걸릴 수 있다. 만들지 못한 부분은 null 로 두고,
 * 가능하면 예외 대신 {@link Translation#empty()} 를 돌려준다.
 */
@FunctionalInterface
public interface Translator {
    Translation translate(String fileName, List<Item> items);

    /**
     * usage: 실제 LLM HTTP 요청마다 사용량을 기록할 곳 (null 이면 기록하지 않음).
     * 기본 구현은 기록하지 않고 위 메서드를 부른다.
     */
    default Translation translate(String fileName, List<Item> items, TranslationPipeline.CallListeners usage) {
        return translate(fileName, items);
    }

    /**
     * language 로 번역한다 (en, ja, zh, ru. null 이면 서버 기본 언어). usage 는 위와 같다.
     * 언어를 고르지 못하는 구현(테스트용 가짜 등)은 언어를 무시하고 기본 번역을 한다.
     */
    default Translation translate(String fileName, List<Item> items, String language,
                                  TranslationPipeline.CallListeners usage) {
        return translate(fileName, items, usage);
    }
}
