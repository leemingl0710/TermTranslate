package Server.usage;

import com.termtranslator.llm.LlmClient.Usage;

import java.math.BigDecimal;
import java.util.List;

/**
 * LLM 사용량을 남기는 곳 (실제 구현은 DB 의 api_logs, {@link DbApiUsageLogger}).
 * 테스트에서는 가짜로 바꿔 끼운다. 예외를 던져도 {@link UsageSession} 이 잡아서 분석은 계속된다.
 */
public interface ApiUsageLogger {

    /** 요청을 보내기 직전: status = STARTED 인 행을 넣고 log_id 를 돌려준다. */
    long start(Integer userId, String requestType, String requestedModel) throws Exception;

    /**
     * 요청이 끝난 뒤 같은 행을 갱신한다.
     * @param model   응답의 모델 이름 (응답에 없으면 요청한 모델)
     * @param costUsd 예상 비용 (모르면 null)
     */
    void finish(long logId, String status, String model, Usage usage, BigDecimal costUsd) throws Exception;

    /** 분석 결과를 저장한 뒤, 그 분석에서 남긴 행들에 document_id 를 채운다. */
    void attachDocument(List<Long> logIds, int documentId) throws Exception;
}
