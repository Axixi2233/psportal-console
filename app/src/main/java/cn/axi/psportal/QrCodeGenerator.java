package cn.axi.psportal;

import android.graphics.Bitmap;
import android.graphics.Color;

import java.nio.charset.StandardCharsets;

/**
 * Zero-dependency ISO/IEC 18004 QR Code generator (Byte mode, EC Level L, Versions 1..6).
 * Sufficient for LAN URLs up to 134 UTF-8 bytes with crisp pixel-exact rendering.
 */
final class QrCodeGenerator {
    // EC Level L single-block / simple capacities (Versions 1..6)
    // Index 0 unused; v = 1..6
    private static final int[] DATA_CODEWORDS = { 0, 19, 34, 55, 80, 108, 136 };
    private static final int[] EC_CODEWORDS   = { 0,  7, 10, 15, 20,  26,  36 };
    private static final int[] ALIGN_POS      = { 0,  0, 18, 22, 26,  30,  34 };

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) {
                x ^= 0x11D;
            }
        }
        for (int i = 255; i < 512; i++) {
            GF_EXP[i] = GF_EXP[i - 255];
        }
    }

    private QrCodeGenerator() {
    }

    static Bitmap createBitmap(String text, int targetSizePx) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        boolean[][] matrix = encode(text);
        if (matrix == null) {
            return null;
        }
        int modules = matrix.length;
        int quiet = 3;
        int total = modules + quiet * 2;
        int scale = Math.max(2, targetSizePx / total);
        int imgSize = total * scale;

        int[] pixels = new int[imgSize * imgSize];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = Color.WHITE;
        }
        int dark = Color.parseColor("#111216");
        for (int r = 0; r < modules; r++) {
            for (int c = 0; c < modules; c++) {
                if (!matrix[r][c]) {
                    continue;
                }
                int startY = (r + quiet) * scale;
                int startX = (c + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    int rowOffset = (startY + dy) * imgSize + startX;
                    for (int dx = 0; dx < scale; dx++) {
                        pixels[rowOffset + dx] = dark;
                    }
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(imgSize, imgSize, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, imgSize, 0, 0, imgSize, imgSize);
        return bmp;
    }

    static boolean[][] encode(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int version = -1;
        for (int v = 1; v <= 6; v++) {
            // 4-bit mode + 8-bit count + payload bytes <= DATA_CODEWORDS[v] * 8
            if (4 + 8 + bytes.length * 8 <= DATA_CODEWORDS[v] * 8) {
                version = v;
                break;
            }
        }
        if (version < 0) {
            return null;
        }

        int dataCap = DATA_CODEWORDS[version];
        int ecLen = EC_CODEWORDS[version];
        byte[] data = buildDataCodewords(bytes, dataCap);

        // Version 1..5 EC-L are single-block; Version 6 EC-L is 2 blocks of (68 data + 18 EC)
        byte[] allCodewords;
        if (version <= 5) {
            byte[] ec = rsCompute(data, ecLen);
            allCodewords = new byte[dataCap + ecLen];
            System.arraycopy(data, 0, allCodewords, 0, dataCap);
            System.arraycopy(ec, 0, allCodewords, dataCap, ecLen);
        } else {
            int halfData = 68;
            int halfEc = 18;
            byte[] d1 = new byte[halfData];
            byte[] d2 = new byte[halfData];
            System.arraycopy(data, 0, d1, 0, halfData);
            System.arraycopy(data, halfData, d2, 0, halfData);
            byte[] e1 = rsCompute(d1, halfEc);
            byte[] e2 = rsCompute(d2, halfEc);
            allCodewords = new byte[dataCap + ecLen];
            int idx = 0;
            for (int i = 0; i < halfData; i++) {
                allCodewords[idx++] = d1[i];
                allCodewords[idx++] = d2[i];
            }
            for (int i = 0; i < halfEc; i++) {
                allCodewords[idx++] = e1[i];
                allCodewords[idx++] = e2[i];
            }
        }

        int size = 17 + version * 4;
        boolean[][] isFunction = new boolean[size][size];
        boolean[][] modules = new boolean[size][size];
        drawFunctionPatterns(version, size, modules, isFunction);
        placeDataBits(size, modules, isFunction, allCodewords);

        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] bestMatrix = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] trial = copyMatrix(modules);
            applyMask(trial, isFunction, mask);
            drawFormatBits(trial, 1, mask); // 1 = EC Level L
            int penalty = computePenalty(trial);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestMask = mask;
                bestMatrix = trial;
            }
        }
        return bestMatrix != null ? bestMatrix : modules;
    }

    private static byte[] buildDataCodewords(byte[] payload, int dataCap) {
        int totalBits = dataCap * 8;
        boolean[] bits = new boolean[totalBits];
        int pos = 0;

        // Mode indicator: Byte (0100)
        pos = appendBits(bits, pos, 0b0100, 4);
        // Character count indicator (8 bits for versions 1..9)
        pos = appendBits(bits, pos, payload.length, 8);
        for (byte b : payload) {
            pos = appendBits(bits, pos, b & 0xFF, 8);
        }
        // Terminator (up to 4 zero bits)
        int term = Math.min(4, totalBits - pos);
        pos += term;
        // Pad to byte boundary
        while ((pos & 7) != 0 && pos < totalBits) {
            pos++;
        }
        // Alternating pad codewords 0xEC, 0x11
        int padIdx = 0;
        while (pos + 8 <= totalBits) {
            pos = appendBits(bits, pos, (padIdx & 1) == 0 ? 0xEC : 0x11, 8);
            padIdx++;
        }

        byte[] out = new byte[dataCap];
        for (int i = 0; i < dataCap; i++) {
            int val = 0;
            for (int b = 0; b < 8; b++) {
                val = (val << 1) | (bits[i * 8 + b] ? 1 : 0);
            }
            out[i] = (byte) val;
        }
        return out;
    }

    private static int appendBits(boolean[] bits, int pos, int value, int count) {
        for (int i = count - 1; i >= 0; i--) {
            bits[pos++] = ((value >>> i) & 1) != 0;
        }
        return pos;
    }

    private static byte[] rsCompute(byte[] data, int degree) {
        int[] gen = new int[degree + 1];
        gen[0] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++) {
            for (int j = i + 1; j >= 1; j--) {
                gen[j] = gen[j - 1] ^ gfMul(gen[j], root);
            }
            gen[0] = gfMul(gen[0], root);
            root = gfMul(root, 2);
        }
        // Note: gen is stored low-to-high, reverse to high-to-low (leading 1 dropped)
        int[] poly = new int[degree];
        for (int i = 0; i < degree; i++) {
            poly[i] = gen[degree - 1 - i];
        }

        int[] rem = new int[degree];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, degree - 1);
            rem[degree - 1] = 0;
            if (factor != 0) {
                for (int i = 0; i < degree; i++) {
                    rem[i] ^= gfMul(poly[i], factor);
                }
            }
        }
        byte[] ec = new byte[degree];
        for (int i = 0; i < degree; i++) {
            ec[i] = (byte) rem[i];
        }
        return ec;
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) {
            return 0;
        }
        return GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    private static void drawFunctionPatterns(int version, int size, boolean[][] m, boolean[][] fn) {
        // Timing patterns
        for (int i = 0; i < size; i++) {
            setFn(m, fn, 6, i, (i & 1) == 0);
            setFn(m, fn, i, 6, (i & 1) == 0);
        }
        // 3 Finder patterns + separators
        drawFinder(m, fn, 3, 3);
        drawFinder(m, fn, 3, size - 4);
        drawFinder(m, fn, size - 4, 3);

        // Alignment pattern (Versions 2..6 have single center at ALIGN_POS[v])
        if (version >= 2) {
            int pos = ALIGN_POS[version];
            for (int dy = -2; dy <= 2; dy++) {
                for (int dx = -2; dx <= 2; dx++) {
                    int dist = Math.max(Math.abs(dx), Math.abs(dy));
                    setFn(m, fn, pos + dy, pos + dx, dist != 1);
                }
            }
        }

        // Reserve format info cells (will be written after masking)
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                setFn(m, fn, 8, i, false);
                setFn(m, fn, i, 8, false);
            }
        }
        for (int i = 0; i < 8; i++) {
            setFn(m, fn, 8, size - 1 - i, false);
            setFn(m, fn, size - 1 - i, 8, false);
        }
        // Dark module
        setFn(m, fn, size - 8, 8, true);
    }

    private static void drawFinder(boolean[][] m, boolean[][] fn, int cr, int cc) {
        int size = m.length;
        for (int dy = -4; dy <= 4; dy++) {
            for (int dx = -4; dx <= 4; dx++) {
                int r = cr + dy;
                int c = cc + dx;
                if (r < 0 || r >= size || c < 0 || c >= size) {
                    continue;
                }
                int dist = Math.max(Math.abs(dx), Math.abs(dy));
                boolean dark = dist != 2 && dist != 4;
                setFn(m, fn, r, c, dark);
            }
        }
    }

    private static void setFn(boolean[][] m, boolean[][] fn, int r, int c, boolean dark) {
        m[r][c] = dark;
        fn[r][c] = true;
    }

    private static void placeDataBits(int size, boolean[][] m, boolean[][] fn, byte[] codewords) {
        int bitIdx = 0;
        int totalBits = codewords.length * 8;
        boolean upward = true;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) {
                right = 5;
            }
            for (int vert = 0; vert < size; vert++) {
                int r = upward ? (size - 1 - vert) : vert;
                for (int j = 0; j < 2; j++) {
                    int c = right - j;
                    if (!fn[r][c]) {
                        boolean dark = false;
                        if (bitIdx < totalBits) {
                            dark = (((codewords[bitIdx >>> 3] & 0xFF) >>> (7 - (bitIdx & 7))) & 1) != 0;
                            bitIdx++;
                        }
                        m[r][c] = dark;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] fn, int mask) {
        int size = m.length;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (fn[r][c]) {
                    continue;
                }
                boolean invert;
                switch (mask) {
                    case 0: invert = (r + c) % 2 == 0; break;
                    case 1: invert = r % 2 == 0; break;
                    case 2: invert = c % 3 == 0; break;
                    case 3: invert = (r + c) % 3 == 0; break;
                    case 4: invert = ((r / 2) + (c / 3)) % 2 == 0; break;
                    case 5: invert = ((r * c) % 2 + (r * c) % 3) == 0; break;
                    case 6: invert = (((r * c) % 2 + (r * c) % 3) % 2) == 0; break;
                    case 7: invert = (((r + c) % 2 + (r * c) % 3) % 2) == 0; break;
                    default: invert = false; break;
                }
                if (invert) {
                    m[r][c] = !m[r][c];
                }
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, int ecBits, int mask) {
        int data = (ecBits << 3) | mask;
        int rem = data << 10;
        for (int i = 14; i >= 10; i--) {
            if (((rem >>> i) & 1) != 0) {
                rem ^= (0x537 << (i - 10));
            }
        }
        int bits = ((data << 10) | rem) ^ 0x5412;
        int size = m.length;

        // First copy around top-left finder
        for (int i = 0; i <= 5; i++) {
            m[8][i] = ((bits >>> (14 - i)) & 1) != 0;
        }
        m[8][7] = ((bits >>> 8) & 1) != 0;
        m[8][8] = ((bits >>> 7) & 1) != 0;
        m[7][8] = ((bits >>> 6) & 1) != 0;
        for (int i = 9; i < 15; i++) {
            m[14 - i][8] = ((bits >>> (14 - i)) & 1) != 0;
        }

        // Second copy along bottom-left and top-right finders
        for (int i = 0; i < 7; i++) {
            m[size - 1 - i][8] = ((bits >>> (14 - i)) & 1) != 0;
        }
        for (int i = 7; i < 15; i++) {
            m[8][size - 15 + i] = ((bits >>> (14 - i)) & 1) != 0;
        }
    }

    private static boolean[][] copyMatrix(boolean[][] src) {
        int n = src.length;
        boolean[][] dst = new boolean[n][n];
        for (int i = 0; i < n; i++) {
            System.arraycopy(src[i], 0, dst[i], 0, n);
        }
        return dst;
    }

    private static int computePenalty(boolean[][] m) {
        int n = m.length;
        int score = 0;
        // Rule 1: adjacent runs of 5+ same-color modules in rows/cols
        for (int r = 0; r < n; r++) {
            int run = 1;
            for (int c = 1; c < n; c++) {
                if (m[r][c] == m[r][c - 1]) {
                    run++;
                } else {
                    if (run >= 5) {
                        score += 3 + (run - 5);
                    }
                    run = 1;
                }
            }
            if (run >= 5) {
                score += 3 + (run - 5);
            }
        }
        for (int c = 0; c < n; c++) {
            int run = 1;
            for (int r = 1; r < n; r++) {
                if (m[r][c] == m[r - 1][c]) {
                    run++;
                } else {
                    if (run >= 5) {
                        score += 3 + (run - 5);
                    }
                    run = 1;
                }
            }
            if (run >= 5) {
                score += 3 + (run - 5);
            }
        }
        // Rule 2: 2x2 blocks of same color
        for (int r = 0; r < n - 1; r++) {
            for (int c = 0; c < n - 1; c++) {
                boolean v = m[r][c];
                if (v == m[r][c + 1] && v == m[r + 1][c] && v == m[r + 1][c + 1]) {
                    score += 3;
                }
            }
        }
        return score;
    }
}
