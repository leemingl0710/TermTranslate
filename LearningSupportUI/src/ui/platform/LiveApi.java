package ui.platform;

import ui.ApiClient;
import ui.ApiClient.AnalysisResult;
import ui.ApiClient.ApiException;
import ui.ApiClient.LiveUpdate;

/** 실시간 강의가 쓰는 서버 기능. 테스트에서는 가짜로 바꿔 끼운다. */
interface LiveApi {

    /** @return 강의 번호 */
    String start(String title) throws ApiException;

    /** 소리(비어 있어도 됨)를 보내고 since 뒤에 바뀐 문장을 받는다. */
    LiveUpdate audio(String id, byte[] pcm, long since) throws ApiException;

    /** 요약·저장까지 기다려 결과를 받는다. */
    AnalysisResult stop(String id, String title) throws ApiException;

    static LiveApi of(ApiClient api) {
        return new LiveApi() {
            @Override
            public String start(String title) throws ApiException {
                return api.startLive(title);
            }

            @Override
            public LiveUpdate audio(String id, byte[] pcm, long since) throws ApiException {
                return api.sendLiveAudio(id, pcm, since);
            }

            @Override
            public AnalysisResult stop(String id, String title) throws ApiException {
                return api.getResult(api.stopLive(id, title).resultId());
            }
        };
    }
}
