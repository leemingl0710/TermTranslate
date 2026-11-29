package ui.platform;

import ui.ApiClient.ApiException;

import javax.swing.*;
import java.awt.*;
import java.util.function.Consumer;

/**
 * 로그인 화면. 같은 카드 안에서 로그인 ↔ 회원가입을 바꾼다.
 * 서버에 확인하는 동안 버튼을 막고, 오류는 팝업 대신 카드 안에 빨간 글씨로 보여 준다.
 * 가입이 끝나면 바로 로그인된다.
 */
class LoginPage extends JPanel {

    /** 서버 규칙과 같음 (DefaultAuthService) */
    static final int MIN_PASSWORD = 8;

    static final String LOGIN_TITLE = "Welcome Back";
    static final String SIGNUP_TITLE = "Create Account";

    private final AuthApi auth;
    private final Background background;
    private final Consumer<String> onLoggedIn;

    private final JLabel heading = new JLabel(LOGIN_TITLE);
    private final JLabel subtitle = new JLabel();
    private final JTextField idField = new JTextField();
    private final JLabel passwordLabel = new JLabel("Password");
    private final JPasswordField passwordField = new JPasswordField();
    private final JLabel confirmLabel = new JLabel("Confirm Password");
    private final JPasswordField confirmField = new JPasswordField();
    private final JButton submitButton = Theme.button("Login", 14, null);
    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel switchLabel = new JLabel();
    private final JButton switchButton = new JButton();

    private boolean signupMode;
    private boolean busy;

    /**
     * @param onLoggedIn 로그인(또는 가입)에 성공했을 때 할 일. 서버에 저장된 아이디를 받는다 (화면 스레드에서 불림).
     */
    LoginPage(AuthApi auth, Background background, Consumer<String> onLoggedIn) {
        super(new GridBagLayout());
        this.auth = auth;
        this.background = background;
        this.onLoggedIn = onLoggedIn;
        setBackground(Theme.BACKGROUND);

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(Theme.CARD);
        card.setPreferredSize(new Dimension(380, 470));
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Theme.BORDER),
                BorderFactory.createEmptyBorder(30, 30, 30, 30)));

        heading.setFont(Theme.font(Font.BOLD, 26));
        heading.setForeground(Theme.TITLE);
        subtitle.setFont(Theme.font(Font.PLAIN, 14));
        statusLabel.setFont(Theme.koreanFont(13));
        statusLabel.setForeground(Theme.DANGER);
        switchLabel.setFont(Theme.font(Font.PLAIN, 13));
        switchLabel.setForeground(Theme.MUTED);
        switchButton.setBorderPainted(false);
        switchButton.setContentAreaFilled(false);
        switchButton.setForeground(Theme.PRIMARY);
        switchButton.setFont(Theme.font(Font.BOLD, 13));
        switchButton.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        submitButton.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));

        for (JTextField f : new JTextField[]{idField, passwordField, confirmField}) {
            f.setMaximumSize(new Dimension(Integer.MAX_VALUE, 35));
            f.addActionListener(e -> submit());     // Enter 키로도 보냄
        }

        JPanel switchRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        switchRow.setBackground(Theme.CARD);
        switchRow.add(switchLabel);
        switchRow.add(switchButton);

        JLabel idLabel = new JLabel("User ID");
        Component[] rows = {heading, gap(8), subtitle, gap(25), idLabel, gap(5), idField, gap(15),
                passwordLabel, gap(5), passwordField, gap(15), confirmLabel, gap(5), confirmField, gap(25),
                submitButton, gap(10), statusLabel, gap(10), switchRow};
        for (Component c : rows) {
            if (c instanceof JComponent j) {
                j.setAlignmentX(Component.LEFT_ALIGNMENT);
            }
            card.add(c);
        }

        submitButton.addActionListener(e -> submit());
        switchButton.addActionListener(e -> setSignupMode(!signupMode));
        setSignupMode(false);
        add(card);
    }

    private static Component gap(int height) {
        return Box.createVerticalStrut(height);
    }

    private void setSignupMode(boolean signup) {
        signupMode = signup;
        heading.setText(signup ? SIGNUP_TITLE : LOGIN_TITLE);
        subtitle.setText(signup ? "Join the learning platform." : "Sign in to your learning platform.");
        passwordLabel.setText(signup ? "Password (" + MIN_PASSWORD + "+ characters)" : "Password");
        confirmLabel.setVisible(signup);
        confirmField.setVisible(signup);
        submitButton.setText(signup ? "Create Account" : "Login");
        switchLabel.setText(signup ? "Already have an account? " : "No account? ");
        switchButton.setText(signup ? "Login" : "Create one");
        passwordField.setText("");
        confirmField.setText("");
        showStatus(" ", false);
        revalidate();
        repaint();
    }

    private void submit() {
        if (busy) {
            return;
        }
        String id = idField.getText().strip();
        String password = new String(passwordField.getPassword());
        if (id.isEmpty() || password.isEmpty()) {
            showStatus("Please enter your User ID and Password.", true);
            return;
        }
        if (signupMode) {
            if (password.length() < MIN_PASSWORD) {
                showStatus("Password must be at least " + MIN_PASSWORD + " characters.", true);
                return;
            }
            if (!password.equals(new String(confirmField.getPassword()))) {
                showStatus("Passwords do not match.", true);
                return;
            }
        }
        boolean signup = signupMode;
        setBusy(true);
        showStatus(signup ? "Creating your account..." : "Signing in...", false);
        background.run(() -> signup ? auth.signup(id, password) : auth.login(id, password),
                username -> {
                    setBusy(false);
                    reset();
                    onLoggedIn.accept(username);
                },
                error -> {
                    setBusy(false);
                    passwordField.setText("");
                    confirmField.setText("");
                    showStatus(message(error), true);
                });
    }

    private static String message(Exception e) {
        if (e instanceof ApiException api && api.getMessage() != null && !api.getMessage().isBlank()) {
            return api.getMessage();
        }
        return "Could not sign in: " + e.getMessage();
    }

    private void setBusy(boolean value) {
        busy = value;
        submitButton.setEnabled(!value);
        switchButton.setEnabled(!value);
        setCursor(value ? Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR) : Cursor.getDefaultCursor());
    }

    private void showStatus(String text, boolean error) {
        statusLabel.setForeground(error ? Theme.DANGER : Theme.MUTED);
        statusLabel.setText(text);
    }

    /** 로그인 화면으로 돌아올 때: 칸을 비우고 로그인 모드로. message 가 있으면 안내로 보여 준다. */
    void reset(String message) {
        idField.setText("");
        setSignupMode(false);
        if (message != null) {
            showStatus(message, true);
        }
    }

    private void reset() {
        reset(null);
    }

    // ---------------- 테스트용 ----------------

    void fill(String id, String password, String confirm) {
        idField.setText(id);
        passwordField.setText(password);
        confirmField.setText(confirm);
    }

    void clickSubmit() {
        submitButton.doClick();
    }

    void clickSwitch() {
        switchButton.doClick();
    }

    boolean signupMode() {
        return signupMode;
    }

    String headingText() {
        return heading.getText();
    }

    String statusText() {
        return statusLabel.getText();
    }

    String idText() {
        return idField.getText();
    }

    String passwordText() {
        return new String(passwordField.getPassword());
    }

    boolean confirmVisible() {
        return confirmField.isVisible();
    }
}
