import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.io.*;
import java.util.List;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.Random;

public class Game2048 extends JPanel {

    // ---------- Constants ----------
    static final int SIZE = 4;
    static final int TILE_SIZE = 100;
    static final int MARGIN = 15;
    static final int MAX_UNDO = 20;
    static final long SLIDE_DURATION_NS = 120_000_000L;   // 120 ms
    static final long SETTLE_DURATION_NS = 150_000_000L;  // 150 ms
    static final String BEST_SCORE_FILE =
            System.getProperty("user.home") + File.separator + ".game2048_best_score.txt";

    enum Direction { UP, DOWN, LEFT, RIGHT }
    enum Phase { IDLE, SLIDING, SETTLING }

    // ---------- Tile ----------
    static class Tile {
        int value;
        int row, col;               // authoritative logical position
        int targetRow, targetCol;   // where this tile is headed this move
        int pendingValue;           // value to apply once merge completes
        boolean willMerge = false;  // this tile will double in value after sliding
        boolean justMerged = false; // currently playing the merge "pop" animation
        boolean isNew = false;      // currently playing the spawn "grow" animation
        double animRow, animCol;    // interpolated render position
        double scale = 1.0;         // render scale (for pop / grow effects)

        Tile(int value, int row, int col) {
            this.value = value;
            this.row = row;
            this.col = col;
            this.animRow = row;
            this.animCol = col;
        }

        Tile copy() {
            Tile t = new Tile(value, row, col);
            return t;
        }
    }

    // ---------- Undo snapshot ----------
    static class Snapshot {
        List<Tile> tiles;
        int score;
        boolean gameWon;
        Snapshot(List<Tile> tiles, int score, boolean gameWon) {
            this.tiles = tiles;
            this.score = score;
            this.gameWon = gameWon;
        }
    }

    // ---------- State ----------
    List<Tile> tiles = new ArrayList<>();
    List<Tile> pendingRemove = new ArrayList<>();
    Deque<Snapshot> undoStack = new ArrayDeque<>();
    Random random = new Random();

    int score = 0;
    int bestScore = 0;
    boolean gameOver = false;
    boolean gameWon = false;
    boolean winDismissed = false;

    Phase phase = Phase.IDLE;
    long phaseStartTime;
    Timer animTimer;

    // UI references so the outer app can update them
    JLabel scoreLabel;
    JLabel bestLabel;
    JButton undoButton;

    public Game2048() {
        setPreferredSize(new Dimension(SIZE * TILE_SIZE + MARGIN, SIZE * TILE_SIZE + MARGIN));
        setBackground(new Color(0xBBADA0));
        setFocusable(true);

        bestScore = loadBestScore();

        animTimer = new Timer(16, e -> tick());

        addRandomTile();
        addRandomTile();
    }

    // ---------- Setup / reset ----------

    void resetGame() {
        animTimer.stop();
        tiles.clear();
        pendingRemove.clear();
        undoStack.clear();
        score = 0;
        gameOver = false;
        gameWon = false;
        winDismissed = false;
        phase = Phase.IDLE;
        addRandomTile();
        addRandomTile();
        updateLabels();
        repaint();
    }

    void addRandomTile() {
        Tile[][] grid = buildGrid();
        List<int[]> empty = new ArrayList<>();
        for (int r = 0; r < SIZE; r++)
            for (int c = 0; c < SIZE; c++)
                if (grid[r][c] == null) empty.add(new int[]{r, c});

        if (empty.isEmpty()) return;
        int[] cell = empty.get(random.nextInt(empty.size()));
        int value = random.nextInt(10) < 9 ? 2 : 4;
        Tile t = new Tile(value, cell[0], cell[1]);
        t.isNew = true;
        t.scale = 0.0;
        tiles.add(t);
    }

    Tile[][] buildGrid() {
        Tile[][] grid = new Tile[SIZE][SIZE];
        for (Tile t : tiles) grid[t.row][t.col] = t;
        return grid;
    }

    // ---------- Undo ----------

    void pushUndoSnapshot() {
        List<Tile> copyList = new ArrayList<>();
        for (Tile t : tiles) copyList.add(t.copy());
        undoStack.addFirst(new Snapshot(copyList, score, gameWon));
        while (undoStack.size() > MAX_UNDO) undoStack.removeLast();
        if (undoButton != null) undoButton.setEnabled(true);
    }

    public void undo() {
        if (phase != Phase.IDLE || undoStack.isEmpty()) return;
        Snapshot snap = undoStack.removeFirst();
        tiles = snap.tiles;
        for (Tile t : tiles) { t.animRow = t.row; t.animCol = t.col; t.scale = 1.0; t.justMerged = false; t.isNew = false; }
        score = snap.score;
        gameWon = snap.gameWon;
        gameOver = false;
        winDismissed = true;
        if (undoButton != null) undoButton.setEnabled(!undoStack.isEmpty());
        updateLabels();
        repaint();
    }

    // ---------- Best score persistence ----------

    int loadBestScore() {
        File f = new File(BEST_SCORE_FILE);
        if (!f.exists()) return 0;
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            String line = br.readLine();
            if (line != null) return Integer.parseInt(line.trim());
        } catch (IOException | NumberFormatException ignored) {
        }
        return 0;
    }

    void saveBestScore() {
        try (PrintWriter pw = new PrintWriter(new FileWriter(BEST_SCORE_FILE))) {
            pw.println(bestScore);
        } catch (IOException ignored) {
        }
    }

    // ---------- Movement ----------

    void assignTarget(Tile t, int idx, int lineIndex, Direction dir) {
        switch (dir) {
            case LEFT:  t.targetRow = lineIndex; t.targetCol = idx; break;
            case RIGHT: t.targetRow = lineIndex; t.targetCol = SIZE - 1 - idx; break;
            case UP:    t.targetCol = lineIndex; t.targetRow = idx; break;
            case DOWN:  t.targetCol = lineIndex; t.targetRow = SIZE - 1 - idx; break;
        }
    }

    List<Tile> collectLine(Tile[][] grid, int lineIndex, Direction dir) {
        List<Tile> line = new ArrayList<>();
        switch (dir) {
            case LEFT:
                for (int c = 0; c < SIZE; c++) if (grid[lineIndex][c] != null) line.add(grid[lineIndex][c]);
                break;
            case RIGHT:
                for (int c = SIZE - 1; c >= 0; c--) if (grid[lineIndex][c] != null) line.add(grid[lineIndex][c]);
                break;
            case UP:
                for (int r = 0; r < SIZE; r++) if (grid[r][lineIndex] != null) line.add(grid[r][lineIndex]);
                break;
            case DOWN:
                for (int r = SIZE - 1; r >= 0; r--) if (grid[r][lineIndex] != null) line.add(grid[r][lineIndex]);
                break;
        }
        return line;
    }

    public void move(Direction dir) {
        if (phase != Phase.IDLE || gameOver) return;

        Tile[][] grid = buildGrid();
        List<Tile> toRemove = new ArrayList<>();

        for (int lineIndex = 0; lineIndex < SIZE; lineIndex++) {
            List<Tile> line = collectLine(grid, lineIndex, dir);
            int i = 0, idx = 0;
            while (i < line.size()) {
                Tile cur = line.get(i);
                if (i + 1 < line.size() && line.get(i + 1).value == cur.value) {
                    Tile next = line.get(i + 1);
                    int newVal = cur.value * 2;
                    score += newVal;
                    if (newVal >= 2048 && !gameWon) gameWon = true;
                    cur.pendingValue = newVal;
                    cur.willMerge = true;
                    assignTarget(cur, idx, lineIndex, dir);
                    assignTarget(next, idx, lineIndex, dir);
                    toRemove.add(next);
                    idx++;
                    i += 2;
                } else {
                    assignTarget(cur, idx, lineIndex, dir);
                    idx++;
                    i += 1;
                }
            }
        }

        boolean movedAny = false;
        for (Tile t : tiles) {
            if (t.row != t.targetRow || t.col != t.targetCol) { movedAny = true; break; }
        }
        if (!movedAny) return;

        pushUndoSnapshot();
        if (gameWon) winDismissed = true;

        pendingRemove = toRemove;
        phase = Phase.SLIDING;
        phaseStartTime = System.nanoTime();
        if (!animTimer.isRunning()) animTimer.start();
    }

    // ---------- Animation ----------

    double lerp(double a, double b, double t) { return a + (b - a) * t; }
    double easeOutCubic(double t) { return 1 - Math.pow(1 - t, 3); }

    void tick() {
        long now = System.nanoTime();
        if (phase == Phase.SLIDING) {
            double t = Math.min(1.0, (now - phaseStartTime) / (double) SLIDE_DURATION_NS);
            double eased = easeOutCubic(t);
            for (Tile tl : tiles) {
                tl.animRow = lerp(tl.row, tl.targetRow, eased);
                tl.animCol = lerp(tl.col, tl.targetCol, eased);
            }
            if (t >= 1.0) {
                finalizeSlide();
                phase = Phase.SETTLING;
                phaseStartTime = now;
            }
        } else if (phase == Phase.SETTLING) {
            double t = Math.min(1.0, (now - phaseStartTime) / (double) SETTLE_DURATION_NS);
            for (Tile tl : tiles) {
                if (tl.justMerged) {
                    tl.scale = 1.0 + 0.2 * Math.sin(Math.PI * t);
                } else if (tl.isNew) {
                    tl.scale = easeOutCubic(t);
                } else {
                    tl.scale = 1.0;
                }
            }
            if (t >= 1.0) {
                for (Tile tl : tiles) { tl.scale = 1.0; tl.justMerged = false; tl.isNew = false; }
                phase = Phase.IDLE;
                animTimer.stop();
                checkGameState();
                repaint();
            }
        }
        repaint();
    }

    void finalizeSlide() {
        tiles.removeAll(pendingRemove);
        pendingRemove.clear();
        for (Tile t : tiles) {
            if (t.willMerge) {
                t.value = t.pendingValue;
                t.willMerge = false;
                t.justMerged = true;
            }
            t.row = t.targetRow;
            t.col = t.targetCol;
            t.animRow = t.row;
            t.animCol = t.col;
        }
        addRandomTile();
        if (score > bestScore) {
            bestScore = score;
            saveBestScore();
        }
        updateLabels();
    }

    void updateLabels() {
        if (scoreLabel != null) scoreLabel.setText("Score: " + score);
        if (bestLabel != null) bestLabel.setText("Best: " + bestScore);
    }

    void checkGameState() {
        Tile[][] grid = buildGrid();
        boolean hasEmpty = false;
        for (int r = 0; r < SIZE; r++)
            for (int c = 0; c < SIZE; c++)
                if (grid[r][c] == null) hasEmpty = true;

        if (!hasEmpty && !canMerge(grid)) {
            gameOver = true;
        }
    }

    boolean canMerge(Tile[][] grid) {
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                if (grid[r][c] == null) continue;
                int val = grid[r][c].value;
                if (c + 1 < SIZE && grid[r][c + 1] != null && grid[r][c + 1].value == val) return true;
                if (r + 1 < SIZE && grid[r + 1][c] != null && grid[r + 1][c].value == val) return true;
            }
        }
        return false;
    }

    // ---------- Rendering ----------

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        // Empty cell backgrounds
        for (int r = 0; r < SIZE; r++) {
            for (int c = 0; c < SIZE; c++) {
                int x = MARGIN / 2 + c * TILE_SIZE;
                int y = MARGIN / 2 + r * TILE_SIZE;
                g2.setColor(getTileColor(0));
                g2.fillRoundRect(x, y, TILE_SIZE - MARGIN / 2, TILE_SIZE - MARGIN / 2, 12, 12);
            }
        }

        // Tiles (draw merge survivors last so they sit on top of the tile being merged away)
        List<Tile> drawOrder = new ArrayList<>(tiles);
        drawOrder.sort(Comparator.comparingInt(t -> t.justMerged ? 1 : 0));

        for (Tile t : drawOrder) {
            double px = MARGIN / 2 + t.animCol * TILE_SIZE;
            double py = MARGIN / 2 + t.animRow * TILE_SIZE;
            int w = TILE_SIZE - MARGIN / 2;
            int h = TILE_SIZE - MARGIN / 2;

            double scale = t.scale;
            int sw = (int) Math.round(w * scale);
            int sh = (int) Math.round(h * scale);
            int sx = (int) Math.round(px + (w - sw) / 2.0);
            int sy = (int) Math.round(py + (h - sh) / 2.0);

            g2.setColor(getTileColor(t.value));
            g2.fillRoundRect(sx, sy, sw, sh, 12, 12);

            if (scale > 0.4) {
                g2.setColor(t.value <= 4 ? new Color(0x776E65) : Color.WHITE);
                int fontSize = t.value < 100 ? 36 : t.value < 1000 ? 30 : 24;
                fontSize = (int) Math.round(fontSize * Math.min(1.0, scale));
                g2.setFont(new Font("Arial", Font.BOLD, Math.max(10, fontSize)));
                String text = String.valueOf(t.value);
                FontMetrics fm = g2.getFontMetrics();
                int textX = (int) (px + (w - fm.stringWidth(text)) / 2.0);
                int textY = (int) (py + (h + fm.getAscent()) / 2.0 - 4);
                g2.drawString(text, textX, textY);
            }
        }

        if (gameWon && !winDismissed) {
            drawOverlay(g2, "You reached 2048! Keep going or start a New Game.");
        } else if (gameOver) {
            drawOverlay(g2, "Game Over! Press R or New Game to restart");
        }
    }

    void drawOverlay(Graphics2D g2, String message) {
        g2.setColor(new Color(255, 255, 255, 200));
        g2.fillRect(0, 0, getWidth(), getHeight());
        g2.setColor(new Color(0x776E65));
        g2.setFont(new Font("Arial", Font.BOLD, 18));
        FontMetrics fm = g2.getFontMetrics();
        int maxWidth = getWidth() - 20;
        // simple wrap if too long
        String[] words = message.split(" ");
        StringBuilder line = new StringBuilder();
        List<String> lines = new ArrayList<>();
        for (String word : words) {
            String candidate = line.length() == 0 ? word : line + " " + word;
            if (fm.stringWidth(candidate) > maxWidth) {
                lines.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(candidate);
            }
        }
        lines.add(line.toString());
        int totalHeight = lines.size() * fm.getHeight();
        int startY = (getHeight() - totalHeight) / 2 + fm.getAscent();
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            int textX = (getWidth() - fm.stringWidth(l)) / 2;
            g2.drawString(l, textX, startY + i * fm.getHeight());
        }
    }

    Color getTileColor(int value) {
        switch (value) {
            case 0: return new Color(0xCDC1B4);
            case 2: return new Color(0xEEE4DA);
            case 4: return new Color(0xEDE0C8);
            case 8: return new Color(0xF2B179);
            case 16: return new Color(0xF59563);
            case 32: return new Color(0xF67C5F);
            case 64: return new Color(0xF65E3B);
            case 128: return new Color(0xEDCF72);
            case 256: return new Color(0xEDCC61);
            case 512: return new Color(0xEDC850);
            case 1024: return new Color(0xEDC53F);
            case 2048: return new Color(0xEDC22E);
            default: return new Color(0x3C3A32);
        }
    }

    // ---------- App assembly ----------

    public static void main(String[] args) {
        JFrame frame = new JFrame("2048");
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.setResizable(false);

        Game2048 game = new Game2048();

        // --- Top control bar ---
        JPanel topPanel = new JPanel(new BorderLayout(10, 10));
        topPanel.setBorder(BorderFactory.createEmptyBorder(10, 15, 10, 15));
        topPanel.setBackground(new Color(0xFAF8EF));

        JLabel title = new JLabel("2048");
        title.setFont(new Font("Arial", Font.BOLD, 32));
        title.setForeground(new Color(0x776E65));

        JPanel scorePanel = new JPanel(new GridLayout(1, 2, 10, 0));
        scorePanel.setOpaque(false);
        game.scoreLabel = makeScoreBadge("Score: 0");
        game.bestLabel = makeScoreBadge("Best: " + game.bestScore);
        scorePanel.add(game.scoreLabel);
        scorePanel.add(game.bestLabel);

        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttonPanel.setOpaque(false);
        JButton newGameButton = new JButton("New Game");
        JButton undoButton = new JButton("Undo");
        undoButton.setEnabled(false);
        game.undoButton = undoButton;

        newGameButton.addActionListener((ActionEvent e) -> game.resetGame());
        undoButton.addActionListener((ActionEvent e) -> game.undo());

        buttonPanel.add(undoButton);
        buttonPanel.add(newGameButton);

        JPanel rightSide = new JPanel(new BorderLayout(10, 5));
        rightSide.setOpaque(false);
        rightSide.add(scorePanel, BorderLayout.NORTH);
        rightSide.add(buttonPanel, BorderLayout.SOUTH);

        topPanel.add(title, BorderLayout.WEST);
        topPanel.add(rightSide, BorderLayout.EAST);

        frame.setLayout(new BorderLayout());
        frame.add(topPanel, BorderLayout.NORTH);
        frame.add(game, BorderLayout.CENTER);
        frame.getContentPane().setBackground(new Color(0xFAF8EF));

        // --- Global key bindings (work anywhere in the window, no need to click the board) ---
        JRootPane rootPane = frame.getRootPane();
        InputMap im = rootPane.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW);
        ActionMap am = rootPane.getActionMap();

        bindKey(im, am, "UP", "moveUp", () -> game.move(Direction.UP));
        bindKey(im, am, "DOWN", "moveDown", () -> game.move(Direction.DOWN));
        bindKey(im, am, "LEFT", "moveLeft", () -> game.move(Direction.LEFT));
        bindKey(im, am, "RIGHT", "moveRight", () -> game.move(Direction.RIGHT));
        bindKey(im, am, "R", "restart", () -> { if (game.gameOver) game.resetGame(); });
        bindKey(im, am, "control Z", "undo", game::undo);

        // Keep the score/best/undo-button UI in sync even when moves are triggered by keys
        Timer syncTimer = new Timer(100, e -> undoButton.setEnabled(!game.undoStack.isEmpty()));
        syncTimer.start();

        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);
        game.requestFocusInWindow();
    }

    static JLabel makeScoreBadge(String text) {
        JLabel label = new JLabel(text, SwingConstants.CENTER);
        label.setOpaque(true);
        label.setBackground(new Color(0xBBADA0));
        label.setForeground(Color.WHITE);
        label.setFont(new Font("Arial", Font.BOLD, 16));
        label.setBorder(BorderFactory.createEmptyBorder(8, 16, 8, 16));
        return label;
    }

    interface Action0 { void run(); }

    static void bindKey(InputMap im, ActionMap am, String keyStroke, String name, Action0 action) {
        im.put(KeyStroke.getKeyStroke(keyStroke), name);
        am.put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }
}
