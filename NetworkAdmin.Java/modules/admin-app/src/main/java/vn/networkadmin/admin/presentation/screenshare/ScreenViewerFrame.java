package vn.networkadmin.admin.presentation.screenshare;

import vn.networkadmin.admin.application.remotecontrol.AdminRemoteControlUseCases;
import vn.networkadmin.admin.application.screenshare.AdminScreenShareUseCases;
import vn.networkadmin.admin.presentation.chat.AdminChatPresenter;
import vn.networkadmin.admin.application.chat.AdminChatUseCases;
import vn.networkadmin.protocol.control.ControlInputEvent;
import vn.networkadmin.screenshare.server.domain.ScreenCanvas;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Live Screen Viewer with a separate, explicitly consented remote-control capability. */
public final class ScreenViewerFrame extends JFrame {
    private final String clientId, sessionId;
    private final AdminScreenShareUseCases screenShare;
    private final AdminRemoteControlUseCases remoteControl;
    private final JLabel status = new JLabel("Waiting for Client consent...", SwingConstants.CENTER);
    private final JButton requestControl = new JButton("Request Control");
    private final JButton stopControl = new JButton("Stop Control");
    private final CanvasView canvas = new CanvasView();
    private final AdminChatPresenter chatPresenter;
    private final String clientName;
    private final JTextPane chatTranscript = new JTextPane();
    private final JTextField chatInput = new JTextField();
    private final JLabel chatStatus = new JLabel("Chat with client");
    private final JDialog chatDialog;
    private JButton openChatButton;
    private final Timer refresh;
    private final Timer pointerDispatch;
    private final Timer chatRefresh;
    private final java.util.concurrent.atomic.AtomicReference<Point> pendingPointer = new java.util.concurrent.atomic.AtomicReference<>();
    private Object lastCanvas;
    private String lastControlStatus = "";
    private int renderedMessages;
    private final DateTimeFormatter chatTime = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    public ScreenViewerFrame(String clientName, String clientId, String sessionId,
                             AdminScreenShareUseCases screenShare, AdminRemoteControlUseCases remoteControl,
                             AdminChatPresenter chatPresenter) {
        super("Screen Viewer - " + clientName);
        setIconImage(vn.networkadmin.admin.presentation.components.DashboardIcon.createGlobeImage(32, vn.networkadmin.admin.presentation.theme.AdminTheme.BLUE));
        this.clientId = clientId; this.sessionId = sessionId;
        this.screenShare = screenShare; this.remoteControl = remoteControl;
        this.clientName = clientName; this.chatPresenter = chatPresenter;
        setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        setMinimumSize(new Dimension(1050, 500)); setSize(1450, 800); setLocationRelativeTo(null);
        setExtendedState(getExtendedState() | JFrame.MAXIMIZED_BOTH);
        chatDialog = new JDialog(this, "Chat with " + clientName, Dialog.ModalityType.MODELESS);
        chatDialog.setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        chatDialog.setContentPane(createChatPanel());
        chatDialog.setMinimumSize(new Dimension(320, 360));
        chatDialog.setSize(380, 520);
        chatDialog.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent event) {
                SwingUtilities.invokeLater(ScreenViewerFrame.this::focusCanvasWhenControlIsGranted);
            }
        });
        status.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        JButton stopView = new JButton("Stop Viewing");
        stopView.addActionListener(event -> { remoteControl.stopControl(sessionId); screenShare.stopViewing(sessionId); });
        requestControl.addActionListener(event -> requestControl());
        stopControl.setEnabled(false); stopControl.addActionListener(event -> remoteControl.stopControl(sessionId));
        openChatButton = new JButton("Chat");
        openChatButton.addActionListener(event -> openChatDialog());
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(openChatButton); actions.add(requestControl); actions.add(stopControl); actions.add(stopView);
        JPanel footer = new JPanel(new BorderLayout()); footer.add(status, BorderLayout.CENTER); footer.add(actions, BorderLayout.EAST);
        add(canvas, BorderLayout.CENTER); add(footer, BorderLayout.SOUTH);
        refresh = new Timer(40, event -> refreshState());
        pointerDispatch = new Timer(33, event -> {
            Point point = pendingPointer.getAndSet(null);
            if (point != null) send(ControlInputEvent.Kind.MOVE, point.x, point.y, 0, 0, 0);
        });
        chatRefresh = new Timer(500, event -> refreshChat());
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent event) {
                screenShare.stopViewing(sessionId); remoteControl.stopControl(sessionId);
            }
            @Override public void windowClosed(java.awt.event.WindowEvent event) {
                refresh.stop(); pointerDispatch.stop(); chatRefresh.stop(); chatDialog.dispose();
            }
        });
        installInputListeners(); refresh.start(); pointerDispatch.start(); chatRefresh.start();
    }

    private void openChatDialog() {
        unreadMessages = 0;
        updateChatButton();
        if (!chatDialog.isVisible()) chatDialog.setLocationRelativeTo(this);
        chatDialog.setVisible(true);
        chatDialog.toFront();
        chatInput.requestFocusInWindow();
        refreshChat();
    }

    private JComponent createChatPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        panel.setPreferredSize(new Dimension(320, 100));
        panel.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, new Color(210, 220, 232)),
                BorderFactory.createEmptyBorder(10, 10, 10, 10)));
        JLabel title = new JLabel("Chat with " + clientName);
        title.setFont(title.getFont().deriveFont(Font.BOLD, 15f));
        panel.add(title, BorderLayout.NORTH);
        chatTranscript.setEditable(false);
        chatTranscript.setFont(new Font("Segoe UI", Font.PLAIN, 13));
        panel.add(new JScrollPane(chatTranscript), BorderLayout.CENTER);
        chatInput.addActionListener(event -> sendChat());
        JButton send = new JButton("Send");
        send.addActionListener(event -> sendChat());
        JPanel bottom = new JPanel(new BorderLayout(5, 5));
        bottom.add(chatStatus, BorderLayout.NORTH);
        JPanel row = new JPanel(new BorderLayout(5, 0));
        row.add(chatInput, BorderLayout.CENTER); row.add(send, BorderLayout.EAST);
        bottom.add(row, BorderLayout.SOUTH);
        panel.add(bottom, BorderLayout.SOUTH);
        return panel;
    }

    private void refreshChat() {
        chatPresenter.messages(sessionId).whenComplete((messages, error) -> SwingUtilities.invokeLater(() -> {
            if (error != null) { chatStatus.setText("Chat update failed"); return; }
            List<AdminChatUseCases.ChatMessage> current = messages;
            if (current.size() < renderedMessages) renderedMessages = 0;
            for (int i = renderedMessages; i < current.size(); i++) {
                var message = current.get(i);
                boolean incoming = !message.sender().equalsIgnoreCase("Admin");
                appendChatMessage("[" + chatTime.format(message.sentAt()) + "] " + message.sender() + ": " + message.text() + "\n",
                        incoming);
                if (incoming && !chatDialog.isVisible()) unreadMessages++;
            }
            renderedMessages = current.size();
            updateChatButton();
        }));
    }

    private int unreadMessages;

    private void updateChatButton() {
        if (openChatButton != null)
            openChatButton.setText(unreadMessages == 0 ? "Chat" : "Chat (" + unreadMessages + ")");
    }

    private void sendChat() {
        String text = chatInput.getText();
        if (text == null || text.isBlank()) return;
        chatInput.setEnabled(false); chatStatus.setText("Sending...");
        chatPresenter.send(clientId, sessionId, text).whenComplete((ignored, error) -> SwingUtilities.invokeLater(() -> {
            chatInput.setEnabled(true);
            if (error == null) { chatInput.setText(""); chatStatus.setText("Sent"); refreshChat(); }
            else chatStatus.setText("Send failed: " + rootMessage(error));
            chatInput.requestFocusInWindow();
        }));
    }

    private void appendChatMessage(String text, boolean incoming) {
        javax.swing.text.StyledDocument document = chatTranscript.getStyledDocument();
        javax.swing.text.Style style = chatTranscript.addStyle(incoming ? "incoming" : "outgoing", null);
        javax.swing.text.StyleConstants.setForeground(style, incoming ? new Color(35, 110, 210) : UIManager.getColor("TextArea.foreground"));
        try { document.insertString(document.getLength(), text, style); chatTranscript.setCaretPosition(document.getLength()); }
        catch (javax.swing.text.BadLocationException ignored) { }
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error; while (current.getCause() != null) current = current.getCause();
        return current.getMessage() == null ? current.getClass().getSimpleName() : current.getMessage();
    }

    private void requestControl() {
        if (!screenShare.snapshot(sessionId).status().equals("Viewing")) {
            status.setText("Wait until the Client has accepted screen sharing before requesting control."); return;
        }
        try { remoteControl.requestControl(clientId, sessionId); status.setText("Waiting for Client remote-control consent..."); }
        catch (Exception error) { status.setText("Control request failed: " + error.getMessage()); }
    }

    private void refreshState() {
        var view = screenShare.snapshot(sessionId);
        var control = remoteControl.state(sessionId);
        status.setText(view.status() + (view.detail().isBlank() ? "" : " - " + view.detail())
                + " | Control: " + control.status());
        if (control.status().equals("Granted") && !lastControlStatus.equals("Granted"))
            SwingUtilities.invokeLater(this::focusCanvasWhenControlIsGranted);
        lastControlStatus = control.status();
        requestControl.setEnabled(view.status().equals("Viewing")
                && (control.status().equals("Stopped") || control.status().equals("Rejected")));
        stopControl.setEnabled(control.status().equals("Pending") || control.status().equals("Granted"));
        if (view.canvas() != null && view.canvas() != lastCanvas) {
            lastCanvas = view.canvas(); canvas.setImage(toImage(view.canvas()));
        }
    }

    private void focusCanvasWhenControlIsGranted() {
        if (chatDialog.isVisible() || !remoteControl.state(sessionId).status().equals("Granted")) return;
        toFront();
        requestFocus();
        canvas.requestFocusInWindow();
    }

    private void installInputListeners() {
        Set<Integer> pressedKeys = ConcurrentHashMap.newKeySet();
        Set<Integer> pressedButtons = ConcurrentHashMap.newKeySet();
        canvas.setFocusable(true);
        canvas.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent event) {
                canvas.requestFocusInWindow(); int button = event.getButton(); pressedButtons.add(button);
                send(ControlInputEvent.Kind.BUTTON_DOWN, event.getX(), event.getY(), button, 0, 0);
            }
            @Override public void mouseReleased(MouseEvent event) {
                int button = event.getButton(); pressedButtons.remove(button);
                send(ControlInputEvent.Kind.BUTTON_UP, event.getX(), event.getY(), button, 0, 0);
            }
        });
        canvas.addMouseMotionListener(new MouseMotionAdapter() {
            @Override public void mouseMoved(MouseEvent event) { pendingPointer.set(new Point(event.getX(), event.getY())); }
            @Override public void mouseDragged(MouseEvent event) { pendingPointer.set(new Point(event.getX(), event.getY())); }
        });
        canvas.addMouseWheelListener(event -> send(ControlInputEvent.Kind.WHEEL, event.getX(), event.getY(), 0, 0,
                Math.max(-20, Math.min(20, event.getWheelRotation()))));
        canvas.addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent event) {
                if (pressedKeys.add(event.getKeyCode())) send(ControlInputEvent.Kind.KEY_DOWN, 0, 0, 0, event.getKeyCode(), 0);
            }
            @Override public void keyReleased(KeyEvent event) {
                pressedKeys.remove(event.getKeyCode()); send(ControlInputEvent.Kind.KEY_UP, 0, 0, 0, event.getKeyCode(), 0);
            }
        });
        canvas.addFocusListener(new FocusAdapter() {
            @Override public void focusLost(FocusEvent event) {
                pressedKeys.forEach(key -> send(ControlInputEvent.Kind.KEY_UP, 0, 0, 0, key, 0)); pressedKeys.clear();
                pressedButtons.forEach(button -> send(ControlInputEvent.Kind.BUTTON_UP, 0, 0, button, 0, 0)); pressedButtons.clear();
            }
        });
    }

    private void send(ControlInputEvent.Kind kind, int viewX, int viewY, int button, int keyCode, int wheel) {
        if (!remoteControl.state(sessionId).status().equals("Granted")) return;
        boolean pointerEvent = kind == ControlInputEvent.Kind.MOVE
                || kind == ControlInputEvent.Kind.BUTTON_DOWN
                || kind == ControlInputEvent.Kind.BUTTON_UP
                || kind == ControlInputEvent.Kind.WHEEL;
        Point normalized = pointerEvent ? canvas.normalized(viewX, viewY) : new Point(0, 0);
        if (normalized == null) return;
        try { remoteControl.sendInput(sessionId, new ControlInputEvent(kind,
                normalized.x / 1_000_000d, normalized.y / 1_000_000d, button, keyCode, 0, wheel)); }
        catch (Exception ignored) { }
    }

    private static BufferedImage toImage(ScreenCanvas source) {
        int[] pixels = new int[source.width() * source.height()]; source.pixels().get(pixels);
        BufferedImage image = new BufferedImage(source.width(), source.height(), BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, source.width(), source.height(), pixels, 0, source.width()); return image;
    }

    private static final class CanvasView extends JComponent {
        private volatile BufferedImage image;
        void setImage(BufferedImage image) { this.image = image; repaint(); }
        Point normalized(int x, int y) {
            BufferedImage current = image; if (current == null || getWidth() <= 0 || getHeight() <= 0) return null;
            double scale = Math.min((double) getWidth() / current.getWidth(), (double) getHeight() / current.getHeight());
            int width = Math.max(1, (int) (current.getWidth() * scale)); int height = Math.max(1, (int) (current.getHeight() * scale));
            int offsetX = (getWidth() - width) / 2, offsetY = (getHeight() - height) / 2;
            int px = x - offsetX, py = y - offsetY;
            if (px < 0 || py < 0 || px >= width || py >= height) return null;
            return new Point((int) Math.round((double) px / Math.max(1, width - 1) * 1_000_000),
                    (int) Math.round((double) py / Math.max(1, height - 1) * 1_000_000));
        }
        @Override protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics); BufferedImage current = image;
            if (current == null) {
                graphics.setColor(new Color(20, 30, 40)); graphics.fillRect(0, 0, getWidth(), getHeight());
                graphics.setColor(Color.LIGHT_GRAY); graphics.drawString("Waiting for screen frames...", 24, 32); return;
            }
            double scale = Math.min((double) getWidth() / current.getWidth(), (double) getHeight() / current.getHeight());
            int width = (int) (current.getWidth() * scale), height = (int) (current.getHeight() * scale);
            Graphics2D g2 = (Graphics2D) graphics.create();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2.drawImage(current, (getWidth() - width) / 2, (getHeight() - height) / 2, width, height, null);
            g2.dispose();
        }
    }
}
