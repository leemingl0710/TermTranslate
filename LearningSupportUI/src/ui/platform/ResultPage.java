package ui.platform;

import ui.ApiClient;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * 분석 결과 화면: 페이지별 원문 ↔ 번역 비교, 아래 탭(설명·요약·용어·퀴즈·체크리스트).
 * 서버 결과는 {@link #showResults(List)} (여러 파일) 또는 {@link #showResult(ApiClient.AnalysisResult)} 로 넣는다.
 * 글 해석은 {@link PagedResult}, 퀴즈·체크리스트 글은 {@link ExamContent} 가 맡는다.
 */
class ResultPage extends JPanel {

    static final String EMPTY_SUBTITLE = "Review your lecture materials and prepare for exams.";
    static final String EMPTY_TEXT = "No analysis yet. Upload a lecture file to see the results here.";

    private final JLabel subtitleLabel = new JLabel(EMPTY_SUBTITLE);
    private final JComboBox<String> fileSelector = new JComboBox<>();
    private final JPanel fileRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
    private final JButton previousButton = new JButton("Previous");
    private final JButton nextButton = new JButton("Next");
    private final JLabel pageLabel = new JLabel();
    private final JTextArea originalText = Theme.readOnlyText(EMPTY_TEXT);
    private final JTextArea translatedText = Theme.readOnlyText(EMPTY_TEXT);
    /** 번역 칸 제목. 번역된 글자를 보고 언어 이름을 붙인다 (예전 결과도 그대로 맞게 나온다). */
    private final JLabel translationTitle = new JLabel(translationTitle("en"));
    private final JTextArea explanationArea = Theme.readOnlyText(EMPTY_TEXT);
    private final JTextArea summaryArea = Theme.readOnlyText(EMPTY_TEXT);
    private final JTextArea termsArea = Theme.readOnlyText(EMPTY_TEXT);
    private final JTabbedPane learningTabs = new JTabbedPane();
    private final QuizPanel quizPanel = new QuizPanel();
    private final ChecklistPanel checklistPanel = new ChecklistPanel();
    private final MemoPanel memoPanel;

    /** 파일 선택 순서 그대로의 결과 목록. */
    private final List<ApiClient.AnalysisResult> results = new ArrayList<>();
    private PagedResult current = PagedResult.of(null);
    private int currentPage = 0;
    private int selectedFile;
    /** 콤보 상자를 코드로 채우는 동안 선택 이벤트를 무시한다. */
    private boolean fillingSelector = false;

    ResultPage() {
        this(null);
    }

    ResultPage(MemoPanel memoPanel) {
        super(new BorderLayout(15, 15));
        this.memoPanel = memoPanel;
        setBackground(Theme.BACKGROUND);
        setBorder(BorderFactory.createEmptyBorder(20, 25, 20, 25));

        add(createHeader(), BorderLayout.NORTH);

        JPanel centerPanel = new JPanel(new BorderLayout(10, 10));
        centerPanel.setBackground(Theme.BACKGROUND);
        centerPanel.add(createNavigation(), BorderLayout.NORTH);
        // 원문·번역(위)과 학습 탭(아래) 사이 경계를 끌어서 높이를 바꿀 수 있다. 창이 커지면 위쪽이 더 커진다.
        JSplitPane vertical = new JSplitPane(JSplitPane.VERTICAL_SPLIT, createComparison(), createLearningTabs());
        vertical.setResizeWeight(0.7);
        vertical.setContinuousLayout(true);
        vertical.setBorder(null);
        vertical.setBackground(Theme.BACKGROUND);
        centerPanel.add(vertical, BorderLayout.CENTER);
        add(centerPanel, BorderLayout.CENTER);

        JLabel warningLabel = new JLabel(
                "Notice: AI explanations may contain errors. Please check them against the original material.");
        warningLabel.setFont(Theme.font(Font.PLAIN, 12));
        warningLabel.setForeground(Theme.WARNING);
        add(warningLabel, BorderLayout.SOUTH);

        showEmptyState();
    }

    // ---------------- 외부에서 부르는 곳 ----------------

    /** 여러 파일 결과. 목록 순서(사용자가 고른 순서) 그대로 파일 선택 상자에 넣고 첫 파일을 보여 준다. */
    void showResults(List<ApiClient.AnalysisResult> list) {
        if (!SwingUtilities.isEventDispatchThread()) {
            List<ApiClient.AnalysisResult> copy = list == null ? List.of() : new ArrayList<>(list);
            SwingUtilities.invokeLater(() -> showResults(copy));
            return;
        }
        results.clear();
        if (list != null) {
            for (ApiClient.AnalysisResult r : list) {
                if (r != null) {
                    results.add(r);
                }
            }
        }
        fillingSelector = true;
        try {
            fileSelector.removeAllItems();
            for (int i = 0; i < results.size(); i++) {
                fileSelector.addItem((i + 1) + ". " + displayName(results.get(i)));
            }
        } finally {
            fillingSelector = false;
        }
        if (results.isEmpty()) {
            showEmptyState();
            return;
        }
        fileRow.setVisible(true);
        selectedFile = 0;
        display(results.get(0));
    }

    /** 결과 하나. 파일 선택 상자에는 이 파일 하나만 남는다. */
    void showResult(ApiClient.AnalysisResult result) {
        showResults(result == null ? List.of() : List.of(result));
    }

    /** 결과 하나를 요약 탭이 열린 채로 보여 준다 (실시간 강의가 끝났을 때). */
    void showSummary(ApiClient.AnalysisResult result) {
        showResult(result);
        learningTabs.setSelectedIndex(learningTabs.indexOfTab("Chapter Summary"));
    }

    // ---------------- 화면 구성 ----------------

    private JPanel createHeader() {
        JLabel heading = new JLabel("Analysis Results");
        heading.setFont(Theme.font(Font.BOLD, 25));
        heading.setForeground(Theme.TITLE);

        // 파일 이름이 한글일 수 있다
        subtitleLabel.setFont(Theme.koreanFont(13));
        subtitleLabel.setForeground(Theme.MUTED);

        JPanel panel = new JPanel(new GridLayout(2, 1, 5, 5));
        panel.setBackground(Theme.BACKGROUND);
        panel.add(heading);
        panel.add(subtitleLabel);
        return panel;
    }

    /** 파일 선택 + 이전 / Page n / 전체 / 다음. */
    private JPanel createNavigation() {
        JLabel fileLabel = new JLabel("File:");
        fileLabel.setFont(Theme.font(Font.BOLD, 13));
        fileSelector.setFont(Theme.koreanFont(13));
        fileSelector.addActionListener(e -> {
            int index = fileSelector.getSelectedIndex();
            if (!fillingSelector && index >= 0 && index < results.size() && index != selectedFile) {
                if (memoPanel != null && !memoPanel.canSwitchFile()) {
                    fileSelector.setSelectedIndex(selectedFile);
                    return;
                }
                selectedFile = index;
                display(results.get(index));
            }
        });
        fileRow.setBackground(Theme.BACKGROUND);
        fileRow.add(fileLabel);
        fileRow.add(fileSelector);

        pageLabel.setFont(Theme.font(Font.BOLD, 14));
        previousButton.addActionListener(e -> showPage(currentPage - 1));
        nextButton.addActionListener(e -> showPage(currentPage + 1));

        JPanel pagePanel = new JPanel(new FlowLayout(FlowLayout.CENTER));
        pagePanel.setBackground(Theme.BACKGROUND);
        pagePanel.add(previousButton);
        pagePanel.add(pageLabel);
        pagePanel.add(nextButton);

        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBackground(Theme.BACKGROUND);
        panel.add(fileRow, BorderLayout.NORTH);
        panel.add(pagePanel, BorderLayout.CENTER);
        return panel;
    }

    /** 왼쪽 원문, 오른쪽 번역. 원문에도 한글이 섞일 수 있어 둘 다 한글 글꼴. */
    private JSplitPane createComparison() {
        originalText.setFont(Theme.koreanFont(14));
        translatedText.setFont(Theme.koreanFont(14));

        JSplitPane comparisonPanel = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                titledBox(new JLabel("Original Text"), originalText),
                titledBox(translationTitle, translatedText));
        comparisonPanel.setResizeWeight(0.5);
        comparisonPanel.setDividerLocation(0.5);
        comparisonPanel.setPreferredSize(new Dimension(700, 400));   // 원문·번역을 넉넉히
        comparisonPanel.setMinimumSize(new Dimension(300, 150));
        return comparisonPanel;
    }

    private static JPanel titledBox(JLabel label, JTextArea text) {
        // 日本語·中文·Русский 도 보이도록 (Segoe UI 에는 한자·가나가 없다)
        label.setFont(Theme.koreanFont(Font.BOLD, 15));

        JPanel panel = new JPanel(new BorderLayout(5, 5));
        panel.setBackground(Theme.CARD);
        panel.add(label, BorderLayout.NORTH);
        panel.add(new JScrollPane(text), BorderLayout.CENTER);
        return panel;
    }

    private JTabbedPane createLearningTabs() {
        explanationArea.setFont(Theme.koreanFont(13));
        summaryArea.setFont(Theme.koreanFont(13));
        termsArea.setFont(Theme.koreanFont(13));

        learningTabs.addTab("Page Explanation", new JScrollPane(explanationArea));
        learningTabs.addTab("Chapter Summary", new JScrollPane(summaryArea));
        learningTabs.addTab("Key Terms", new JScrollPane(termsArea));
        learningTabs.addTab("Quiz", quizPanel);
        learningTabs.addTab("Checklist", checklistPanel);
        if (memoPanel != null) {
            learningTabs.addTab("Memo", memoPanel);
        }
        learningTabs.setPreferredSize(new Dimension(700, 230));
        learningTabs.setMinimumSize(new Dimension(300, 150));
        return learningTabs;
    }

    // ---------------- 내용 채우기 ----------------

    private void showEmptyState() {
        if (memoPanel != null) {
            memoPanel.showResult(0);
        }
        current = PagedResult.of(null);
        currentPage = 0;
        fileRow.setVisible(false);
        subtitleLabel.setText(EMPTY_SUBTITLE);
        translationTitle.setText(translationTitle("en"));
        originalText.setText(EMPTY_TEXT);
        translatedText.setText(EMPTY_TEXT);
        explanationArea.setText(EMPTY_TEXT);
        summaryArea.setText(EMPTY_TEXT);
        termsArea.setText(EMPTY_TEXT);
        scrollToTop(summaryArea, termsArea);
        quizPanel.show(ExamContent.EMPTY);
        checklistPanel.show(List.of());
        updatePager();
    }

    /** 결과 하나를 화면에 펼친다 (1페이지부터). */
    private void display(ApiClient.AnalysisResult result) {
        if (memoPanel != null) {
            memoPanel.showResult(result.resultId());
        }
        current = PagedResult.of(result);
        subtitleLabel.setText(displayName(result) + "  ·  " + current.pageCount() + " pages");
        StringBuilder translations = new StringBuilder();
        for (PagedResult.PageView view : current.pages()) {
            if (view.translation() != null) {
                translations.append(view.translation()).append(' ');
            }
        }
        translationTitle.setText(translationTitle(detectLanguage(translations.toString())));
        summaryArea.setText(chapterSummary(current));
        termsArea.setText(orNotAvailable(current.termsText()));
        // 글을 넣으면 커서가 글 끝으로 가서 탭이 맨 아래부터 보인다 → 맨 위로
        scrollToTop(summaryArea, termsArea);
        ExamContent exam = ExamContent.parse(result == null ? null : result.examQuestions());
        quizPanel.show(exam);
        checklistPanel.show(exam.checklist());
        currentPage = 0;
        if (current.pageCount() == 0) {
            originalText.setText("No text was extracted from this file.");
            translatedText.setText(PagedResult.NOT_AVAILABLE);
            explanationArea.setText(PagedResult.NOT_AVAILABLE);
            updatePager();
            return;
        }
        showPage(0);
    }

    private void showPage(int page) {
        if (page < 0 || page >= current.pageCount()) {
            return;
        }
        currentPage = page;
        PagedResult.PageView view = current.pages().get(page);
        originalText.setText(view.original().isEmpty()
                ? "(No text was extracted from this page.)" : view.original());
        translatedText.setText(orNotAvailable(view.translation()));
        explanationArea.setText(orNotAvailable(view.explanationText()));
        originalText.setCaretPosition(0);
        translatedText.setCaretPosition(0);
        explanationArea.setCaretPosition(0);
        updatePager();
    }

    private void updatePager() {
        int total = current.pageCount();
        if (total == 0) {
            pageLabel.setText("Page 0 / 0");
        } else {
            int number = current.pages().get(currentPage).number();
            String label = "Page " + (currentPage + 1) + " / " + total;
            // 빈 페이지가 빠져 순번과 실제 쪽 번호가 다르면 실제 번호도 보여 준다
            pageLabel.setText(number == currentPage + 1 ? label : label + "  (p." + number + ")");
        }
        previousButton.setEnabled(currentPage > 0);
        nextButton.setEnabled(currentPage < total - 1);
    }

    /** 단원 요약 + 핵심 개념·개념 설명 (페이지 연결은 페이지별 탭에 있으므로 뺀다). */
    private static String chapterSummary(PagedResult r) {
        String unit = r.unitSummary();
        String concepts = r.conceptText();
        if (unit == null && concepts == null) {
            return PagedResult.NOT_AVAILABLE;
        }
        if (concepts == null) {
            return unit;
        }
        return (unit == null ? PagedResult.NOT_AVAILABLE : unit) + "\n\n" + concepts;
    }

    /** 번역 칸 제목. code 는 en, ja, zh, ru. */
    static String translationTitle(String code) {
        return switch (code) {
            case "ja" -> "Japanese Translation · 日本語";
            case "zh" -> "Chinese Translation · 中文";
            case "ru" -> "Russian Translation · Русский";
            default -> "English Translation";
        };
    }

    /**
     * 번역 글이 어느 언어인지 글자 종류로 고른다: 가나가 있으면 일본어, 키릴 문자가 많으면 러시아어,
     * 한자가 많으면 중국어, 아니면 영어. 다른 언어 번역에도 괄호 속 영어 용어와 남은 한글이 섞이므로
     * 글자 수로 비교한다 (한글은 세지 않는다).
     */
    static String detectLanguage(String text) {
        if (text == null || text.isBlank()) {
            return "en";
        }
        int kana = 0, han = 0, cyrillic = 0, latin = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            switch (script) {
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
        // 한자 한 글자는 영어 몇 글자 몫이라 한자는 4배로 친다
        if (cyrillic >= 5 && cyrillic * 2 >= latin && cyrillic >= han) {
            return "ru";
        }
        if (han >= 5 && han * 4 >= latin) {
            return "zh";
        }
        return "en";
    }

    private static void scrollToTop(JTextArea... areas) {
        for (JTextArea a : areas) {
            a.setCaretPosition(0);
        }
    }

    private static String orNotAvailable(String s) {
        return s == null || s.isBlank() ? PagedResult.NOT_AVAILABLE : s;
    }

    private static String displayName(ApiClient.AnalysisResult r) {
        return r == null || r.fileName() == null || r.fileName().isBlank()
                ? "(untitled)" : r.fileName();
    }

    // ---------------- 테스트용 ----------------

    String pageLabelText() {
        return pageLabel.getText();
    }

    String subtitleText() {
        return subtitleLabel.getText();
    }

    String originalTextValue() {
        return originalText.getText();
    }

    String translationTitleText() {
        return translationTitle.getText();
    }

    String translationTextValue() {
        return translatedText.getText();
    }

    String explanationTextValue() {
        return explanationArea.getText();
    }

    String summaryTextValue() {
        return summaryArea.getText();
    }

    String termsTextValue() {
        return termsArea.getText();
    }

    int summaryCaret() {
        return summaryArea.getCaretPosition();
    }

    int termsCaret() {
        return termsArea.getCaretPosition();
    }

    QuizPanel quizPanel() {
        return quizPanel;
    }

    ChecklistPanel checklistPanel() {
        return checklistPanel;
    }

    JComboBox<String> fileSelector() {
        return fileSelector;
    }

    void clickNext() {
        nextButton.doClick();
    }

    void clickPrevious() {
        previousButton.doClick();
    }
}
