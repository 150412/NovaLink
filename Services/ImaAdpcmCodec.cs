namespace MoonShineLink.Services;

/// <summary>
/// Ultra-low-latency 4:1 stereo IMA-ADPCM codec (48kHz stereo PCM -> ~390 kbps).
/// Bit-exact counterpart to Android ImaAdpcmCodec.java; zero native dependencies, &lt;0.05ms encode/decode.
/// Block format: [L_pred: int16 LE][L_idx: byte][pad: byte][R_pred: int16 LE][R_idx: byte][pad: byte][packed nibbles: L_nibble(low4) | R_nibble(high4) per stereo frame]
/// </summary>
public static class ImaAdpcmCodec
{
    private static readonly int[] IndexTable =
    {
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    };

    private static readonly int[] StepTable =
    {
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

    public static byte[] EncodeStereoBlock(short[] interleavedStereoPcm, int samplePairCount, ref int predL, ref int idxL, ref int predR, ref int idxR)
    {
        if (samplePairCount <= 0) return Array.Empty<byte>();
        byte[] outBuf = new byte[8 + samplePairCount];

        // Prime block header with first stereo sample pair so every packet is independently decodable even after packet loss
        predL = interleavedStereoPcm[0];
        predR = interleavedStereoPcm[1];
        idxL = Math.Clamp(idxL, 0, 88);
        idxR = Math.Clamp(idxR, 0, 88);

        outBuf[0] = (byte)(predL & 0xFF);
        outBuf[1] = (byte)((predL >> 8) & 0xFF);
        outBuf[2] = (byte)idxL;
        outBuf[3] = 0;

        outBuf[4] = (byte)(predR & 0xFF);
        outBuf[5] = (byte)((predR >> 8) & 0xFF);
        outBuf[6] = (byte)idxR;
        outBuf[7] = 0;

        // First sample pair stored in header, remaining pairs encoded as 1 byte per stereo pair (low nibble = L, high nibble = R)
        outBuf[8] = 0;
        for (int i = 1; i < samplePairCount; i++)
        {
            int nL = EncodeSample(interleavedStereoPcm[i * 2], ref predL, ref idxL);
            int nR = EncodeSample(interleavedStereoPcm[i * 2 + 1], ref predR, ref idxR);
            outBuf[8 + i] = (byte)((nL & 0x0F) | ((nR & 0x0F) << 4));
        }
        return outBuf;
    }

    public static short[] DecodeStereoBlock(ReadOnlySpan<byte> block)
    {
        if (block.Length < 9) return Array.Empty<short>();
        int pairs = block.Length - 8;
        short[] pcm = new short[pairs * 2];

        int predL = (short)(block[0] | (block[1] << 8));
        int idxL = Math.Clamp((int)block[2], 0, 88);
        int predR = (short)(block[4] | (block[5] << 8));
        int idxR = Math.Clamp((int)block[6], 0, 88);

        pcm[0] = (short)predL;
        pcm[1] = (short)predR;

        for (int i = 1; i < pairs; i++)
        {
            byte b = block[8 + i];
            pcm[i * 2] = DecodeSample(b & 0x0F, ref predL, ref idxL);
            pcm[i * 2 + 1] = DecodeSample((b >> 4) & 0x0F, ref predR, ref idxR);
        }
        return pcm;
    }

    private static int EncodeSample(int sample, ref int predictor, ref int index)
    {
        int step = StepTable[index];
        int diff = sample - predictor;
        int nibble = 0;
        if (diff < 0)
        {
            nibble = 8;
            diff = -diff;
        }
        int delta = step >> 3;
        if (diff >= step) { nibble |= 4; diff -= step; delta += step; }
        step >>= 1;
        if (diff >= step) { nibble |= 2; diff -= step; delta += step; }
        step >>= 1;
        if (diff >= step) { nibble |= 1; delta += step; }

        if ((nibble & 8) != 0) predictor -= delta;
        else predictor += delta;

        if (predictor > 32767) predictor = 32767;
        else if (predictor < -32768) predictor = -32768;

        index = Math.Clamp(index + IndexTable[nibble], 0, 88);
        return nibble;
    }

    private static short DecodeSample(int nibble, ref int predictor, ref int index)
    {
        int step = StepTable[index];
        int delta = step >> 3;
        if ((nibble & 4) != 0) delta += step;
        if ((nibble & 2) != 0) delta += step >> 1;
        if ((nibble & 1) != 0) delta += step >> 2;

        if ((nibble & 8) != 0) predictor -= delta;
        else predictor += delta;

        if (predictor > 32767) predictor = 32767;
        else if (predictor < -32768) predictor = -32768;

        index = Math.Clamp(index + IndexTable[nibble & 0x0F], 0, 88);
        return (short)predictor;
    }
}
