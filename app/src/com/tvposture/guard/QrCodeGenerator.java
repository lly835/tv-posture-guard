package com.tvposture.guard;

import android.graphics.Bitmap;
import android.graphics.Color;

import java.nio.charset.StandardCharsets;

/**
 * Pure Java ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level M, Versions 1..6).
 * Zero external dependencies, handles URLs up to 106 UTF-8 bytes.
 */
public class QrCodeGenerator {

    // Total codewords, EC codewords per block, number of blocks for Level M (Versions 1..6)
    // Source: ISO/IEC 18004 Table 9 (Level M)
    // V1-M: 26 total, 16 data, 10 ec, 1 block
    // V2-M: 44 total, 28 data, 16 ec, 1 block
    // V3-M: 70 total, 44 data, 26 ec, 1 block
    // V4-M: 100 total, 64 data, 36 ec, 2 blocks (each 32 data + 18 ec)
    // V5-M: 134 total, 86 data, 48 ec, 2 blocks (each 43 data + 24 ec)
    // V6-M: 172 total, 108 data, 64 ec, 4 blocks (each 27 data + 16 ec)
    private static final int[] DATA_CAPACITY_M = {0, 16, 28, 44, 64, 86, 108};
    private static final int[] EC_PER_BLOCK_M  = {0, 10, 16, 26, 18, 24, 16};
    private static final int[] NUM_BLOCKS_M    = {0, 1,  1,  1,  2,  2,  4};
    private static final int[][] ALIGN_POS = {
            {},
            {},
            {6, 18},
            {6, 22},
            {6, 26},
            {6, 30},
            {6, 34}
    };

    private static final int[] GF_EXP = new int[512];
    private static final int[] GF_LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            GF_EXP[i] = x;
            GF_LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) {
            GF_EXP[i] = GF_EXP[i - 255];
        }
    }

    public static Bitmap generateBitmap(String text, int targetSizePx) {
        boolean[][] modules = encodeMatrix(text);
        int n = modules.length;
        int quiet = 4;
        int totalModules = n + quiet * 2;
        int scale = Math.max(2, targetSizePx / totalModules);
        int imgSize = totalModules * scale;

        int[] pixels = new int[imgSize * imgSize];
        for (int i = 0; i < pixels.length; i++) pixels[i] = Color.WHITE;

        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (modules[r][c]) {
                    int y0 = (r + quiet) * scale;
                    int x0 = (c + quiet) * scale;
                    for (int dy = 0; dy < scale; dy++) {
                        int rowOffset = (y0 + dy) * imgSize + x0;
                        for (int dx = 0; dx < scale; dx++) {
                            pixels[rowOffset + dx] = Color.BLACK;
                        }
                    }
                }
            }
        }
        Bitmap bmp = Bitmap.createBitmap(imgSize, imgSize, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, imgSize, 0, 0, imgSize, imgSize);
        return bmp;
    }

    public static boolean[][] encodeMatrix(String text) {
        byte[] dataBytes = text.getBytes(StandardCharsets.UTF_8);
        int version = -1;
        for (int v = 1; v <= 6; v++) {
            // Byte mode overhead: 4 bits mode + 8 bits length = 12 bits -> need (len + 2) <= capacity
            int bitsNeeded = 4 + 8 + dataBytes.length * 8;
            if (bitsNeeded <= DATA_CAPACITY_M[v] * 8) {
                version = v;
                break;
            }
        }
        if (version < 0) {
            throw new IllegalArgumentException("Text too long for QR V1..V6: " + dataBytes.length);
        }

        int dataCap = DATA_CAPACITY_M[version];
        int ecPerBlock = EC_PER_BLOCK_M[version];
        int numBlocks = NUM_BLOCKS_M[version];

        // 1. Build data bit stream
        BitBuf bits = new BitBuf();
        bits.append(0x4, 4); // Byte mode
        bits.append(dataBytes.length, 8);
        for (byte b : dataBytes) {
            bits.append(b & 0xFF, 8);
        }
        int capBits = dataCap * 8;
        int termLen = Math.min(4, capBits - bits.len);
        bits.append(0, termLen);
        while (bits.len % 8 != 0) bits.append(0, 1);

        int padToggle = 0;
        while (bits.len < capBits) {
            bits.append(padToggle == 0 ? 0xEC : 0x11, 8);
            padToggle ^= 1;
        }
        byte[] dataCodewords = bits.toBytes();

        // 2. Split into blocks and compute Reed-Solomon EC codewords
        int blockDataLen = dataCap / numBlocks;
        byte[][] dataBlocks = new byte[numBlocks][blockDataLen];
        byte[][] ecBlocks = new byte[numBlocks][ecPerBlock];
        int[] rsGen = rsGeneratorPoly(ecPerBlock);

        for (int b = 0; b < numBlocks; b++) {
            System.arraycopy(dataCodewords, b * blockDataLen, dataBlocks[b], 0, blockDataLen);
            ecBlocks[b] = rsComputeRemainder(dataBlocks[b], rsGen);
        }

        // 3. Interleave data and EC codewords
        byte[] finalCodewords = new byte[dataCap + ecPerBlock * numBlocks];
        int idx = 0;
        for (int i = 0; i < blockDataLen; i++) {
            for (int b = 0; b < numBlocks; b++) {
                finalCodewords[idx++] = dataBlocks[b][i];
            }
        }
        for (int i = 0; i < ecPerBlock; i++) {
            for (int b = 0; b < numBlocks; b++) {
                finalCodewords[idx++] = ecBlocks[b][i];
            }
        }

        // 4. Construct module matrix
        int size = 17 + version * 4;
        boolean[][] isFunc = new boolean[size][size];
        boolean[][] base = new boolean[size][size];

        drawFunctionPatterns(base, isFunc, version, size);
        placeDataBits(base, isFunc, finalCodewords, size);

        // 5. Try all 8 masks, pick lowest penalty
        int bestMask = 0;
        int bestPenalty = Integer.MAX_VALUE;
        boolean[][] bestMatrix = null;

        for (int mask = 0; mask < 8; mask++) {
            boolean[][] m = copyMatrix(base);
            applyMask(m, isFunc, mask, size);
            drawFormatBits(m, mask, size); // Level M = 00
            int pen = computePenalty(m, size);
            if (pen < bestPenalty) {
                bestPenalty = pen;
                bestMask = mask;
                bestMatrix = m;
            }
        }
        return bestMatrix;
    }

    private static void drawFunctionPatterns(boolean[][] m, boolean[][] f, int version, int size) {
        // Finder patterns + separators
        drawFinder(m, f, 0, 0, size);
        drawFinder(m, f, size - 7, 0, size);
        drawFinder(m, f, 0, size - 7, size);

        // Timing patterns
        for (int i = 8; i < size - 8; i++) {
            boolean dark = (i % 2 == 0);
            setFunc(m, f, 6, i, dark);
            setFunc(m, f, i, 6, dark);
        }

        // Alignment patterns
        int[] pos = ALIGN_POS[version];
        for (int r : pos) {
            for (int c : pos) {
                if ((r == 6 && c == 6) || (r == 6 && c == size - 7) || (r == size - 7 && c == 6)) {
                    continue;
                }
                for (int dr = -2; dr <= 2; dr++) {
                    for (int dc = -2; dc <= 2; dc++) {
                        int d = Math.max(Math.abs(dr), Math.abs(dc));
                        setFunc(m, f, r + dr, c + dc, d != 1);
                    }
                }
            }
        }

        // Reserve format info areas (filled after masking)
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                setFunc(m, f, 8, i, false);
                setFunc(m, f, i, 8, false);
            }
        }
        for (int i = size - 8; i < size; i++) {
            setFunc(m, f, 8, i, false);
            setFunc(m, f, i, 8, false);
        }
        // Dark module
        setFunc(m, f, 4 * version + 9, 8, true);
    }

    private static void drawFinder(boolean[][] m, boolean[][] f, int row, int col, int size) {
        for (int dr = -1; dr <= 7; dr++) {
            for (int dc = -1; dc <= 7; dc++) {
                int r = row + dr;
                int c = col + dc;
                if (r < 0 || r >= size || c < 0 || c >= size) continue;
                boolean dark = (dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6)
                        && (dr == 0 || dr == 6 || dc == 0 || dc == 6
                        || (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4));
                setFunc(m, f, r, c, dark);
            }
        }
    }

    private static void setFunc(boolean[][] m, boolean[][] f, int r, int c, boolean dark) {
        m[r][c] = dark;
        f[r][c] = true;
    }

    private static void placeDataBits(boolean[][] m, boolean[][] f, byte[] data, int size) {
        int bitIdx = 0;
        int totalBits = data.length * 8;
        boolean upward = true;
        for (int right = size - 1; right >= 1; right -= 2) {
            if (right == 6) right = 5;
            for (int step = 0; step < size; step++) {
                int r = upward ? (size - 1 - step) : step;
                for (int dx = 0; dx < 2; dx++) {
                    int c = right - dx;
                    if (!f[r][c]) {
                        boolean bit = false;
                        if (bitIdx < totalBits) {
                            bit = ((data[bitIdx >> 3] >> (7 - (bitIdx & 7))) & 1) != 0;
                        }
                        m[r][c] = bit;
                        bitIdx++;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] f, int mask, int size) {
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                if (f[r][c]) continue;
                boolean invert;
                switch (mask) {
                    case 0: invert = (r + c) % 2 == 0; break;
                    case 1: invert = r % 2 == 0; break;
                    case 2: invert = c % 3 == 0; break;
                    case 3: invert = (r + c) % 3 == 0; break;
                    case 4: invert = ((r / 2) + (c / 3)) % 2 == 0; break;
                    case 5: invert = ((r * c) % 2 + (r * c) % 3) == 0; break;
                    case 6: invert = (((r * c) % 2) + ((r * c) % 3)) % 2 == 0; break;
                    case 7: invert = (((r + c) % 2) + ((r * c) % 3)) % 2 == 0; break;
                    default: invert = false;
                }
                if (invert) m[r][c] = !m[r][c];
            }
        }
    }

    private static void drawFormatBits(boolean[][] m, int mask, int size) {
        // Level M indicator = 00 (2 bits), followed by 3-bit mask
        int data = (0 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) {
            rem = (rem << 1) ^ (((rem >> 9) & 1) * 0x537);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;

        // First copy around top-left finder
        for (int i = 0; i <= 5; i++) m[i][8] = ((bits >> i) & 1) != 0;
        m[7][8] = ((bits >> 6) & 1) != 0;
        m[8][8] = ((bits >> 7) & 1) != 0;
        m[8][7] = ((bits >> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) m[8][14 - i] = ((bits >> i) & 1) != 0;

        // Second copy along top-right & bottom-left
        for (int i = 0; i < 8; i++) m[8][size - 1 - i] = ((bits >> i) & 1) != 0;
        for (int i = 8; i < 15; i++) m[size - 15 + i][8] = ((bits >> i) & 1) != 0;
    }

    private static int computePenalty(boolean[][] m, int size) {
        int penalty = 0;
        // Rule 1: runs of 5+ same color in rows and cols
        for (int r = 0; r < size; r++) {
            int run = 1;
            for (int c = 1; c < size; c++) {
                if (m[r][c] == m[r][c - 1]) {
                    run++;
                    if (run == 5) penalty += 3;
                    else if (run > 5) penalty += 1;
                } else run = 1;
            }
        }
        for (int c = 0; c < size; c++) {
            int run = 1;
            for (int r = 1; r < size; r++) {
                if (m[r][c] == m[r - 1][c]) {
                    run++;
                    if (run == 5) penalty += 3;
                    else if (run > 5) penalty += 1;
                } else run = 1;
            }
        }
        // Rule 2: 2x2 blocks
        for (int r = 0; r < size - 1; r++) {
            for (int c = 0; c < size - 1; c++) {
                boolean v = m[r][c];
                if (v == m[r][c + 1] && v == m[r + 1][c] && v == m[r + 1][c + 1]) {
                    penalty += 3;
                }
            }
        }
        return penalty;
    }

    private static int gfMul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    private static int[] rsGeneratorPoly(int degree) {
        int[] poly = new int[]{1};
        for (int i = 0; i < degree; i++) {
            int[] next = new int[poly.length + 1];
            int factor = GF_EXP[i];
            for (int j = 0; j < poly.length; j++) {
                next[j] ^= poly[j];
                next[j + 1] ^= gfMul(poly[j], factor);
            }
            poly = next;
        }
        return poly;
    }

    private static byte[] rsComputeRemainder(byte[] data, int[] gen) {
        int ecLen = gen.length - 1;
        int[] rem = new int[ecLen];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecLen - 1);
            rem[ecLen - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < ecLen; j++) {
                    rem[j] ^= gfMul(gen[j + 1], factor);
                }
            }
        }
        byte[] out = new byte[ecLen];
        for (int i = 0; i < ecLen; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static boolean[][] copyMatrix(boolean[][] src) {
        boolean[][] dst = new boolean[src.length][src.length];
        for (int i = 0; i < src.length; i++) {
            System.arraycopy(src[i], 0, dst[i], 0, src.length);
        }
        return dst;
    }

    private static class BitBuf {
        byte[] buf = new byte[256];
        int len = 0;

        void append(int val, int numBits) {
            for (int i = numBits - 1; i >= 0; i--) {
                int bit = (val >> i) & 1;
                if (bit != 0) {
                    buf[len >> 3] |= (byte) (1 << (7 - (len & 7)));
                }
                len++;
            }
        }

        byte[] toBytes() {
            int n = (len + 7) / 8;
            byte[] out = new byte[n];
            System.arraycopy(buf, 0, out, 0, n);
            return out;
        }
    }
}
