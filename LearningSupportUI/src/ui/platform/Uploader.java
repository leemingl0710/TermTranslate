package ui.platform;

import ui.ApiClient;
import java.nio.file.Path;

interface Uploader {

    boolean isServerUp();

    ApiClient.UploadResult upload(Path file)
            throws ApiClient.ApiException;

    // 카테고리를 포함한 파일 업로드
    default ApiClient.UploadResult upload(Path file, String category)
            throws ApiClient.ApiException {

        if (category == null || category.isBlank()
                || category.equals("Uncategorized")) {
            return upload(file);
        }

        throw new UnsupportedOperationException(
                "Category upload is not supported");
    }

    ApiClient.AnalysisResult getResult(int resultId)
            throws ApiClient.ApiException;

    static Uploader of(ApiClient api) {
        return new Uploader() {

            @Override
            public boolean isServerUp() {
                return api.isServerUp();
            }

            @Override
            public ApiClient.UploadResult upload(Path file)
                    throws ApiClient.ApiException {
                return api.upload(file);
            }

            @Override
            public ApiClient.UploadResult upload(Path file, String category)
                    throws ApiClient.ApiException {
                return api.upload(file, category);
            }

            @Override
            public ApiClient.AnalysisResult getResult(int resultId)
                    throws ApiClient.ApiException {
                return api.getResult(resultId);
            }
        };
    }
}
