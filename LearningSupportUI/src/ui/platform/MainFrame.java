package ui.platform;

import ui.ApiClient;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * 학습지원 플랫폼 새 화면의 창. 왼쪽 메뉴 + 가운데 화면(CardLayout).
 *
 * <p>화면마다 클래스가 따로 있다:
 * LoginPage, HomePage, UploadPage, LiveLecturePage, ResultPage, HistoryPage, TermsPage, EvaluationPage.
 * 색·글꼴·버튼 모양은 Theme 에 모았다.
 */
public class MainFrame extends JFrame {

    private final CardLayout cardLayout = new CardLayout();
    private final JPanel contentPanel = new JPanel(cardLayout);
    private final JPanel menuPanel = new JPanel(new GridLayout(7, 1, 5, 10));
    /** 왼쪽: 메뉴 + 로그인한 사용자·로그아웃. 로그인 전에는 숨긴다. */
    private final JPanel sidePanel = new JPanel(new BorderLayout(0, 10));
    private final JLabel userLabel = new JLabel();
    private final JButton logoutButton = new JButton("Logout");
    private final ApiClient api;
    private final LoginPage loginPage;

    private final UploadPage uploadPage;
    private final LiveLecturePage livePage;
    private final ResultPage resultPage;
    private final HistoryPage historyPage;
    private final TermsPage termsPage;
    /** 용어 사전 메뉴. 관리자에게만 보인다 (로그인할 때마다 넣거나 뺀다). */
    private final JButton termsMenuButton = new JButton("Term Dictionary");
    /** 메뉴에서 용어 사전 버튼이 들어갈 자리 (History 다음) */
    private static final int TERMS_MENU_INDEX = 5;

    public MainFrame() {
        setTitle("Learning Support Platform");
        // 원문·번역을 크게 보도록 높이를 늘린다 (화면이 작으면 화면 높이에 맞춤)
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        setSize(Math.min(1100, screen.width), Math.min(900, screen.height));
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout());

        JLabel title = new JLabel("Learning Support Platform");
        title.setFont(new Font("Arial", Font.BOLD, 24));
        title.setBorder(BorderFactory.createEmptyBorder(15, 20, 15, 20));
        add(title, BorderLayout.NORTH);

        sidePanel.setPreferredSize(new Dimension(190, 0));
        addMenuButton("Home", Page.HOME);
        addMenuButton("File Upload", Page.UPLOAD);
        addMenuButton("Live Lecture", Page.LIVE);
        addMenuButton("Analysis Results", Page.RESULT);
        addMenuButton("History", Page.HISTORY);
        termsMenuButton.addActionListener(e -> showPage(Page.TERMS));
        menuPanel.add(termsMenuButton);
        addMenuButton("Evaluation", Page.EVALUATION);
        userLabel.setFont(Theme.font(Font.PLAIN, 12));
        userLabel.setForeground(Theme.MUTED);
        logoutButton.addActionListener(e -> logout());
        JPanel accountPanel = new JPanel(new BorderLayout(0, 5));
        accountPanel.setBorder(BorderFactory.createEmptyBorder(0, 6, 10, 6));
        accountPanel.add(userLabel, BorderLayout.NORTH);
        accountPanel.add(logoutButton, BorderLayout.SOUTH);
        // 메뉴 버튼은 위쪽에 원래 높이로, 계정 칸은 맨 아래에
        JPanel menuHolder = new JPanel(new BorderLayout());
        menuHolder.add(menuPanel, BorderLayout.NORTH);
        menuPanel.setPreferredSize(new Dimension(190, 7 * 55));
        sidePanel.add(menuHolder, BorderLayout.CENTER);
        sidePanel.add(accountPanel, BorderLayout.SOUTH);
        add(sidePanel, BorderLayout.WEST);

        Navigator navigator = this::showPage;
        api = ApiClient.fromSystem();
        // 토큰이 만료되거나 서버가 다시 켜지면 로그인 화면으로
        api.setOnLoginRequired(() -> SwingUtilities.invokeLater(() -> {
            if (!api.isLoggedIn()) {
                backToLogin("Your session has expired. Please sign in again.");
            }
        }));
        resultPage = new ResultPage(new MemoPanel(api, Background.SWING));
        // 업로드 화면은 목록 순서대로 서버에 올리고, 성공한 결과를 같은 순서로 결과 화면에 넘긴다
        uploadPage = new UploadPage(navigator, Uploader.of(api), resultPage::showResults);
        // 실시간 강의: 끝나면 요약 탭이 열린 결과 화면으로
        livePage = new LiveLecturePage(LiveApi.of(api), Microphone.list(), Background.SWING, result -> {
            resultPage.showSummary(result);
            showPage(Page.RESULT);
        });
        // 이력: 서버에 저장된 결과 목록. View 를 누르면 그 결과를 결과 화면에서 본다
        historyPage = new HistoryPage(navigator, HistoryApi.of(api), resultPage::showResults, Background.SWING);
        termsPage = new TermsPage(TermApi.of(api), Background.SWING);

        loginPage = new LoginPage(AuthApi.of(api), Background.SWING, username -> {
            // 관리자면 표시하고 용어 사전 메뉴를 보여 준다. 일반 계정에는 메뉴 자체가 없다
            String signedIn = "Signed in as " + username + (api.isAdmin() ? " (admin)" : "");
            userLabel.setText(signedIn);
            setTermsMenuVisible(api.isAdmin());
            sidePanel.setVisible(true);
            showPage(Page.HOME);

            // 로그인 후 저장된 카테고리 불러오기 (그사이 로그아웃·다른 계정 로그인이면 버린다)
            Background.SWING.run(
                    () -> api.listResults(""),
                    rows -> {
                        if (sidePanel.isVisible() && userLabel.getText().equals(signedIn)) {
                            uploadPage.loadCategories(rows);
                        }
                    },
                    error -> System.err.println("Failed to load categories: " + error.getMessage()));
        });
        addPage(Page.LOGIN, loginPage);
        addPage(Page.HOME, new HomePage());
        addPage(Page.UPLOAD, uploadPage);
        addPage(Page.LIVE, livePage);
        addPage(Page.RESULT, resultPage);
        addPage(Page.HISTORY, historyPage);
        addPage(Page.TERMS, termsPage);
        addPage(Page.EVALUATION, new EvaluationPage());
        add(contentPanel, BorderLayout.CENTER);

        // 로그인 전에는 메뉴를 숨긴다
        sidePanel.setVisible(false);
        showPage(Page.LOGIN);
    }

    /** 로그아웃: 서버에 알리고, 앞사람의 화면 내용을 지운 뒤 로그인 화면으로. 분석 중에는 막는다. */
    private void logout() {
        if (uploadPage.isRunning()) {
            JOptionPane.showMessageDialog(this, "Please wait until the analysis finishes.",
                    "Analysis in progress", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (livePage.isRunning()) {
            JOptionPane.showMessageDialog(this, "Please stop the live lecture first.",
                    "Recording in progress", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        logoutButton.setEnabled(false);
        Background.SWING.run(() -> {
            api.logout();
            return null;
        }, done -> backToLogin(null), error -> backToLogin(null));
    }

    /** 화면에 남은 결과·이력·파일 목록을 지우고 로그인 화면을 보여 준다. */
    private void backToLogin(String message) {
        resultPage.showResults(List.of());
        historyPage.clear();
        uploadPage.clearFiles();
        uploadPage.clearCategories();
        livePage.abandon();
        userLabel.setText("");
        logoutButton.setEnabled(true);
        sidePanel.setVisible(false);
        loginPage.reset(message);
        showPage(Page.LOGIN);
    }

    /**
     * 용어 사전 메뉴를 넣거나 뺀다. GridLayout 은 숨긴 버튼 자리도 비워 두므로
     * setVisible 대신 메뉴에서 빼서, 아래 메뉴가 빈칸 없이 올라오게 한다.
     */
    private void setTermsMenuVisible(boolean visible) {
        boolean shown = termsMenuButton.getParent() == menuPanel;
        if (visible && !shown) {
            menuPanel.add(termsMenuButton, TERMS_MENU_INDEX);
        } else if (!visible && shown) {
            menuPanel.remove(termsMenuButton);
        }
        menuPanel.revalidate();
        menuPanel.repaint();
    }

    private void addMenuButton(String text, Page page) {
        JButton button = new JButton(text);
        button.addActionListener(e -> showPage(page));
        menuPanel.add(button);
    }

    private void addPage(Page page, JPanel panel) {
        contentPanel.add(panel, page.name());
    }

    void showPage(Page page) {
        // 일반 계정은 용어 사전 화면에 들어갈 수 없다 (메뉴가 없지만 한 번 더 막는다)
        if (page == Page.TERMS && !api.isAdmin()) {
            page = Page.HOME;
        }
        cardLayout.show(contentPanel, page.name());
        // 이력·용어 사전은 들어올 때마다 서버에서 새로 읽는다 (다른 화면에서 바뀌었을 수 있음)
        if (page == Page.HISTORY) {
            historyPage.refresh();
        } else if (page == Page.TERMS) {
            termsPage.refresh();
        }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new MainFrame().setVisible(true));
    }
}
