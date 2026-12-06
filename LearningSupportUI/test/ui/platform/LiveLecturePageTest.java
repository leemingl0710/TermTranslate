package ui.platform;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LiveLecturePageTest {

    @Test
    void 제목을_써야_시작할_수_있다() {
        LiveLecturePage page = new LiveLecturePage(null, List.of(), Background.DIRECT, r -> { });
        assertFalse(page.recordButton().isEnabled());
        page.titleField().setText("자료구조 5주차");
        assertTrue(page.recordButton().isEnabled());
        page.titleField().setText("  ");
        assertFalse(page.recordButton().isEnabled());
        assertFalse(page.isRunning());
    }

    @Test
    void 음량은_0과_1_사이이고_완전한_무음만_0이다() {
        assertEquals(0, LiveRecorder.level(new byte[100], 100));
        assertEquals(0.01, LiveRecorder.level(new byte[]{1, 0, 0, 0}, 4));
        assertEquals(1, LiveRecorder.level(new byte[]{0, 127, 0, -127}, 4));
    }
}
