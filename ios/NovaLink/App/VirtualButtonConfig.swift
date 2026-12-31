import Foundation
import zlib

// MARK: - Android-Parity Virtual Controls Data Model & Cross-Platform NLK1: Share Codes

public enum VirtualControlType {
    public static let key = "KEY"
    public static let mouse = "MOUSE"
    public static let macro = "MACRO"
    public static let combo = "COMBO"
    public static let wasd = "WASD"
    public static let lookPad = "LOOK_PAD"
    public static let joystickL = "JOYSTICK_L"
    public static let joystickR = "JOYSTICK_R"
    public static let gpBtn = "GP_BTN"
    public static let wheelFolder = "WHEEL_FOLDER"
    public static let listFolder = "LIST_FOLDER"
    public static let scrollBar = "SCROLL_BAR"
    public static let funcKey = "FUNC"
    public static let screenTap = "SCREEN_TAP"

    // FUNC actions
    public static let funcHideAll = "FUNC_HIDE_ALL"
    public static let funcMagnifier = "FUNC_MAGNIFIER"
    public static let funcRightClick = "FUNC_RIGHT_CLICK"
    public static let funcKeyboard = "FUNC_KEYBOARD"

    // Trigger modes
    public static let triggerNormal = 0
    public static let triggerToggle = 1
    public static let triggerRapidFire = 2
    public static let triggerOnRelease = 3

    // Macro loop modes
    public static let macroSingle = 0
    public static let macroHoldLoop = 1
    public static let macroToggleLoop = 2
}

public struct Cam3dConfig: Codable, Equatable {
    public var enabled: Bool = false
    public var triggerMode: Int = 0 // 0=FollowMouse, 1=HoldLeft, 2=HoldRight, 3=HoldMiddle
    public var region: Int = 0      // 0=FullScreen, 1=RightHalf
    public var sensX: Float = 1.0
    public var sensY: Float = 1.0
    public var autoHideKeys: Bool = false
    public var disableBgClick: Bool = false

    public init(
        enabled: Bool = false,
        triggerMode: Int = 0,
        region: Int = 0,
        sensX: Float = 1.0,
        sensY: Float = 1.0,
        autoHideKeys: Bool = false,
        disableBgClick: Bool = false
    ) {
        self.enabled = enabled
        self.triggerMode = triggerMode
        self.region = region
        self.sensX = sensX
        self.sensY = sensY
        self.autoHideKeys = autoHideKeys
        self.disableBgClick = disableBgClick
    }
}

public struct MacroStep: Identifiable, Codable, Equatable {
    public var id: String = String(UUID().uuidString.prefix(6))
    public var kind: String // "CLICK" | "DOWN" | "UP" | "WAIT"
    public var token: String
    public var label: String
    public var ms: Int

    enum CodingKeys: String, CodingKey {
        case kind, token, label, ms
    }

    public init(kind: String, token: String = "", label: String = "", ms: Int = 80) {
        self.kind = kind
        self.token = token
        self.label = label.isEmpty ? (kind == "WAIT" ? "停顿" : token) : label
        self.ms = max(10, min(5000, ms))
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.kind = try c.decodeIfPresent(String.self, forKey: .kind) ?? "CLICK"
        self.token = try c.decodeIfPresent(String.self, forKey: .token) ?? ""
        self.label = try c.decodeIfPresent(String.self, forKey: .label) ?? self.token
        self.ms = max(10, min(5000, try c.decodeIfPresent(Int.self, forKey: .ms) ?? 80))
    }
}

public struct FolderSubItem: Identifiable, Codable, Equatable {
    public var id: String
    public var type: String
    public var label: String
    public var action: String
    public var triggerMode: Int
    public var rapidRateHz: Int
    public var macroSteps: [MacroStep]?

    public init(
        id: String = String(UUID().uuidString.prefix(6)),
        type: String = VirtualControlType.key,
        label: String,
        action: String,
        triggerMode: Int = 0,
        rapidRateHz: Int = 8,
        macroSteps: [MacroStep]? = nil
    ) {
        self.id = id
        self.type = type
        self.label = label
        self.action = action
        self.triggerMode = triggerMode
        self.rapidRateHz = rapidRateHz
        self.macroSteps = macroSteps
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try c.decodeIfPresent(String.self, forKey: .id) ?? String(UUID().uuidString.prefix(6))
        self.type = try c.decodeIfPresent(String.self, forKey: .type) ?? VirtualControlType.key
        self.label = try c.decodeIfPresent(String.self, forKey: .label) ?? ""
        self.action = try c.decodeIfPresent(String.self, forKey: .action) ?? ""
        self.triggerMode = try c.decodeIfPresent(Int.self, forKey: .triggerMode) ?? 0
        self.rapidRateHz = try c.decodeIfPresent(Int.self, forKey: .rapidRateHz) ?? 8
        self.macroSteps = try c.decodeIfPresent([MacroStep].self, forKey: .macroSteps)
    }
}

public struct ControlItem: Identifiable, Codable, Equatable {
    public var id: String
    public var type: String
    public var label: String
    public var action: String
    public var xPct: Float
    public var yPct: Float
    public var widthDp: Float
    public var heightDp: Float
    public var scale: Float
    public var opacity: Float
    public var color: Int32
    public var round: Bool
    public var toggleMode: Bool
    public var triggerMode: Int
    public var rapidRateHz: Int
    public var aimOnDrag: Bool
    public var sprintLock: Bool
    public var dynamicStick: Bool
    public var sensitivity: Float
    public var macroLoopMode: Int
    public var macroSteps: [MacroStep]?
    public var subItems: [FolderSubItem]?

    public init(
        id: String = String(UUID().uuidString.prefix(8)),
        type: String,
        label: String,
        action: String,
        xPct: Float,
        yPct: Float,
        widthDp: Float = 54,
        heightDp: Float = 44,
        scale: Float = 1.0,
        opacity: Float = 1.0,
        color: UInt32 = 0xCC1E2634,
        round: Bool = false,
        toggleMode: Bool = false,
        triggerMode: Int? = nil,
        rapidRateHz: Int = 8,
        aimOnDrag: Bool = false,
        sprintLock: Bool = false,
        dynamicStick: Bool = false,
        sensitivity: Float = 1.2,
        macroLoopMode: Int = 0,
        macroSteps: [MacroStep]? = nil,
        subItems: [FolderSubItem]? = nil
    ) {
        self.id = id
        self.type = type
        self.label = label
        self.action = action
        self.xPct = xPct
        self.yPct = yPct
        self.widthDp = widthDp
        self.heightDp = heightDp
        self.scale = scale
        self.opacity = opacity
        self.color = Int32(bitPattern: color)
        self.round = round
        let effTrigger = triggerMode ?? (toggleMode ? VirtualControlType.triggerToggle : VirtualControlType.triggerNormal)
        self.triggerMode = effTrigger
        self.toggleMode = (effTrigger == VirtualControlType.triggerToggle)
        self.rapidRateHz = rapidRateHz
        self.aimOnDrag = aimOnDrag
        self.sprintLock = sprintLock
        self.dynamicStick = dynamicStick
        self.sensitivity = sensitivity
        self.macroLoopMode = macroLoopMode
        self.macroSteps = macroSteps
        self.subItems = subItems
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try c.decodeIfPresent(String.self, forKey: .id) ?? String(UUID().uuidString.prefix(8))
        self.type = try c.decodeIfPresent(String.self, forKey: .type) ?? VirtualControlType.key
        self.label = try c.decodeIfPresent(String.self, forKey: .label) ?? ""
        self.action = try c.decodeIfPresent(String.self, forKey: .action) ?? ""
        self.xPct = try c.decodeIfPresent(Float.self, forKey: .xPct) ?? 0.5
        self.yPct = try c.decodeIfPresent(Float.self, forKey: .yPct) ?? 0.5
        self.widthDp = try c.decodeIfPresent(Float.self, forKey: .widthDp) ?? 54
        self.heightDp = try c.decodeIfPresent(Float.self, forKey: .heightDp) ?? 44
        self.scale = try c.decodeIfPresent(Float.self, forKey: .scale) ?? 1.0
        self.opacity = try c.decodeIfPresent(Float.self, forKey: .opacity) ?? 1.0
        self.color = try c.decodeIfPresent(Int32.self, forKey: .color) ?? Int32(bitPattern: 0xCC1E2634)
        self.round = try c.decodeIfPresent(Bool.self, forKey: .round) ?? false
        let tgl = try c.decodeIfPresent(Bool.self, forKey: .toggleMode) ?? false
        let tm = try c.decodeIfPresent(Int.self, forKey: .triggerMode) ?? (tgl ? 1 : 0)
        self.triggerMode = tm
        self.toggleMode = (tm == 1)
        self.rapidRateHz = try c.decodeIfPresent(Int.self, forKey: .rapidRateHz) ?? 8
        self.aimOnDrag = try c.decodeIfPresent(Bool.self, forKey: .aimOnDrag) ?? false
        self.sprintLock = try c.decodeIfPresent(Bool.self, forKey: .sprintLock) ?? false
        self.dynamicStick = try c.decodeIfPresent(Bool.self, forKey: .dynamicStick) ?? false
        self.sensitivity = try c.decodeIfPresent(Float.self, forKey: .sensitivity) ?? 1.2
        self.macroLoopMode = try c.decodeIfPresent(Int.self, forKey: .macroLoopMode) ?? 0
        self.macroSteps = try c.decodeIfPresent([MacroStep].self, forKey: .macroSteps)
        self.subItems = try c.decodeIfPresent([FolderSubItem].self, forKey: .subItems)
    }

    public var colorUInt32: UInt32 { UInt32(bitPattern: color) }
    public var isInvisibleInPlay: Bool { opacity <= 0.005 }
}

public struct KeymapScheme: Identifiable, Codable, Equatable {
    public var id: String
    public var name: String
    public var category: String
    public var subtitle: String
    public var official: Bool
    public var cam3d: Cam3dConfig
    public var items: [ControlItem]

    public init(
        id: String,
        name: String,
        category: String = "自定义",
        subtitle: String = "",
        official: Bool = false,
        cam3d: Cam3dConfig = Cam3dConfig(),
        items: [ControlItem] = []
    ) {
        self.id = id
        self.name = name
        self.category = category
        self.subtitle = subtitle
        self.official = official
        self.cam3d = cam3d
        self.items = items
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        self.id = try c.decodeIfPresent(String.self, forKey: .id) ?? "sch_\(UUID().uuidString.prefix(8))"
        self.name = try c.decodeIfPresent(String.self, forKey: .name) ?? "未命名方案"
        self.category = try c.decodeIfPresent(String.self, forKey: .category) ?? "自定义"
        self.subtitle = try c.decodeIfPresent(String.self, forKey: .subtitle) ?? ""
        self.official = try c.decodeIfPresent(Bool.self, forKey: .official) ?? false
        self.cam3d = try c.decodeIfPresent(Cam3dConfig.self, forKey: .cam3d) ?? Cam3dConfig()
        self.items = try c.decodeIfPresent([ControlItem].self, forKey: .items) ?? []
    }
}

// MARK: - Complete Windows VK & Mouse Token Resolver (1:1 with Android VK_MAP)

public enum WinVK {
    private static let map: [String: UInt16] = {
        var m: [String: UInt16] = [:]
        for (i, ch) in "ABCDEFGHIJKLMNOPQRSTUVWXYZ".enumerated() {
            m[String(ch)] = UInt16(0x41 + i)
        }
        for i in 0...9 {
            m["\(i)"] = UInt16(0x30 + i)
            m["NUM\(i)"] = UInt16(0x60 + i)
        }
        for i in 1...12 {
            m["F\(i)"] = UInt16(0x6F + i)
        }
        let extra: [String: UInt16] = [
            "BACK": 0x08, "BACKSPACE": 0x08, "TAB": 0x09,
            "ENTER": 0x0D, "RETURN": 0x0D, "NUM_ENTER": 0x0D,
            "SHIFT": 0x10, "CTRL": 0x11, "CONTROL": 0x11, "ALT": 0x12,
            "PAUSE": 0x13, "CAPS": 0x14, "ESC": 0x1B, "ESCAPE": 0x1B,
            "SPACE": 0x20, "PGUP": 0x21, "PGDN": 0x22, "END": 0x23, "HOME": 0x24,
            "LEFT": 0x25, "UP": 0x26, "RIGHT": 0x27, "DOWN": 0x28,
            "PRTSC": 0x2C, "INS": 0x2D, "INSERT": 0x2D, "DEL": 0x2E, "DELETE": 0x2E,
            "WIN": 0x5B, "LWIN": 0x5B, "META": 0x5B, "RWIN": 0x5C, "MENU": 0x5D,
            "LSHIFT": 0xA0, "RSHIFT": 0xA1, "LCTRL": 0xA2, "RCTRL": 0xA3, "LALT": 0xA4, "RALT": 0xA5,
            "NUMLOCK": 0x90, "SCROLL": 0x91,
            "NUM_MUL": 0x6A, "NUM_ADD": 0x6B, "NUM_SUB": 0x6D, "NUM_DOT": 0x6E, "NUM_DIV": 0x6F,
            "SEMI": 0xBA, ";": 0xBA, "EQUAL": 0xBB, "EQUALS": 0xBB, "=": 0xBB,
            "COMMA": 0xBC, ",": 0xBC, "MINUS": 0xBD, "-": 0xBD,
            "PERIOD": 0xBE, ".": 0xBE, "SLASH": 0xBF, "/": 0xBF,
            "TILDE": 0xC0, "`": 0xC0,
            "LBRACKET": 0xDB, "[": 0xDB, "BSLASH": 0xDC, "\\": 0xDC,
            "RBRACKET": 0xDD, "]": 0xDD, "QUOTE": 0xDE, "'": 0xDE
        ]
        for (k, v) in extra { m[k] = v }
        return m
    }()

    public static func resolveVk(_ token: String) -> UInt16? {
        let up = token.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        return map[up]
    }

    public static func resolveMouseButton(_ token: String) -> UInt8? {
        switch token.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "MOUSE_L", "MOUSE_L_DBL": return 1
        case "MOUSE_M": return 2
        case "MOUSE_R": return 3
        case "MOUSE_X1": return 4
        case "MOUSE_X2": return 5
        default: return nil
        }
    }

    public static func isMouseToken(_ token: String) -> Bool {
        let up = token.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        return up.hasPrefix("MOUSE_") || up == "WHEEL_UP" || up == "WHEEL_DOWN"
    }
}

// MARK: - Cross-Platform RFC 1952 GZIP NLK1: Share Code Codec

public enum ShareCodeCodec {
    public static func exportCode(for scheme: KeymapScheme) -> String? {
        guard let json = try? JSONEncoder().encode(scheme) else { return nil }
        guard let gz = gzipCompress(json) else { return nil }
        return "NLK1:" + gz.base64EncodedString()
    }

    public static func importCode(_ raw: String) -> KeymapScheme? {
        let s = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !s.isEmpty else { return nil }
        let jsonData: Data
        if s.hasPrefix("{") {
            guard let d = s.data(using: .utf8) else { return nil }
            jsonData = d
        } else {
            let b64 = s.hasPrefix("NLK1:") ? String(s.dropFirst(5)) : s
            let cleanB64 = b64.components(separatedBy: .whitespacesAndNewlines).joined()
            guard let compressed = Data(base64Encoded: cleanB64),
                  let unzipped = gzipDecompress(compressed) else { return nil }
            jsonData = unzipped
        }
        guard var decoded = try? JSONDecoder().decode(KeymapScheme.self, from: jsonData) else { return nil }
        decoded.id = "imp_\(UUID().uuidString.prefix(8))"
        decoded.official = false
        return decoded
    }

    private static func gzipCompress(_ input: Data) -> Data? {
        guard !input.isEmpty else { return Data() }
        var stream = z_stream()
        var status = deflateInit2_(&stream, Z_DEFAULT_COMPRESSION, Z_DEFLATED, MAX_WBITS + 16, MAX_MEM_LEVEL, Z_DEFAULT_STRATEGY, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size))
        guard status == Z_OK else { return nil }
        defer { deflateEnd(&stream) }

        var output = Data(capacity: max(64, input.count / 2))
        let chunkSize = 16384
        var buffer = [UInt8](repeating: 0, count: chunkSize)

        input.withUnsafeBytes { rawIn in
            guard let inPtr = rawIn.baseAddress?.assumingMemoryBound(to: Bytef.self) else { return }
            stream.next_in = UnsafeMutablePointer<Bytef>(mutating: inPtr)
            stream.avail_in = uInt(input.count)
            repeat {
                buffer.withUnsafeMutableBytes { rawOut in
                    stream.next_out = rawOut.baseAddress?.assumingMemoryBound(to: Bytef.self)
                    stream.avail_out = uInt(chunkSize)
                    status = deflate(&stream, Z_FINISH)
                }
                let produced = chunkSize - Int(stream.avail_out)
                if produced > 0 { output.append(buffer, count: produced) }
            } while status == Z_OK
        }
        return status == Z_STREAM_END ? output : nil
    }

    private static func gzipDecompress(_ input: Data) -> Data? {
        guard !input.isEmpty else { return Data() }
        var stream = z_stream()
        var status = inflateInit2_(&stream, MAX_WBITS + 32, ZLIB_VERSION, Int32(MemoryLayout<z_stream>.size))
        guard status == Z_OK else { return nil }
        defer { inflateEnd(&stream) }

        var output = Data(capacity: input.count * 3)
        let chunkSize = 16384
        var buffer = [UInt8](repeating: 0, count: chunkSize)

        input.withUnsafeBytes { rawIn in
            guard let inPtr = rawIn.baseAddress?.assumingMemoryBound(to: Bytef.self) else { return }
            stream.next_in = UnsafeMutablePointer<Bytef>(mutating: inPtr)
            stream.avail_in = uInt(input.count)
            repeat {
                buffer.withUnsafeMutableBytes { rawOut in
                    stream.next_out = rawOut.baseAddress?.assumingMemoryBound(to: Bytef.self)
                    stream.avail_out = uInt(chunkSize)
                    status = inflate(&stream, Z_NO_FLUSH)
                }
                let produced = chunkSize - Int(stream.avail_out)
                if produced > 0 { output.append(buffer, count: produced) }
            } while status == Z_OK
        }
        return status == Z_STREAM_END ? output : nil
    }
}

// MARK: - All 8 Official Android Preset Schemes (1:1 Coordinates, Colors, Combos & 3D Camera)

public enum OfficialKeymapPresets {
    public static let categories = ["全部", "动作RPG", "FPS射击", "MMO网游", "办公与手柄"]

    public static func all() -> [KeymapScheme] {
        [
            genshin(),
            naraka(),
            fps(),
            wuwa(),
            wukong(),
            mmo(),
            desktop(),
            xbox()
        ]
    }

    public static func defaultUserSeed() -> [KeymapScheme] {
        all().prefix(4).map { s in
            var copy = s
            copy.id = "my_\(s.id)"
            copy.official = false
            return copy
        }
    }

    private static func genshin() -> KeymapScheme {
        KeymapScheme(
            id: "off_genshin", name: "原神", category: "动作RPG",
            subtitle: "3D视角直滑 · 边攻边瞄 · 轮盘菜单与切人大招宏", official: true,
            cam3d: Cam3dConfig(enabled: true, triggerMode: 0, region: 0, sensX: 1.0, sensY: 1.0, autoHideKeys: true, disableBgClick: true),
            items: [
                ControlItem(type: VirtualControlType.wasd, label: "WASD", action: "WASD", xPct: 0.14, yPct: 0.72, widthDp: 148, heightDp: 148, color: 0x99141923, round: true, sprintLock: true),
                ControlItem(type: VirtualControlType.mouse, label: "普攻", action: "MOUSE_L", xPct: 0.87, yPct: 0.75, widthDp: 70, heightDp: 70, color: 0xCC1E2634, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.mouse, label: "冲刺", action: "MOUSE_R", xPct: 0.75, yPct: 0.84, widthDp: 56, heightDp: 56, color: 0xCC1E2634, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.key, label: "战技 E", action: "E", xPct: 0.77, yPct: 0.63, widthDp: 56, heightDp: 56, color: 0xCC2B3447, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.key, label: "大招 Q", action: "Q", xPct: 0.88, yPct: 0.52, widthDp: 56, heightDp: 56, color: 0xCCD97706, round: true),
                ControlItem(type: VirtualControlType.key, label: "跳跃", action: "SPACE", xPct: 0.94, yPct: 0.63, widthDp: 48, heightDp: 48, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "交互 F", action: "F", xPct: 0.66, yPct: 0.71, widthDp: 48, heightDp: 48, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "1", action: "1", xPct: 0.94, yPct: 0.22, widthDp: 40, heightDp: 36, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "2", action: "2", xPct: 0.94, yPct: 0.32, widthDp: 40, heightDp: 36, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "3", action: "3", xPct: 0.94, yPct: 0.42, widthDp: 40, heightDp: 36, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "4", action: "4", xPct: 0.86, yPct: 0.22, widthDp: 40, heightDp: 36, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "Alt", action: "ALT", xPct: 0.06, yPct: 0.42, widthDp: 46, heightDp: 36, color: 0xCC1E2634, round: false),
                ControlItem(type: VirtualControlType.wheelFolder, label: "菜单盘", action: "WHEEL", xPct: 0.07, yPct: 0.24, widthDp: 54, heightDp: 54, color: 0xCC2563EB, round: true, subItems: [
                    FolderSubItem(label: "地图 M", action: "M"),
                    FolderSubItem(label: "背包 B", action: "B"),
                    FolderSubItem(label: "角色 C", action: "C"),
                    FolderSubItem(label: "任务 J", action: "J"),
                    FolderSubItem(label: "派蒙", action: "ESC"),
                    FolderSubItem(type: VirtualControlType.mouse, label: "视野", action: "MOUSE_M")
                ]),
                ControlItem(type: VirtualControlType.macro, label: "⚡切人大招", action: "1,WAIT:280,Q", xPct: 0.77, yPct: 0.42, widthDp: 68, heightDp: 38, color: 0xCC6D28D9, round: false, macroSteps: [
                    MacroStep(kind: "CLICK", token: "1", label: "切1号", ms: 70),
                    MacroStep(kind: "WAIT", ms: 280),
                    MacroStep(kind: "CLICK", token: "Q", label: "大招Q", ms: 80)
                ]),
                ControlItem(type: VirtualControlType.funcKey, label: "隐键", action: VirtualControlType.funcHideAll, xPct: 0.16, yPct: 0.24, widthDp: 44, heightDp: 34, color: 0x991E2634, round: false)
            ]
        )
    }

    private static func naraka() -> KeymapScheme {
        KeymapScheme(
            id: "off_naraka", name: "永劫无间", category: "动作RPG",
            subtitle: "一键振刀组合键 · 左蓄右蓄边蓄边瞄 · 飞索道具栏", official: true,
            cam3d: Cam3dConfig(enabled: true, triggerMode: 0, region: 0, sensX: 1.0, sensY: 1.0, autoHideKeys: true, disableBgClick: true),
            items: [
                ControlItem(type: VirtualControlType.wasd, label: "WASD", action: "WASD", xPct: 0.14, yPct: 0.72, widthDp: 148, heightDp: 148, color: 0x99141923, round: true, sprintLock: true),
                ControlItem(type: VirtualControlType.mouse, label: "左蓄", action: "MOUSE_L", xPct: 0.87, yPct: 0.75, widthDp: 68, heightDp: 68, color: 0xCCDC2626, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.mouse, label: "右蓄", action: "MOUSE_R", xPct: 0.94, yPct: 0.57, widthDp: 60, heightDp: 60, color: 0xCC0284C7, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.combo, label: "振刀", action: "MOUSE_L,MOUSE_R", xPct: 0.76, yPct: 0.67, widthDp: 58, heightDp: 58, color: 0xCCD97706, round: true),
                ControlItem(type: VirtualControlType.key, label: "闪避", action: "SHIFT", xPct: 0.76, yPct: 0.85, widthDp: 56, heightDp: 46, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "跳跃", action: "SPACE", xPct: 0.65, yPct: 0.85, widthDp: 56, heightDp: 44, color: 0xCC1E2634, round: false),
                ControlItem(type: VirtualControlType.key, label: "蹲 C", action: "C", xPct: 0.65, yPct: 0.71, widthDp: 46, heightDp: 46, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "飞索 Q", action: "Q", xPct: 0.85, yPct: 0.45, widthDp: 54, heightDp: 54, color: 0xCC0D9488, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.key, label: "技能 F", action: "F", xPct: 0.75, yPct: 0.48, widthDp: 52, heightDp: 52, color: 0xCC6D28D9, round: true),
                ControlItem(type: VirtualControlType.key, label: "奥义 V", action: "V", xPct: 0.93, yPct: 0.36, widthDp: 52, heightDp: 52, color: 0xCCB45309, round: true),
                ControlItem(type: VirtualControlType.key, label: "交互 E", action: "E", xPct: 0.66, yPct: 0.56, widthDp: 46, heightDp: 46, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.listFolder, label: "道具栏", action: "LIST", xPct: 0.08, yPct: 0.26, widthDp: 58, heightDp: 40, color: 0xCC2563EB, round: false, subItems: [
                    FolderSubItem(label: "武器 1", action: "1"),
                    FolderSubItem(label: "武器 2", action: "2"),
                    FolderSubItem(label: "吃药 4", action: "4"),
                    FolderSubItem(label: "背包 Tab", action: "TAB"),
                    FolderSubItem(label: "地图 M", action: "M"),
                    FolderSubItem(label: "菜单 Esc", action: "ESC")
                ])
            ]
        )
    }

    private static func fps() -> KeymapScheme {
        KeymapScheme(
            id: "off_fps", name: "FPS 射击通用", category: "FPS射击",
            subtitle: "右半屏视角直滑 · 双侧开火(压枪跟瞄) · 一键瞬镜", official: true,
            cam3d: Cam3dConfig(enabled: true, triggerMode: 0, region: 1, sensX: 1.0, sensY: 1.0, autoHideKeys: true, disableBgClick: true),
            items: [
                ControlItem(type: VirtualControlType.lookPad, label: "视角滑动区", action: "CAMERA_MOUSE", xPct: 0.72, yPct: 0.48, widthDp: 260, heightDp: 180, color: 0x1814B8A6, round: false),
                ControlItem(type: VirtualControlType.wasd, label: "WASD", action: "WASD", xPct: 0.14, yPct: 0.71, widthDp: 146, heightDp: 146, color: 0x990D1824, round: true, sprintLock: true),
                ControlItem(type: VirtualControlType.key, label: "疾跑", action: "SHIFT", xPct: 0.07, yPct: 0.39, widthDp: 52, heightDp: 36, color: 0xCC1E2634, round: false, toggleMode: true),
                ControlItem(type: VirtualControlType.key, label: "静步", action: "CTRL", xPct: 0.16, yPct: 0.39, widthDp: 52, heightDp: 36, color: 0xCC1E2634, round: false, toggleMode: true),
                ControlItem(type: VirtualControlType.key, label: "Tab", action: "TAB", xPct: 0.07, yPct: 0.25, widthDp: 48, heightDp: 34, color: 0xCC1E2634, round: false),
                ControlItem(type: VirtualControlType.key, label: "Esc", action: "ESC", xPct: 0.16, yPct: 0.25, widthDp: 48, heightDp: 34, color: 0xCC1E2634, round: false),
                ControlItem(type: VirtualControlType.mouse, label: "开火", action: "MOUSE_L", xPct: 0.26, yPct: 0.44, widthDp: 54, heightDp: 54, color: 0xCCDC2626, round: true, aimOnDrag: false),
                ControlItem(type: VirtualControlType.mouse, label: "开火", action: "MOUSE_L", xPct: 0.85, yPct: 0.72, widthDp: 68, heightDp: 68, color: 0xCCDC2626, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.mouse, label: "开镜", action: "MOUSE_R", xPct: 0.94, yPct: 0.52, widthDp: 56, heightDp: 56, color: 0xCC0D9488, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.key, label: "跳跃", action: "SPACE", xPct: 0.74, yPct: 0.85, widthDp: 64, heightDp: 42, color: 0xCC1E2634, round: false),
                ControlItem(type: VirtualControlType.key, label: "蹲", action: "C", xPct: 0.64, yPct: 0.85, widthDp: 46, heightDp: 42, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "R换弹", action: "R", xPct: 0.84, yPct: 0.48, widthDp: 52, heightDp: 42, color: 0xCC0284C7, round: true),
                ControlItem(type: VirtualControlType.key, label: "F拾取", action: "F", xPct: 0.74, yPct: 0.65, widthDp: 50, heightDp: 44, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "1", action: "1", xPct: 0.65, yPct: 0.56, widthDp: 38, heightDp: 38, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "2", action: "2", xPct: 0.72, yPct: 0.50, widthDp: 38, heightDp: 38, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.macro, label: "⚡瞬镜", action: "MOUSE_R,WAIT:60,MOUSE_L", xPct: 0.91, yPct: 0.32, widthDp: 66, heightDp: 36, color: 0xCC6D28D9, round: false, macroSteps: [
                    MacroStep(kind: "DOWN", token: "MOUSE_R", label: "开镜", ms: 40),
                    MacroStep(kind: "WAIT", ms: 60),
                    MacroStep(kind: "CLICK", token: "MOUSE_L", label: "开火", ms: 70),
                    MacroStep(kind: "UP", token: "MOUSE_R", label: "关镜", ms: 40)
                ])
            ]
        )
    }

    private static func wuwa() -> KeymapScheme {
        KeymapScheme(
            id: "off_wuwa", name: "鸣潮", category: "动作RPG",
            subtitle: "声骸 Q · 共鸣 E · 大招 R · 3D 自由视角与切人", official: true,
            cam3d: Cam3dConfig(enabled: true, triggerMode: 0, region: 0, sensX: 1.0, sensY: 1.0, autoHideKeys: true, disableBgClick: true),
            items: [
                ControlItem(type: VirtualControlType.wasd, label: "WASD", action: "WASD", xPct: 0.14, yPct: 0.72, widthDp: 148, heightDp: 148, color: 0x99141923, round: true, sprintLock: true),
                ControlItem(type: VirtualControlType.mouse, label: "普攻", action: "MOUSE_L", xPct: 0.87, yPct: 0.75, widthDp: 70, heightDp: 70, color: 0xCC1E2634, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.mouse, label: "闪避", action: "MOUSE_R", xPct: 0.75, yPct: 0.84, widthDp: 56, heightDp: 56, color: 0xCC0284C7, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.key, label: "共鸣 E", action: "E", xPct: 0.76, yPct: 0.63, widthDp: 54, heightDp: 54, color: 0xCC6D28D9, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.key, label: "声骸 Q", action: "Q", xPct: 0.86, yPct: 0.53, widthDp: 54, heightDp: 54, color: 0xCC0D9488, round: true),
                ControlItem(type: VirtualControlType.key, label: "大招 R", action: "R", xPct: 0.94, yPct: 0.45, widthDp: 54, heightDp: 54, color: 0xCCD97706, round: true),
                ControlItem(type: VirtualControlType.key, label: "跳跃", action: "SPACE", xPct: 0.94, yPct: 0.63, widthDp: 48, heightDp: 48, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "探索 T", action: "T", xPct: 0.66, yPct: 0.65, widthDp: 48, heightDp: 48, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "交互 F", action: "F", xPct: 0.66, yPct: 0.78, widthDp: 46, heightDp: 46, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "1", action: "1", xPct: 0.94, yPct: 0.20, widthDp: 38, heightDp: 34, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "2", action: "2", xPct: 0.94, yPct: 0.29, widthDp: 38, heightDp: 34, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "3", action: "3", xPct: 0.94, yPct: 0.37, widthDp: 38, heightDp: 34, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.wheelFolder, label: "功能盘", action: "WHEEL", xPct: 0.08, yPct: 0.26, widthDp: 54, heightDp: 54, color: 0xCC2563EB, round: true, subItems: [
                    FolderSubItem(label: "地图 M", action: "M"),
                    FolderSubItem(label: "背包 B", action: "B"),
                    FolderSubItem(label: "角色 C", action: "C"),
                    FolderSubItem(label: "菜单", action: "ESC"),
                    FolderSubItem(label: "切鼠标", action: "ALT")
                ])
            ]
        )
    }

    private static func wukong() -> KeymapScheme {
        KeymapScheme(
            id: "off_wukong", name: "黑神话：悟空", category: "动作RPG",
            subtitle: "轻棍重棍 · 闪避翻滚 · 定身铜头毫毛变身法术", official: true,
            cam3d: Cam3dConfig(enabled: true, triggerMode: 0, region: 0, sensX: 1.0, sensY: 1.0, autoHideKeys: true, disableBgClick: true),
            items: [
                ControlItem(type: VirtualControlType.wasd, label: "WASD", action: "WASD", xPct: 0.14, yPct: 0.72, widthDp: 148, heightDp: 148, color: 0x99141923, round: true, sprintLock: true),
                ControlItem(type: VirtualControlType.mouse, label: "轻棍", action: "MOUSE_L", xPct: 0.87, yPct: 0.75, widthDp: 70, heightDp: 70, color: 0xCCD97706, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.mouse, label: "重棍", action: "MOUSE_R", xPct: 0.94, yPct: 0.56, widthDp: 60, heightDp: 60, color: 0xCCDC2626, round: true, aimOnDrag: true),
                ControlItem(type: VirtualControlType.key, label: "翻滚", action: "SPACE", xPct: 0.75, yPct: 0.84, widthDp: 60, heightDp: 52, color: 0xCC0284C7, round: true),
                ControlItem(type: VirtualControlType.key, label: "跳跃", action: "CTRL", xPct: 0.65, yPct: 0.84, widthDp: 48, heightDp: 44, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "葫芦 R", action: "R", xPct: 0.10, yPct: 0.36, widthDp: 54, heightDp: 46, color: 0xCC0D9488, round: true),
                ControlItem(type: VirtualControlType.mouse, label: "锁定", action: "MOUSE_M", xPct: 0.86, yPct: 0.38, widthDp: 48, heightDp: 42, color: 0xCC1E2634, round: false),
                ControlItem(type: VirtualControlType.key, label: "1 定身", action: "1", xPct: 0.74, yPct: 0.63, widthDp: 48, heightDp: 44, color: 0xCC6D28D9, round: true),
                ControlItem(type: VirtualControlType.key, label: "2 铜头", action: "2", xPct: 0.82, yPct: 0.52, widthDp: 48, heightDp: 44, color: 0xCC6D28D9, round: true),
                ControlItem(type: VirtualControlType.key, label: "3 毫毛", action: "3", xPct: 0.74, yPct: 0.45, widthDp: 48, heightDp: 44, color: 0xCC6D28D9, round: true),
                ControlItem(type: VirtualControlType.key, label: "4 变身", action: "4", xPct: 0.65, yPct: 0.55, widthDp: 48, heightDp: 44, color: 0xCCB45309, round: true),
                ControlItem(type: VirtualControlType.key, label: "交互 E", action: "E", xPct: 0.65, yPct: 0.69, widthDp: 46, heightDp: 46, color: 0xCC1E2634, round: true)
            ]
        )
    }

    private static func mmo() -> KeymapScheme {
        KeymapScheme(
            id: "off_mmo", name: "魔兽世界 / 逆水寒 MMO", category: "MMO网游",
            subtitle: "右键拖拽转视角 · 多技能栏 · 视距滚条与爆发盘", official: true,
            cam3d: Cam3dConfig(enabled: true, triggerMode: 2, region: 0, sensX: 1.0, sensY: 1.0, autoHideKeys: false, disableBgClick: false),
            items: [
                ControlItem(type: VirtualControlType.wasd, label: "WASD", action: "WASD", xPct: 0.14, yPct: 0.72, widthDp: 146, heightDp: 146, color: 0x99141923, round: true, sprintLock: false),
                ControlItem(type: VirtualControlType.key, label: "1", action: "1", xPct: 0.66, yPct: 0.84, widthDp: 48, heightDp: 48, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "2", action: "2", xPct: 0.74, yPct: 0.84, widthDp: 48, heightDp: 48, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "3", action: "3", xPct: 0.82, yPct: 0.84, widthDp: 48, heightDp: 48, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "4", action: "4", xPct: 0.90, yPct: 0.84, widthDp: 48, heightDp: 48, color: 0xCC1E2634, round: true),
                ControlItem(type: VirtualControlType.key, label: "5", action: "5", xPct: 0.74, yPct: 0.68, widthDp: 48, heightDp: 48, color: 0xCC2B3447, round: true),
                ControlItem(type: VirtualControlType.key, label: "6", action: "6", xPct: 0.82, yPct: 0.68, widthDp: 48, heightDp: 48, color: 0xCC2B3447, round: true),
                ControlItem(type: VirtualControlType.key, label: "跳", action: "SPACE", xPct: 0.92, yPct: 0.68, widthDp: 52, heightDp: 52, color: 0xCC0D9488, round: true),
                ControlItem(type: VirtualControlType.key, label: "切目标", action: "TAB", xPct: 0.66, yPct: 0.68, widthDp: 50, heightDp: 42, color: 0xCC0284C7, round: false),
                ControlItem(type: VirtualControlType.scrollBar, label: "视距", action: "SCROLL", xPct: 0.95, yPct: 0.36, widthDp: 38, heightDp: 126, color: 0xAA1E2634, round: false),
                ControlItem(type: VirtualControlType.wheelFolder, label: "爆发盘", action: "WHEEL", xPct: 0.84, yPct: 0.50, widthDp: 58, heightDp: 58, color: 0xCC6D28D9, round: true, subItems: [
                    FolderSubItem(label: "技能 Q", action: "Q"),
                    FolderSubItem(label: "技能 E", action: "E"),
                    FolderSubItem(label: "技能 R", action: "R"),
                    FolderSubItem(label: "保命 F", action: "F"),
                    FolderSubItem(label: "打断 G", action: "G"),
                    FolderSubItem(label: "坐骑 Z", action: "Z")
                ]),
                ControlItem(type: VirtualControlType.listFolder, label: "常用菜单", action: "LIST", xPct: 0.08, yPct: 0.25, widthDp: 68, heightDp: 38, color: 0xCC2563EB, round: false, subItems: [
                    FolderSubItem(label: "背包 B", action: "B"),
                    FolderSubItem(label: "地图 M", action: "M"),
                    FolderSubItem(label: "任务 L", action: "L"),
                    FolderSubItem(label: "角色 C", action: "C"),
                    FolderSubItem(label: "天赋 N", action: "N"),
                    FolderSubItem(label: "自动跑", action: "NUMLOCK"),
                    FolderSubItem(label: "菜单 Esc", action: "ESC")
                ]),
                ControlItem(type: VirtualControlType.funcKey, label: "聊天", action: VirtualControlType.funcKeyboard, xPct: 0.18, yPct: 0.25, widthDp: 52, heightDp: 38, color: 0xCC1E2634, round: false)
            ]
        )
    }

    private static func desktop() -> KeymapScheme {
        KeymapScheme(
            id: "off_desktop", name: "桌面办公全能", category: "办公与手柄",
            subtitle: "全套修饰键 · 复制粘贴切窗 · 右键模式与 2x 放大镜", official: true,
            cam3d: Cam3dConfig(enabled: false),
            items: [
                ControlItem(type: VirtualControlType.key, label: "Ctrl", action: "CTRL", xPct: 0.06, yPct: 0.77, widthDp: 48, heightDp: 36, toggleMode: true),
                ControlItem(type: VirtualControlType.key, label: "Alt", action: "ALT", xPct: 0.14, yPct: 0.77, widthDp: 46, heightDp: 36, toggleMode: true),
                ControlItem(type: VirtualControlType.key, label: "Shift", action: "SHIFT", xPct: 0.22, yPct: 0.77, widthDp: 52, heightDp: 36, toggleMode: true),
                ControlItem(type: VirtualControlType.key, label: "Win", action: "WIN", xPct: 0.30, yPct: 0.77, widthDp: 46, heightDp: 36),
                ControlItem(type: VirtualControlType.mouse, label: "左键", action: "MOUSE_L", xPct: 0.40, yPct: 0.77, widthDp: 54, heightDp: 36, color: 0xCC0D9488),
                ControlItem(type: VirtualControlType.mouse, label: "右键", action: "MOUSE_R", xPct: 0.49, yPct: 0.77, widthDp: 54, heightDp: 36, color: 0xCC0284C7),
                ControlItem(type: VirtualControlType.mouse, label: "滚↑", action: "WHEEL_UP", xPct: 0.58, yPct: 0.77, widthDp: 46, heightDp: 36),
                ControlItem(type: VirtualControlType.mouse, label: "滚↓", action: "WHEEL_DOWN", xPct: 0.66, yPct: 0.77, widthDp: 46, heightDp: 36),
                ControlItem(type: VirtualControlType.macro, label: "复制", action: "CTRL+C", xPct: 0.75, yPct: 0.77, widthDp: 50, heightDp: 36, color: 0xCC4338CA),
                ControlItem(type: VirtualControlType.macro, label: "粘贴", action: "CTRL+V", xPct: 0.83, yPct: 0.77, widthDp: 50, heightDp: 36, color: 0xCC4338CA),
                ControlItem(type: VirtualControlType.macro, label: "任务管理", action: "CTRL+SHIFT+ESC", xPct: 0.93, yPct: 0.77, widthDp: 66, heightDp: 36, color: 0xCC991B1B),

                ControlItem(type: VirtualControlType.key, label: "Esc", action: "ESC", xPct: 0.06, yPct: 0.90, widthDp: 46, heightDp: 36),
                ControlItem(type: VirtualControlType.key, label: "Tab", action: "TAB", xPct: 0.14, yPct: 0.90, widthDp: 46, heightDp: 36),
                ControlItem(type: VirtualControlType.key, label: "Space", action: "SPACE", xPct: 0.24, yPct: 0.90, widthDp: 66, heightDp: 36),
                ControlItem(type: VirtualControlType.key, label: "Enter", action: "ENTER", xPct: 0.35, yPct: 0.90, widthDp: 54, heightDp: 36),
                ControlItem(type: VirtualControlType.key, label: "Back", action: "BACK", xPct: 0.44, yPct: 0.90, widthDp: 50, heightDp: 36),
                ControlItem(type: VirtualControlType.key, label: "Del", action: "DEL", xPct: 0.52, yPct: 0.90, widthDp: 46, heightDp: 36),
                ControlItem(type: VirtualControlType.key, label: "←", action: "LEFT", xPct: 0.61, yPct: 0.90, widthDp: 42, heightDp: 36),
                ControlItem(type: VirtualControlType.key, label: "↑", action: "UP", xPct: 0.68, yPct: 0.90, widthDp: 42, heightDp: 36),
                ControlItem(type: VirtualControlType.key, label: "↓", action: "DOWN", xPct: 0.75, yPct: 0.90, widthDp: 42, heightDp: 36),
                ControlItem(type: VirtualControlType.key, label: "→", action: "RIGHT", xPct: 0.82, yPct: 0.90, widthDp: 42, heightDp: 36),
                ControlItem(type: VirtualControlType.macro, label: "切窗", action: "ALT+TAB", xPct: 0.92, yPct: 0.90, widthDp: 58, heightDp: 36, color: 0xCC0F766E),

                ControlItem(type: VirtualControlType.scrollBar, label: "滚轮", action: "SCROLL", xPct: 0.95, yPct: 0.42, widthDp: 38, heightDp: 130, color: 0xAA1E2634),
                ControlItem(type: VirtualControlType.funcKey, label: "右键模式", action: VirtualControlType.funcRightClick, xPct: 0.08, yPct: 0.56, widthDp: 66, heightDp: 36, color: 0xCC0284C7, toggleMode: true),
                ControlItem(type: VirtualControlType.funcKey, label: "🔍放大", action: VirtualControlType.funcMagnifier, xPct: 0.18, yPct: 0.56, widthDp: 60, heightDp: 36, color: 0xCC0D9488),
                ControlItem(type: VirtualControlType.funcKey, label: "⌨输入法", action: VirtualControlType.funcKeyboard, xPct: 0.28, yPct: 0.56, widthDp: 62, heightDp: 36)
            ]
        )
    }

    private static func xbox() -> KeymapScheme {
        KeymapScheme(
            id: "off_xbox", name: "Xbox 精英手柄", category: "办公与手柄",
            subtitle: "双摇杆 · 十字方向键 · ABXY / LB RB LT RT 映射", official: true,
            cam3d: Cam3dConfig(enabled: false),
            items: [
                ControlItem(type: VirtualControlType.gpBtn, label: "LT", action: "LT", xPct: 0.08, yPct: 0.22, widthDp: 58, heightDp: 38),
                ControlItem(type: VirtualControlType.gpBtn, label: "LB", action: "LB", xPct: 0.17, yPct: 0.22, widthDp: 58, heightDp: 38),
                ControlItem(type: VirtualControlType.gpBtn, label: "RB", action: "RB", xPct: 0.83, yPct: 0.22, widthDp: 58, heightDp: 38),
                ControlItem(type: VirtualControlType.gpBtn, label: "RT", action: "RT", xPct: 0.92, yPct: 0.22, widthDp: 58, heightDp: 38),
                ControlItem(type: VirtualControlType.wasd, label: "L", action: "WASD", xPct: 0.14, yPct: 0.71, widthDp: 134, heightDp: 134, color: 0x99141923, round: true),
                ControlItem(type: VirtualControlType.gpBtn, label: "L3", action: "L3", xPct: 0.06, yPct: 0.44, widthDp: 38, heightDp: 34, round: true),
                ControlItem(type: VirtualControlType.key, label: "↑", action: "UP", xPct: 0.30, yPct: 0.66, widthDp: 38, heightDp: 38),
                ControlItem(type: VirtualControlType.key, label: "↓", action: "DOWN", xPct: 0.30, yPct: 0.85, widthDp: 38, heightDp: 38),
                ControlItem(type: VirtualControlType.key, label: "←", action: "LEFT", xPct: 0.25, yPct: 0.76, widthDp: 38, heightDp: 38),
                ControlItem(type: VirtualControlType.key, label: "→", action: "RIGHT", xPct: 0.35, yPct: 0.76, widthDp: 38, heightDp: 38),
                ControlItem(type: VirtualControlType.key, label: "BACK", action: "TAB", xPct: 0.45, yPct: 0.88, widthDp: 58, heightDp: 32),
                ControlItem(type: VirtualControlType.key, label: "START", action: "ESC", xPct: 0.55, yPct: 0.88, widthDp: 58, heightDp: 32),
                ControlItem(type: VirtualControlType.lookPad, label: "R 视角", action: "CAMERA_MOUSE", xPct: 0.69, yPct: 0.74, widthDp: 114, heightDp: 114, color: 0x99141923, round: true),
                ControlItem(type: VirtualControlType.gpBtn, label: "R3", action: "R3", xPct: 0.69, yPct: 0.48, widthDp: 38, heightDp: 34, round: true),
                ControlItem(type: VirtualControlType.key, label: "Y", action: "R", xPct: 0.88, yPct: 0.55, widthDp: 48, heightDp: 48, color: 0xCCEAB308, round: true),
                ControlItem(type: VirtualControlType.key, label: "X", action: "E", xPct: 0.81, yPct: 0.68, widthDp: 48, heightDp: 48, color: 0xCC2563EB, round: true),
                ControlItem(type: VirtualControlType.key, label: "B", action: "C", xPct: 0.95, yPct: 0.68, widthDp: 48, heightDp: 48, color: 0xCCDC2626, round: true),
                ControlItem(type: VirtualControlType.key, label: "A", action: "SPACE", xPct: 0.88, yPct: 0.81, widthDp: 48, heightDp: 48, color: 0xCC16A34A, round: true)
            ]
        )
    }
}
