package com.kltyton.lumenfx.client.render.geometry;

import org.joml.Vector4f;

/**
 * Sprite-sheet UV rectangle layout and sub-image blending helper.
 */
public final class SpriteSheetAtlas {
    private SpriteSheetAtlas() { }

    public static long wrappedIndex(int frame, int columns, int rows, int fixedRow) {
        int cols = Math.max(1, columns);
        int rowCount = Math.max(1, rows);
        if (fixedRow >= 0) {
            int r = Math.floorMod(fixedRow, rowCount);
            int c = Math.floorMod(frame, cols);
            return (long) r * cols + c;
        }
        int total = cols * rowCount;
        return Math.floorMod(frame, total);
    }

    public static void wrappedFrame(int frame, int columns, int rows, int fixedRow, Vector4f outUv) {
        int cols = Math.max(1, columns);
        int rowCount = Math.max(1, rows);
        int idx = (int) wrappedIndex(frame, cols, rowCount, fixedRow);
        int col = idx % cols;
        int row = idx / cols;
        float invCols = 1.0f / cols;
        float invRows = 1.0f / rowCount;
        outUv.set(col * invCols, row * invRows, (col + 1) * invCols, (row + 1) * invRows);
    }

    public static float sourceSubImages(float subImage, float columns, float rows, boolean blend,
                                        float[] data, int uv0Offset, int uv1Offset) {
        float cols = Float.isFinite(columns) && columns > 0.0f ? columns : 1.0f;
        float rowCount = Float.isFinite(rows) && rows > 0.0f ? rows : 1.0f;
        float invCols = 1.0f / cols;
        float invRows = 1.0f / rowCount;
        float index = Float.isFinite(subImage) ? subImage : 0.0f;
        float frame0 = (float) Math.floor(index);
        float fraction = index - frame0;
        float frame1 = frame0 + 1.0f;

        writeSubCell(frame0, cols, invCols, invRows, data, uv0Offset);
        writeSubCell(frame1, cols, invCols, invRows, data, uv1Offset);
        return blend ? fraction : 0.0f;
    }

    private static void writeSubCell(float frame, float cols, float invCols, float invRows,
                                     float[] data, int offset) {
        float col = frame % cols;
        float row = (float) Math.floor(frame * invCols);
        data[offset] = col * invCols;
        data[offset + 1] = row * invRows;
        data[offset + 2] = (col + 1.0f) * invCols;
        data[offset + 3] = (row + 1.0f) * invRows;
    }
}
