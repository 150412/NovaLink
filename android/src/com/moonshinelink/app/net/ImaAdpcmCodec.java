package com.moonshinelink.app.net;

/**
 * Bit-exact counterpart to C# ImaAdpcmCodec.cs (48kHz stereo IMA-ADPCM, <0.05ms decode latency).
 */
public final class ImaAdpcmCodec {
    private static final int[] INDEX_TABLE = {
            -1, -1, -1, -1, 2, 4, 6, 8,
            -1, -1, -1, -1, 2, 4, 6, 8
    };

    private static final int[] STEP_TABLE = {
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
            19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
            50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
            130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
            337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
            876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
            2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
            5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
            15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    };

    private ImaAdpcmCodec() {}

    public static short[] decodeStereoBlock(byte[] block, int offset, int length) {
        if (block == null || offset < 0 || length < 9 || offset > block.length - length) return new short[0];
        int pairs = length - 8;
        short[] pcm = new short[pairs * 2];

        int predL = (short) ((block[offset] & 0xFF) | ((block[offset + 1] & 0xFF) << 8));
        int idxL = Math.max(0, Math.min(88, block[offset + 2] & 0xFF));
        int predR = (short) ((block[offset + 4] & 0xFF) | ((block[offset + 5] & 0xFF) << 8));
        int idxR = Math.max(0, Math.min(88, block[offset + 6] & 0xFF));

        pcm[0] = (short) predL;
        pcm[1] = (short) predR;

        int[] stateL = { predL, idxL };
        int[] stateR = { predR, idxR };

        for (int i = 1; i < pairs; i++) {
            int b = block[offset + 8 + i] & 0xFF;
            pcm[i * 2] = decodeSample(b & 0x0F, stateL);
            pcm[i * 2 + 1] = decodeSample((b >>> 4) & 0x0F, stateR);
        }
        return pcm;
    }

    private static short decodeSample(int nibble, int[] state) {
        int predictor = state[0];
        int index = state[1];
        int step = STEP_TABLE[index];
        int delta = step >> 3;
        if ((nibble & 4) != 0) delta += step;
        if ((nibble & 2) != 0) delta += step >> 1;
        if ((nibble & 1) != 0) delta += step >> 2;

        if ((nibble & 8) != 0) predictor -= delta;
        else predictor += delta;

        if (predictor > 32767) predictor = 32767;
        else if (predictor < -32768) predictor = -32768;

        index = Math.max(0, Math.min(88, index + INDEX_TABLE[nibble & 0x0F]));
        state[0] = predictor;
        state[1] = index;
        return (short) predictor;
    }
}
