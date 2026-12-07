package ui.platform;

import ui.ApiClient;

import java.nio.file.Path;

/** 서버에 파일을 올리고 결과를 받는 부분. 테스트에서는 가짜로 바꿔 끼운다. */
interface Uploader {

    boolean isServerUp();

    ApiClient.UploadResult upload(Path file) throws ApiClient.ApiException;

    /** language (en, ja, zh, ru) 로 번역하도록 올린다. 언어를 모르는 구현(테스트용 가짜 등)은 언어를 무시한다. */
    default ApiClient.UploadResult upload(Path file, String language) throws ApiClient.ApiException {
        return upload(file);
    }

    /** 모든 업로드를 language 로 하는 Uploader (BatchUploader 는 언어를 몰라도 된다). */
    default Uploader withLanguage(String language) {
        Uploader base = this;
        return new Uploader() {
            @Override
            public boolean isServerUp() {
                return base.isServerUp();
            }

            @Override
            public ApiClient.UploadResult upload(Path file) throws ApiClient.ApiException {
                return base.upload(file, language);
            }

            @Override
            public ApiClient.AnalysisResult getResult(int resultId) throws ApiClient.ApiException {
                return base.getResult(resultId);
            }
        };
    }

    ApiClient.AnalysisResult getResult(int resultId) throws ApiClient.ApiException;

    /** 실제 서버(ApiClient)를 쓰는 Uploader. */
    static Uploader of(ApiClient api) {
        return new Uploader() {
            @Override
            public boolean isServerUp() {
                return api.isServerUp();
            }

            @Override
            public ApiClient.UploadResult upload(Path file) throws ApiClient.ApiException {
                return api.upload(file);
            }

            @Override
            public ApiClient.UploadResult upload(Path file, String language) throws ApiClient.ApiException {
                return api.upload(file, language);
            }

            @Override
            public ApiClient.AnalysisResult getResult(int resultId) throws ApiClient.ApiException {
                return api.getResult(resultId);
            }
        };
    }
}
