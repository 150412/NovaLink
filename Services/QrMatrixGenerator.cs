using System.Drawing;
using System.Drawing.Imaging;
using System.Text;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace MoonShineLink.Services;

/// <summary>
/// Standard ISO/IEC 18004 Byte-mode QR Code encoder (Versions 1..15, EC Level M).
/// </summary>
public static class QrMatrixGenerator
{
    private readonly record struct VersionSpec(int Version, int DataCodewords, int EcPerBlock, int G1Count, int G1Data, int G2Count, int G2Data, int[] Align);

    private static readonly VersionSpec[] Specs =
    {
        new(1,  16,  10, 1, 16, 0, 0, Array.Empty<int>()),
        new(2,  28,  16, 1, 28, 0, 0, new[] { 6, 18 }),
        new(3,  44,  26, 1, 44, 0, 0, new[] { 6, 22 }),
        new(4,  64,  18, 2, 32, 0, 0, new[] { 6, 26 }),
        new(5,  86,  24, 2, 43, 0, 0, new[] { 6, 30 }),
        new(6,  108, 16, 4, 27, 0, 0, new[] { 6, 34 }),
        new(7,  124, 18, 4, 31, 0, 0, new[] { 6, 22, 38 }),
        new(8,  154, 22, 2, 38, 2, 39, new[] { 6, 24, 42 }),
        new(9,  182, 22, 3, 36, 2, 37, new[] { 6, 26, 46 }),
        new(10, 216, 26, 4, 43, 1, 44, new[] { 6, 28, 50 }),
        new(11, 254, 30, 1, 50, 4, 51, new[] { 6, 30, 54 }),
        new(12, 290, 22, 6, 36, 2, 37, new[] { 6, 32, 58 }),
        new(13, 334, 22, 8, 37, 1, 38, new[] { 6, 34, 62 }),
        new(14, 365, 24, 4, 40, 5, 41, new[] { 6, 26, 46, 66 }),
        new(15, 415, 24, 5, 41, 5, 42, new[] { 6, 26, 48, 70 }),
    };

    public static bool[,] Encode(string text)
    {
        byte[] data = Encoding.UTF8.GetBytes(text);
        VersionSpec? chosen = null;
        foreach (var spec in Specs)
        {
            int countBits = spec.Version <= 9 ? 8 : 16;
            int totalDataBits = 4 + countBits + data.Length * 8;
            if (totalDataBits <= spec.DataCodewords * 8)
            {
                chosen = spec;
                break;
            }
        }
        if (chosen == null)
        {
            throw new ArgumentException($"QR payload too long ({data.Length} bytes, max supported ~412 bytes)");
        }

        var v = chosen.Value;
        byte[] dataCodewords = BuildDataCodewords(data, v);
        byte[] allCodewords = BuildInterleavedCodewords(dataCodewords, v);

        int size = v.Version * 4 + 17;
        bool[,] functionMask = new bool[size, size];
        bool[,] baseModules = new bool[size, size];

        DrawFunctionPatterns(v, size, baseModules, functionMask);
        PlaceDataBits(allCodewords, size, baseModules, functionMask);

        int bestMask = 0;
        int bestPenalty = int.MaxValue;
        bool[,] bestMatrix = baseModules;

        for (int mask = 0; mask < 8; mask++)
        {
            bool[,] candidate = (bool[,])baseModules.Clone();
            ApplyDataMask(candidate, functionMask, size, mask);
            DrawFormatInfo(candidate, size, mask);
            int penalty = EvaluatePenalty(candidate, size);
            if (penalty < bestPenalty)
            {
                bestPenalty = penalty;
                bestMask = mask;
                bestMatrix = candidate;
            }
        }

        return bestMatrix;
    }

    public static BitmapSource RenderWpfBitmap(string text, int pixelsPerModule = 8, int quietModules = 4)
    {
        bool[,] matrix = Encode(text);
        int n = matrix.GetLength(0);
        int imgSize = (n + quietModules * 2) * pixelsPerModule;
        byte[] pixels = new byte[imgSize * imgSize * 4];

        for (int y = 0; y < imgSize; y++)
        {
            int my = y / pixelsPerModule - quietModules;
            for (int x = 0; x < imgSize; x++)
            {
                int mx = x / pixelsPerModule - quietModules;
                bool dark = mx >= 0 && mx < n && my >= 0 && my < n && matrix[my, mx];
                byte c = dark ? (byte)0x0F : (byte)0xFF;
                int off = (y * imgSize + x) * 4;
                pixels[off + 0] = dark ? (byte)0x2A : (byte)0xFF; // B
                pixels[off + 1] = dark ? (byte)0x17 : (byte)0xFF; // G
                pixels[off + 2] = c;                              // R
                pixels[off + 3] = 0xFF;                           // A
            }
        }

        var wb = BitmapSource.Create(imgSize, imgSize, 96, 96, PixelFormats.Bgra32, null, pixels, imgSize * 4);
        wb.Freeze();
        return wb;
    }

    public static void SavePng(string text, string outPath, int pixelsPerModule = 10, int quietModules = 4)
    {
        bool[,] matrix = Encode(text);
        int n = matrix.GetLength(0);
        int imgSize = (n + quietModules * 2) * pixelsPerModule;
        using var bmp = new Bitmap(imgSize, imgSize, System.Drawing.Imaging.PixelFormat.Format32bppArgb);
        using var g = Graphics.FromImage(bmp);
        g.Clear(System.Drawing.Color.White);
        using var brush = new SolidBrush(System.Drawing.Color.Black);
        for (int my = 0; my < n; my++)
        {
            for (int mx = 0; mx < n; mx++)
            {
                if (matrix[my, mx])
                {
                    g.FillRectangle(brush, (mx + quietModules) * pixelsPerModule, (my + quietModules) * pixelsPerModule, pixelsPerModule, pixelsPerModule);
                }
            }
        }
        Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(outPath))!);
        bmp.Save(outPath, ImageFormat.Png);
    }

    private static byte[] BuildDataCodewords(byte[] data, VersionSpec v)
    {
        var bits = new List<int>(v.DataCodewords * 8);
        void AppendBits(int val, int count)
        {
            for (int i = count - 1; i >= 0; i--) bits.Add((val >> i) & 1);
        }

        AppendBits(0b0100, 4); // Byte mode
        AppendBits(data.Length, v.Version <= 9 ? 8 : 16);
        foreach (byte b in data) AppendBits(b, 8);

        int capBits = v.DataCodewords * 8;
        int term = Math.Min(4, capBits - bits.Count);
        AppendBits(0, term);
        while (bits.Count % 8 != 0) bits.Add(0);

        byte[] res = new byte[v.DataCodewords];
        int byteCount = bits.Count / 8;
        for (int i = 0; i < byteCount; i++)
        {
            int val = 0;
            for (int b = 0; b < 8; b++) val = (val << 1) | bits[i * 8 + b];
            res[i] = (byte)val;
        }
        for (int i = byteCount; i < v.DataCodewords; i++)
        {
            res[i] = (i - byteCount) % 2 == 0 ? (byte)0xEC : (byte)0x11;
        }
        return res;
    }

    private static byte[] BuildInterleavedCodewords(byte[] data, VersionSpec v)
    {
        int totalBlocks = v.G1Count + v.G2Count;
        var dataBlocks = new byte[totalBlocks][];
        var ecBlocks = new byte[totalBlocks][];
        byte[] gen = BuildRsGenerator(v.EcPerBlock);

        int offset = 0;
        for (int i = 0; i < totalBlocks; i++)
        {
            int len = i < v.G1Count ? v.G1Data : v.G2Data;
            byte[] block = new byte[len];
            Array.Copy(data, offset, block, 0, len);
            offset += len;
            dataBlocks[i] = block;
            ecBlocks[i] = ComputeRsRemainder(block, gen);
        }

        var output = new List<byte>(data.Length + totalBlocks * v.EcPerBlock);
        int maxDataLen = Math.Max(v.G1Data, v.G2Data);
        for (int col = 0; col < maxDataLen; col++)
        {
            for (int b = 0; b < totalBlocks; b++)
            {
                if (col < dataBlocks[b].Length) output.Add(dataBlocks[b][col]);
            }
        }
        for (int col = 0; col < v.EcPerBlock; col++)
        {
            for (int b = 0; b < totalBlocks; b++)
            {
                output.Add(ecBlocks[b][col]);
            }
        }
        return output.ToArray();
    }

    private static byte[] BuildRsGenerator(int degree)
    {
        byte[] poly = new byte[degree];
        poly[degree - 1] = 1;
        int root = 1;
        for (int i = 0; i < degree; i++)
        {
            for (int j = 0; j < degree; j++)
            {
                poly[j] = GfMul(poly[j], (byte)root);
                if (j + 1 < degree) poly[j] ^= poly[j + 1];
            }
            root = GfMul((byte)root, 2);
        }
        return poly;
    }

    private static byte[] ComputeRsRemainder(byte[] data, byte[] gen)
    {
        byte[] rem = new byte[gen.Length];
        foreach (byte b in data)
        {
            byte factor = (byte)(b ^ rem[0]);
            Array.Copy(rem, 1, rem, 0, rem.Length - 1);
            rem[^1] = 0;
            for (int i = 0; i < gen.Length; i++)
            {
                rem[i] ^= GfMul(gen[i], factor);
            }
        }
        return rem;
    }

    private static byte GfMul(byte x, byte y)
    {
        int z = 0;
        for (int i = 7; i >= 0; i--)
        {
            z = (z << 1) ^ ((z >> 7) * 0x11D);
            z ^= ((y >> i) & 1) * x;
        }
        return (byte)z;
    }

    private static void SetFunc(bool[,] mods, bool[,] func, int x, int y, bool dark)
    {
        mods[y, x] = dark;
        func[y, x] = true;
    }

    private static void DrawFinder(bool[,] mods, bool[,] func, int size, int cx, int cy)
    {
        for (int dy = -4; dy <= 4; dy++)
        {
            for (int dx = -4; dx <= 4; dx++)
            {
                int x = cx + dx, y = cy + dy;
                if (x < 0 || x >= size || y < 0 || y >= size) continue;
                int dist = Math.Max(Math.Abs(dx), Math.Abs(dy));
                bool dark = dist != 2 && dist != 4;
                SetFunc(mods, func, x, y, dark);
            }
        }
    }

    private static void DrawAlignment(bool[,] mods, bool[,] func, int cx, int cy)
    {
        for (int dy = -2; dy <= 2; dy++)
        {
            for (int dx = -2; dx <= 2; dx++)
            {
                int dist = Math.Max(Math.Abs(dx), Math.Abs(dy));
                SetFunc(mods, func, cx + dx, cy + dy, dist != 1);
            }
        }
    }

    private static void DrawFunctionPatterns(VersionSpec v, int size, bool[,] mods, bool[,] func)
    {
        // Timing patterns
        for (int i = 0; i < size; i++)
        {
            SetFunc(mods, func, 6, i, i % 2 == 0);
            SetFunc(mods, func, i, 6, i % 2 == 0);
        }

        // Finder patterns + separators
        DrawFinder(mods, func, size, 3, 3);
        DrawFinder(mods, func, size, size - 4, 3);
        DrawFinder(mods, func, size, 3, size - 4);

        // Alignment patterns
        int nAlign = v.Align.Length;
        for (int i = 0; i < nAlign; i++)
        {
            for (int j = 0; j < nAlign; j++)
            {
                if ((i == 0 && j == 0) || (i == 0 && j == nAlign - 1) || (i == nAlign - 1 && j == 0))
                    continue;
                DrawAlignment(mods, func, v.Align[i], v.Align[j]);
            }
        }

        // Reserve format info areas
        for (int i = 0; i <= 8; i++)
        {
            if (i != 6) { SetFunc(mods, func, 8, i, false); SetFunc(mods, func, i, 8, false); }
        }
        for (int i = 0; i < 8; i++)
        {
            SetFunc(mods, func, size - 1 - i, 8, false);
            if (i < 7) SetFunc(mods, func, 8, size - 1 - i, false);
        }
        SetFunc(mods, func, 8, size - 8, true); // Dark module

        // Version info for >= 7
        if (v.Version >= 7)
        {
            int rem = v.Version;
            for (int i = 0; i < 12; i++) rem = (rem << 1) ^ ((rem >> 11) * 0x1F25);
            int bits = (v.Version << 12) | rem;
            for (int i = 0; i < 18; i++)
            {
                bool bit = ((bits >> i) & 1) != 0;
                int a = size - 11 + i % 3;
                int b = i / 3;
                SetFunc(mods, func, a, b, bit);
                SetFunc(mods, func, b, a, bit);
            }
        }
    }

    private static void DrawFormatInfo(bool[,] mods, int size, int mask)
    {
        // EC Level M = 0b00
        int data = (0b00 << 3) | mask;
        int rem = data;
        for (int i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >> 9) * 0x537);
        int bits = ((data << 10) | rem) ^ 0x5412;

        for (int i = 0; i <= 5; i++) mods[i, 8] = ((bits >> i) & 1) != 0;
        mods[7, 8] = ((bits >> 6) & 1) != 0;
        mods[8, 8] = ((bits >> 7) & 1) != 0;
        mods[8, 7] = ((bits >> 8) & 1) != 0;
        for (int i = 9; i < 15; i++) mods[8, 14 - i] = ((bits >> i) & 1) != 0;

        for (int i = 0; i < 8; i++) mods[8, size - 1 - i] = ((bits >> i) & 1) != 0;
        for (int i = 8; i < 15; i++) mods[size - 15 + i, 8] = ((bits >> i) & 1) != 0;
        mods[size - 8, 8] = true;
    }

    private static void PlaceDataBits(byte[] allCodewords, int size, bool[,] mods, bool[,] func)
    {
        int bitIdx = 0;
        int totalBits = allCodewords.Length * 8;
        for (int right = size - 1; right >= 1; right -= 2)
        {
            if (right == 6) right = 5;
            for (int vert = 0; vert < size; vert++)
            {
                for (int j = 0; j < 2; j++)
                {
                    int x = right - j;
                    bool upward = ((right + 1) & 2) == 0;
                    int y = upward ? size - 1 - vert : vert;
                    if (!func[y, x] && bitIdx < totalBits)
                    {
                        bool bit = ((allCodewords[bitIdx >> 3] >> (7 - (bitIdx & 7))) & 1) != 0;
                        mods[y, x] = bit;
                        bitIdx++;
                    }
                }
            }
        }
    }

    private static void ApplyDataMask(bool[,] mods, bool[,] func, int size, int mask)
    {
        for (int y = 0; y < size; y++)
        {
            for (int x = 0; x < size; x++)
            {
                if (func[y, x]) continue;
                bool invert = mask switch
                {
                    0 => (x + y) % 2 == 0,
                    1 => y % 2 == 0,
                    2 => x % 3 == 0,
                    3 => (x + y) % 3 == 0,
                    4 => (x / 3 + y / 2) % 2 == 0,
                    5 => x * y % 2 + x * y % 3 == 0,
                    6 => (x * y % 2 + x * y % 3) % 2 == 0,
                    7 => ((x + y) % 2 + x * y % 3) % 2 == 0,
                    _ => false
                };
                if (invert) mods[y, x] = !mods[y, x];
            }
        }
    }

    private static int EvaluatePenalty(bool[,] mods, int size)
    {
        int penalty = 0;
        // Rule 1: runs >= 5
        for (int y = 0; y < size; y++)
        {
            bool curX = mods[y, 0], curY = mods[0, y];
            int runX = 1, runY = 1;
            for (int x = 1; x < size; x++)
            {
                if (mods[y, x] == curX) { runX++; if (runX == 5) penalty += 3; else if (runX > 5) penalty++; }
                else { curX = mods[y, x]; runX = 1; }

                if (mods[x, y] == curY) { runY++; if (runY == 5) penalty += 3; else if (runY > 5) penalty++; }
                else { curY = mods[x, y]; runY = 1; }
            }
        }
        // Rule 2: 2x2 blocks
        for (int y = 0; y < size - 1; y++)
        {
            for (int x = 0; x < size - 1; x++)
            {
                bool c = mods[y, x];
                if (mods[y, x + 1] == c && mods[y + 1, x] == c && mods[y + 1, x + 1] == c)
                    penalty += 3;
            }
        }
        // Rule 3: finder-like patterns
        for (int y = 0; y < size; y++)
        {
            for (int x = 0; x <= size - 11; x++)
            {
                if (MatchesFinderLikeRow(mods, x, y, true) || MatchesFinderLikeRow(mods, x, y, false))
                    penalty += 40;
            }
        }
        // Rule 4: dark ratio
        int dark = 0;
        for (int y = 0; y < size; y++)
            for (int x = 0; x < size; x++)
                if (mods[y, x]) dark++;
        int k = Math.Abs(dark * 20 - size * size * 10) / (size * size);
        penalty += k * 10;

        // Rule 5 (ZXing camera reliability guard): heavily penalize any accidental 2D 1:1:3:1:1
        // fake finder-pattern cross inside the data region so phone scanners never lock onto a bogus corner.
        for (int cy = 4; cy < size - 4; cy++)
        {
            for (int cx = 4; cx < size - 4; cx++)
            {
                bool inRealFinder = (cx < 9 && cy < 9) || (cx >= size - 9 && cy < 9) || (cx < 9 && cy >= size - 9);
                if (inRealFinder) continue;
                if (IsCross11311(mods, cx, cy))
                    penalty += 2500;
            }
        }
        return penalty;
    }

    private static bool IsCross11311(bool[,] m, int cx, int cy)
    {
        bool h = m[cy, cx - 3] && !m[cy, cx - 2] && m[cy, cx - 1] && m[cy, cx] && m[cy, cx + 1] && !m[cy, cx + 2] && m[cy, cx + 3];
        if (!h) return false;
        bool v = m[cy - 3, cx] && !m[cy - 2, cx] && m[cy - 1, cx] && m[cy + 1, cx] && !m[cy + 2, cx] && m[cy + 3, cx];
        return v;
    }

    private static bool MatchesFinderLikeRow(bool[,] m, int a, int b, bool horiz)
    {
        bool Get(int i) => horiz ? m[b, a + i] : m[a + i, b];
        bool p1 = !Get(0) && !Get(1) && !Get(2) && !Get(3) && Get(4) && !Get(5) && Get(6) && Get(7) && Get(8) && !Get(9) && Get(10);
        bool p2 = Get(0) && !Get(1) && Get(2) && Get(3) && Get(4) && !Get(5) && Get(6) && !Get(7) && !Get(8) && !Get(9) && !Get(10);
        return p1 || p2;
    }
}
