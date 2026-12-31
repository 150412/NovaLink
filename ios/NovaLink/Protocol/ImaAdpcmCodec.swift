import Foundation

/// Bit-exact 4:1 stereo IMA-ADPCM decoder matching Windows ImaAdpcmCodec.cs.
/// Block layout: [L_pred: int16 LE][L_idx: u8][pad: u8][R_pred: int16 LE][R_idx: u8][pad: u8][packed nibbles: L(low4) | R(high4)]
public enum ImaAdpcmCodec {
    private static let indexTable: [Int] = [
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8
    ]

    private static let stepTable: [Int] = [
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767
    ]

    public static func decodeStereoBlock(_ block: Data) -> [Int16] {
        guard block.count >= 9 else { return [] }
        let pairs = block.count - 8
        var pcm = [Int16](repeating: 0, count: pairs * 2)
        let s = block.startIndex

        let rawL = UInt16(block[s]) | (UInt16(block[s + 1]) << 8)
        var predL = Int(Int16(bitPattern: rawL))
        var idxL = max(0, min(88, Int(block[s + 2])))

        let rawR = UInt16(block[s + 4]) | (UInt16(block[s + 5]) << 8)
        var predR = Int(Int16(bitPattern: rawR))
        var idxR = max(0, min(88, Int(block[s + 6])))

        pcm[0] = Int16(clamping: predL)
        pcm[1] = Int16(clamping: predR)

        for i in 1..<pairs {
            let b = Int(block[s + 8 + i])
            pcm[i * 2] = decodeSample(b & 0x0F, predictor: &predL, index: &idxL)
            pcm[i * 2 + 1] = decodeSample((b >> 4) & 0x0F, predictor: &predR, index: &idxR)
        }
        return pcm
    }

    @inline(__always)
    private static func decodeSample(_ nibble: Int, predictor: inout Int, index: inout Int) -> Int16 {
        let step = stepTable[index]
        var delta = step >> 3
        if (nibble & 4) != 0 { delta += step }
        if (nibble & 2) != 0 { delta += step >> 1 }
        if (nibble & 1) != 0 { delta += step >> 2 }

        if (nibble & 8) != 0 { predictor -= delta }
        else { predictor += delta }

        if predictor > 32767 { predictor = 32767 }
        else if predictor < -32768 { predictor = -32768 }

        index = max(0, min(88, index + indexTable[nibble & 0x0F]))
        return Int16(predictor)
    }
}
