import SwiftUI
import UIKit

// MARK: - 1. Scheme Library Modal (Obsidian Kinetic 1:1 with Android VirtualKeySchemeModal.java)

public struct VirtualKeySchemeModalView: View {
    @EnvironmentObject private var store: AppStore
    @Environment(\.dismiss) private var dismiss
    let onApplyAndClose: (KeymapScheme, Bool) -> Void // (scheme, enterEditMode)

    @State private var tabIndex: Int = 0 // 0=我的方案, 1=官方方案库
    @State private var searchQuery: String = ""
    @State private var selectedCategory: String = "全部"
    @State private var showImportAlert = false
    @State private var importText = ""
    @State private var showNewAlert = false
    @State private var newSchemeName = ""
    @State private var renameTarget: KeymapScheme? = nil
    @State private var renameText = ""
    @State private var toastMsg: String? = nil

    private let officialList = OfficialKeymapPresets.all()

    public init(onApplyAndClose: @escaping (KeymapScheme, Bool) -> Void) {
        self.onApplyAndClose = onApplyAndClose
    }

    private var filteredSchemes: [KeymapScheme] {
        let base = (tabIndex == 0) ? store.userSchemes : officialList
        return base.filter { s in
            if tabIndex == 1 && selectedCategory != "全部" && s.category != selectedCategory {
                return false
            }
            let q = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            if q.isEmpty { return true }
            return s.name.lowercased().contains(q) || s.category.lowercased().contains(q) || s.subtitle.lowercased().contains(q)
        }
    }

    public var body: some View {
        ZStack {
            NovaTheme.canvasColor(dark: true).ignoresSafeArea()

            VStack(spacing: 0) {
                // Top Bar (46pt)
                HStack(spacing: 10) {
                    Button { dismiss() } label: {
                        Image(systemName: "chevron.left")
                            .font(.system(size: 15.5, weight: .bold))
                            .foregroundColor(NovaTheme.champagneGoldBright)
                            .frame(width: 34, height: 34)
                            .background(Circle().fill(NovaTheme.accentSoft(dark: true)))
                    }
                    .buttonStyle(NovaSpringButtonStyle(scale: 0.90))

                    Text("按键方案库")
                        .font(.system(size: 16, weight: .bold, design: .rounded))
                        .foregroundColor(NovaTheme.champagneGoldBright)
                    Spacer()

                    Button {
                        let clip = UIPasteboard.general.string ?? ""
                        importText = clip.trimmingCharacters(in: .whitespacesAndNewlines).hasPrefix("NLK1:") ? clip.trimmingCharacters(in: .whitespacesAndNewlines) : ""
                        showImportAlert = true
                    } label: {
                        Text("📥 导入分享码")
                            .font(.caption.weight(.bold))
                            .foregroundColor(NovaTheme.kineticCyan)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6.5)
                            .background(
                                Capsule()
                                    .fill(NovaTheme.cyanSoft(dark: true))
                                    .overlay(Capsule().strokeBorder(NovaTheme.kineticCyan.opacity(0.45), lineWidth: 0.8))
                            )
                    }
                    .buttonStyle(NovaSpringButtonStyle())

                    Button {
                        newSchemeName = ""
                        showNewAlert = true
                    } label: {
                        Text("+ 新建空白")
                            .font(.caption.weight(.bold))
                            .foregroundColor(NovaTheme.onAccentText(dark: true))
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6.5)
                            .background(Capsule().fill(NovaTheme.primaryGradient))
                    }
                    .buttonStyle(NovaSpringButtonStyle())
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .liquidGlassCard(cornerRadius: 0, isNavBar: true, forceDark: true)

                // Tab + Search Row
                HStack(spacing: 10) {
                    Picker("", selection: $tabIndex) {
                        Text("我的方案").tag(0)
                        Text("官方方案库").tag(1)
                    }
                    .pickerStyle(.segmented)
                    .frame(maxWidth: 210)

                    HStack(spacing: 6) {
                        Image(systemName: "magnifyingglass")
                            .foregroundColor(NovaTheme.champagneGold)
                            .font(.caption)
                        TextField("搜索游戏或方案名称...", text: $searchQuery)
                            .foregroundColor(.white)
                            .font(.caption)
                    }
                    .padding(.horizontal, 11)
                    .padding(.vertical, 7.5)
                    .background(
                        RoundedRectangle(cornerRadius: 11, style: .continuous)
                            .fill(NovaTheme.inputBg(dark: true))
                            .overlay(RoundedRectangle(cornerRadius: 11, style: .continuous).stroke(NovaTheme.borderColor(dark: true), lineWidth: 0.9))
                    )
                }
                .padding(.horizontal, 14)
                .padding(.top, 10)

                // Category Chips (Official tab only)
                if tabIndex == 1 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(OfficialKeymapPresets.categories, id: \.self) { cat in
                                let sel = (selectedCategory == cat)
                                Button {
                                    selectedCategory = cat
                                } label: {
                                    Text(cat)
                                        .font(.caption.weight(.bold))
                                        .foregroundColor(sel ? NovaTheme.onAccentText(dark: true) : NovaTheme.textSecondary(dark: true))
                                        .padding(.horizontal, 13)
                                        .padding(.vertical, 5.5)
                                        .background(
                                            Capsule().fill(sel ? AnyShapeStyle(NovaTheme.primaryGradient) : AnyShapeStyle(NovaTheme.surfaceColor(dark: true)))
                                                .overlay(Capsule().strokeBorder(sel ? Color.clear : NovaTheme.borderColor(dark: true), lineWidth: 0.8))
                                        )
                                }
                                .buttonStyle(NovaSpringButtonStyle())
                            }
                        }
                        .padding(.horizontal, 14)
                        .padding(.top, 8)
                    }
                }

                // 2-Column Scheme Grid
                ScrollView {
                    LazyVGrid(columns: [GridItem(.flexible(), spacing: 10), GridItem(.flexible(), spacing: 10)], spacing: 10) {
                        ForEach(filteredSchemes) { scheme in
                            schemeCard(scheme)
                        }
                    }
                    .padding(14)
                }
            }

            if let t = toastMsg {
                VStack {
                    Spacer()
                    Text(t)
                        .font(.caption.weight(.bold))
                        .foregroundColor(NovaTheme.champagneGoldBright)
                        .padding(.horizontal, 16)
                        .padding(.vertical, 9)
                        .liquidGlassCapsule(forceDark: true, tint: Color.black.opacity(0.75))
                        .padding(.bottom, 22)
                }
            }
        }
        .preferredColorScheme(.dark)
        .alert("导入分享码 (NLK1:)", isPresented: $showImportAlert) {
            TextField("粘贴 NLK1:... 分享码", text: $importText)
            Button("取消", role: .cancel) {}
            Button("导入并应用") {
                if let imported = store.importShareCode(importText) {
                    onApplyAndClose(imported, false)
                    dismiss()
                } else {
                    showToast("分享码格式无效，请检查是否完整复制")
                }
            }
        }
        .alert("新建空白按键方案", isPresented: $showNewAlert) {
            TextField("方案名称（如：三角洲行动）", text: $newSchemeName)
            Button("取消", role: .cancel) {}
            Button("创建并编辑") {
                let s = store.createBlankScheme(name: newSchemeName)
                onApplyAndClose(s, true)
                dismiss()
            }
        }
        .alert("重命名方案", isPresented: Binding(get: { renameTarget != nil }, set: { if !$0 { renameTarget = nil } })) {
            TextField("新名称", text: $renameText)
            Button("取消", role: .cancel) {}
            Button("保存") {
                if var target = renameTarget, !renameText.trimmingCharacters(in: .whitespaces).isEmpty {
                    target.name = renameText.trimmingCharacters(in: .whitespaces)
                    store.updateScheme(target)
                }
            }
        }
    }

    private func schemeCard(_ scheme: KeymapScheme) -> some View {
        let isActive = store.virtualButtonsEnabled && (store.activeSchemeId == scheme.id || store.activeSchemeId == "my_\(scheme.id)")
        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 6) {
                Text(scheme.name)
                    .font(.subheadline.weight(.bold))
                    .foregroundColor(isActive ? NovaTheme.champagneGoldBright : NovaTheme.textPrimary(dark: true))
                    .lineLimit(1)
                Spacer()
                if isActive {
                    badge("使用中", bg: NovaTheme.champagneGold, fg: NovaTheme.onAccentText(dark: true))
                } else if scheme.official {
                    badge("官方", bg: NovaTheme.cyanSoft(dark: true), fg: NovaTheme.kineticCyan)
                }
                if scheme.cam3d.enabled {
                    badge("3D视角", bg: NovaTheme.violet.opacity(0.24), fg: NovaTheme.violet)
                }
            }

            Text("\(scheme.subtitle.isEmpty ? scheme.category : scheme.subtitle) · \(scheme.items.count) 个按键")
                .font(.caption2)
                .foregroundColor(NovaTheme.textSecondary(dark: true))
                .lineLimit(2)

            LazyVGrid(columns: [GridItem(.adaptive(minimum: 54), spacing: 6)], alignment: .leading, spacing: 6) {
                Button {
                    let applied = scheme.official ? store.applyOfficialScheme(scheme) : scheme
                    store.activeSchemeId = applied.id
                    store.virtualButtonsEnabled = true
                    onApplyAndClose(applied, false)
                    dismiss()
                } label: {
                    Text(isActive ? "已启用" : "应用")
                        .font(.caption2.weight(.bold))
                        .foregroundColor(isActive ? NovaTheme.kineticCyan : NovaTheme.onAccentText(dark: true))
                        .frame(maxWidth: .infinity, minHeight: 28)
                        .background(
                            Capsule().fill(isActive ? AnyShapeStyle(NovaTheme.cyanSoft(dark: true)) : AnyShapeStyle(NovaTheme.primaryGradient))
                        )
                        .contentShape(Capsule())
                }
                .buttonStyle(NovaSpringButtonStyle())

                Button {
                    let applied = scheme.official ? store.applyOfficialScheme(scheme) : scheme
                    store.activeSchemeId = applied.id
                    store.virtualButtonsEnabled = true
                    onApplyAndClose(applied, true)
                    dismiss()
                } label: {
                    smallActionChip("编辑")
                }
                .buttonStyle(NovaSpringButtonStyle())

                Button {
                    if let code = ShareCodeCodec.exportCode(for: scheme) {
                        UIPasteboard.general.string = code
                        showToast("已复制「\(scheme.name)」NLK1 分享码（安卓/iOS互通）")
                    }
                } label: {
                    smallActionChip("分享码", accentText: true)
                }
                .buttonStyle(NovaSpringButtonStyle())

                Button {
                    _ = store.duplicateScheme(scheme)
                    showToast("已复制到「我的方案」")
                } label: {
                    smallActionChip("复制")
                }
                .buttonStyle(NovaSpringButtonStyle())

                if tabIndex == 0 {
                    Button {
                        renameTarget = scheme
                        renameText = scheme.name
                    } label: {
                        smallActionChip("改名")
                    }
                    .buttonStyle(NovaSpringButtonStyle())

                    Button {
                        store.deleteScheme(id: scheme.id)
                    } label: {
                        Image(systemName: "trash")
                            .font(.caption2)
                            .foregroundColor(NovaTheme.crimson)
                            .frame(maxWidth: .infinity, minHeight: 28)
                            .background(Capsule().fill(NovaTheme.crimson.opacity(0.18)))
                            .contentShape(Capsule())
                    }
                    .buttonStyle(NovaSpringButtonStyle())
                }
            }
        }
        .padding(12)
        .background(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(isActive ? Color(red: 0.118, green: 0.133, blue: 0.192) : NovaTheme.surfaceColor(dark: true))
                .overlay(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .stroke(
                            isActive ? NovaTheme.champagneGold.opacity(0.75) : NovaTheme.borderColor(dark: true),
                            lineWidth: isActive ? 1.3 : 0.85
                        )
                )
        )
    }

    private func badge(_ text: String, bg: Color, fg: Color) -> some View {
        Text(text)
            .font(.system(size: 9.5, weight: .bold))
            .foregroundColor(fg)
            .padding(.horizontal, 6.5)
            .padding(.vertical, 2.5)
            .background(Capsule().fill(bg))
    }

    private func smallActionChip(_ text: String, accentText: Bool = false) -> some View {
        Text(text)
            .font(.caption2.weight(.semibold))
            .foregroundColor(accentText ? NovaTheme.champagneGoldBright : NovaTheme.textPrimary(dark: true))
            .lineLimit(1)
            .minimumScaleFactor(0.8)
            .frame(maxWidth: .infinity, minHeight: 28)
            .background(Capsule().fill(accentText ? NovaTheme.accentSoft(dark: true) : Color.white.opacity(0.09)))
            .contentShape(Capsule())
    }

    private func showToast(_ msg: String) {
        toastMsg = msg
        DispatchQueue.main.asyncAfter(deadline: .now() + 2.2) {
            if toastMsg == msg { toastMsg = nil }
        }
    }
}

// MARK: - 2. Single Key / Mouse / Wheel / Folder Picker (Full 6-Row QWERTY + Mouse + Functions)

public struct KeyPickerStudioSheet: View {
    @Environment(\.dismiss) private var dismiss
    let onAddItem: (ControlItem) -> Void

    @State private var tab = 0 // 0=主键盘, 1=鼠标与轮盘, 2=功能键与功能夹
    @State private var rightPadNumpad = false

    private let qwertyRows: [[(String, String, CGFloat)]] = [
        [("Esc","ESC",1.1),("F1","F1",1),("F2","F2",1),("F3","F3",1),("F4","F4",1),("F5","F5",1),("F6","F6",1),("F7","F7",1),("F8","F8",1),("F9","F9",1),("F10","F10",1),("F11","F11",1),("F12","F12",1)],
        [("`","TILDE",1),("1","1",1),("2","2",1),("3","3",1),("4","4",1),("5","5",1),("6","6",1),("7","7",1),("8","8",1),("9","9",1),("0","0",1),("-","MINUS",1),("=","EQUAL",1),("⌫","BACK",1.5)],
        [("Tab","TAB",1.4),("Q","Q",1),("W","W",1),("E","E",1),("R","R",1),("T","T",1),("Y","Y",1),("U","U",1),("I","I",1),("O","O",1),("P","P",1),("[","LBRACKET",1),("]","RBRACKET",1),("\\","BSLASH",1.1)],
        [("Caps","CAPS",1.6),("A","A",1),("S","S",1),("D","D",1),("F","F",1),("G","G",1),("H","H",1),("J","J",1),("K","K",1),("L","L",1),(";","SEMI",1),("'","QUOTE",1),("Enter","ENTER",1.9)],
        [("Shift","LSHIFT",2.1),("Z","Z",1),("X","X",1),("C","C",1),("V","V",1),("B","B",1),("N","N",1),("M","M",1),(",","COMMA",1),(".","PERIOD",1),("/","SLASH",1),("RShift","RSHIFT",2.1)],
        [("Ctrl","LCTRL",1.3),("Win","WIN",1.2),("Alt","LALT",1.2),("Space","SPACE",5.5),("RAlt","RALT",1.2),("Menu","MENU",1.2),("RCtrl","RCTRL",1.3)]
    ]

    public var body: some View {
        ZStack {
            NovaTheme.canvasColor(dark: true).ignoresSafeArea()
            VStack(spacing: 10) {
                HStack {
                    Text("添加虚拟按键 / 轮盘 / 功能夹")
                        .font(.headline.weight(.bold))
                        .foregroundColor(NovaTheme.champagneGoldBright)
                    Spacer()
                    Picker("", selection: $tab) {
                        Text("主键盘").tag(0)
                        Text("鼠标与轮盘").tag(1)
                        Text("功能键与功能夹").tag(2)
                    }
                    .pickerStyle(.segmented)
                    .frame(maxWidth: 320)
                    Spacer()
                    Button("关闭") { dismiss() }
                        .font(.caption.weight(.bold))
                        .foregroundColor(NovaTheme.champagneGoldBright)
                        .padding(.horizontal, 13).padding(.vertical, 6.5)
                        .background(Capsule().fill(NovaTheme.accentSoft(dark: true)))
                }
                .padding(.horizontal, 14)
                .padding(.top, 10)

                if tab == 0 {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(alignment: .top, spacing: 10) {
                            VStack(spacing: 5) {
                                ForEach(0..<qwertyRows.count, id: \.self) { r in
                                    HStack(spacing: 4) {
                                        ForEach(qwertyRows[r], id: \.1) { key in
                                            Button {
                                                addAndDismiss(ControlItem(type: VirtualControlType.key, label: key.0, action: key.1, xPct: 0.5, yPct: 0.5, widthDp: 50, heightDp: 44, round: key.0.count == 1))
                                            } label: {
                                                Text(key.0)
                                                    .font(.system(size: 11, weight: .bold))
                                                    .foregroundColor(NovaTheme.textPrimary(dark: true))
                                                    .frame(minWidth: 32 * key.2, maxWidth: .infinity)
                                                    .frame(height: 36)
                                                    .background(
                                                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                                                            .fill(NovaTheme.surfaceColor(dark: true))
                                                            .overlay(RoundedRectangle(cornerRadius: 8, style: .continuous).stroke(NovaTheme.borderColor(dark: true), lineWidth: 0.7))
                                                    )
                                            }
                                            .buttonStyle(NovaSpringButtonStyle(scale: 0.94))
                                        }
                                    }
                                }
                            }
                            .frame(minWidth: 500)

                            // Right Control / Numpad cluster
                            VStack(spacing: 6) {
                                Picker("", selection: $rightPadNumpad) {
                                    Text("控制键").tag(false)
                                    Text("数字键").tag(true)
                                }
                                .pickerStyle(.segmented)

                                if !rightPadNumpad {
                                    gridButtons([("Prt","PRTSC"),("Scr","SCROLL"),("Pau","PAUSE"),("Ins","INS"),("Hom","HOME"),("PgU","PGUP"),("Del","DEL"),("End","END"),("PgD","PGDN"),("←","LEFT"),("↑","UP"),("→","RIGHT"),("",""),("↓","DOWN"),("","")], cols: 3)
                                } else {
                                    gridButtons([("Num","NUMLOCK"),("/","NUM_DIV"),("*","NUM_MUL"),("7","NUM7"),("8","NUM8"),("9","NUM9"),("4","NUM4"),("5","NUM5"),("6","NUM6"),("1","NUM1"),("2","NUM2"),("3","NUM3"),("0","NUM0"),(".","NUM_DOT"),("+","NUM_ADD")], cols: 3)
                                }
                            }
                            .frame(width: 162)
                        }
                        .padding(.horizontal, 12)
                    }
                } else if tab == 1 {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 12) {
                            Text("鼠标按键（默认开启边按边瞄）").font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)
                            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4), spacing: 8) {
                                ForEach([("左键","MOUSE_L"),("双击左键","MOUSE_L_DBL"),("右键","MOUSE_R"),("中键","MOUSE_M"),("侧键 X1","MOUSE_X1"),("侧键 X2","MOUSE_X2"),("滚轮↑","WHEEL_UP"),("滚轮↓","WHEEL_DOWN")], id: \.1) { m in
                                    studioTile(m.0, accent: NovaTheme.kineticCyan) {
                                        addAndDismiss(ControlItem(type: VirtualControlType.mouse, label: m.0, action: m.1, xPct: 0.5, yPct: 0.5, widthDp: 60, heightDp: 60, color: 0xCC1E2634, round: true, aimOnDrag: true))
                                    }
                                }
                            }
                            Text("虚拟轮盘 / 视角区 / 滚条").font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)
                            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 3), spacing: 8) {
                                studioTile("🕹 WASD 轮盘", accent: NovaTheme.champagneGold) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.wasd, label: "WASD", action: "WASD", xPct: 0.16, yPct: 0.70, widthDp: 148, heightDp: 148, color: 0x99141923, round: true, sprintLock: true))
                                }
                                studioTile("🕹 方向键轮盘", accent: NovaTheme.champagneGold) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.wasd, label: "方向键", action: "ARROWS", xPct: 0.16, yPct: 0.70, widthDp: 148, heightDp: 148, color: 0x99141923, round: true))
                                }
                                studioTile("↕ 滚轮滑条", accent: NovaTheme.kineticCyan) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.scrollBar, label: "滚轮", action: "SCROLL", xPct: 0.94, yPct: 0.45, widthDp: 38, heightDp: 130, color: 0xAA1E2634))
                                }
                                studioTile("🎥 视角滑动区", accent: NovaTheme.kineticCyan) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.lookPad, label: "视角滑动区", action: "CAMERA_MOUSE", xPct: 0.72, yPct: 0.50, widthDp: 240, heightDp: 170, color: 0x2214B8A6))
                                }
                            }
                        }
                        .padding(14)
                    }
                } else {
                    ScrollView {
                        VStack(alignment: .leading, spacing: 12) {
                            Text("功能夹与宏按键").font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)
                            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4), spacing: 8) {
                                studioTile("☸ 轮盘功能夹", accent: NovaTheme.champagneGold) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.wheelFolder, label: "轮盘夹", action: "WHEEL", xPct: 0.10, yPct: 0.30, widthDp: 56, heightDp: 56, color: 0xCC2563EB, round: true, subItems: [
                                        FolderSubItem(label: "地图 M", action: "M"), FolderSubItem(label: "背包 B", action: "B"),
                                        FolderSubItem(label: "任务 J", action: "J"), FolderSubItem(label: "菜单", action: "ESC")
                                    ]))
                                }
                                studioTile("☰ 列表功能夹", accent: NovaTheme.champagneGold) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.listFolder, label: "列表夹", action: "LIST", xPct: 0.10, yPct: 0.30, widthDp: 68, heightDp: 38, color: 0xCC2563EB, subItems: [
                                        FolderSubItem(label: "F1", action: "F1"), FolderSubItem(label: "F2", action: "F2"),
                                        FolderSubItem(label: "F3", action: "F3"), FolderSubItem(label: "F4", action: "F4")
                                    ]))
                                }
                                studioTile("⚡ 宏按键", accent: NovaTheme.violet) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.macro, label: "⚡连招宏", action: "E,WAIT:150,Q", xPct: 0.78, yPct: 0.45, widthDp: 66, heightDp: 38, color: 0xCC6D28D9, macroSteps: [
                                        MacroStep(kind: "CLICK", token: "E", label: "E", ms: 70),
                                        MacroStep(kind: "WAIT", ms: 150),
                                        MacroStep(kind: "CLICK", token: "Q", label: "Q", ms: 80)
                                    ]))
                                }
                                studioTile("🎯 屏幕定点点击", accent: NovaTheme.kineticCyan) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.screenTap, label: "定点", action: "MOUSE_L", xPct: 0.5, yPct: 0.5, widthDp: 50, heightDp: 50, color: 0xCC0D9488, round: true))
                                }
                            }
                            Text("系统功能键").font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)
                            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 5), spacing: 8) {
                                studioTile("👁 一键隐藏", accent: NovaTheme.textSecondary(dark: true)) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.funcKey, label: "隐键", action: VirtualControlType.funcHideAll, xPct: 0.16, yPct: 0.22, widthDp: 46, heightDp: 34, color: 0x991E2634))
                                }
                                studioTile("🔍 放大镜(2x)", accent: NovaTheme.kineticCyan) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.funcKey, label: "🔍放大", action: VirtualControlType.funcMagnifier, xPct: 0.22, yPct: 0.55, widthDp: 60, heightDp: 36, color: 0xCC0D9488))
                                }
                                studioTile("🖱 右键模式", accent: NovaTheme.champagneGold) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.funcKey, label: "右键模式", action: VirtualControlType.funcRightClick, xPct: 0.10, yPct: 0.55, widthDp: 68, heightDp: 36, color: 0xCC0284C7, toggleMode: true))
                                }
                                studioTile("⌨ 键盘输入", accent: NovaTheme.textSecondary(dark: true)) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.funcKey, label: "⌨输入法", action: VirtualControlType.funcKeyboard, xPct: 0.30, yPct: 0.55, widthDp: 62, heightDp: 36))
                                }
                                studioTile("⇄ Alt+Tab", accent: NovaTheme.kineticCyan) {
                                    addAndDismiss(ControlItem(type: VirtualControlType.combo, label: "切窗", action: "ALT,TAB", xPct: 0.5, yPct: 0.5, widthDp: 58, heightDp: 38, color: 0xCC0F766E))
                                }
                            }
                        }
                        .padding(14)
                    }
                }
                Spacer(minLength: 4)
            }
        }
        .preferredColorScheme(.dark)
    }

    private func gridButtons(_ keys: [(String, String)], cols: Int) -> some View {
        LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: cols), spacing: 4) {
            ForEach(0..<keys.count, id: \.self) { i in
                if keys[i].1.isEmpty {
                    Color.clear.frame(height: 32)
                } else {
                    Button {
                        addAndDismiss(ControlItem(type: VirtualControlType.key, label: keys[i].0, action: keys[i].1, xPct: 0.5, yPct: 0.5, widthDp: 50, heightDp: 42))
                    } label: {
                        Text(keys[i].0)
                            .font(.system(size: 10.5, weight: .bold))
                            .foregroundColor(NovaTheme.textPrimary(dark: true))
                            .frame(maxWidth: .infinity).frame(height: 32)
                            .background(
                                RoundedRectangle(cornerRadius: 7, style: .continuous)
                                    .fill(NovaTheme.surfaceColor(dark: true))
                                    .overlay(RoundedRectangle(cornerRadius: 7, style: .continuous).stroke(NovaTheme.borderColor(dark: true), lineWidth: 0.7))
                            )
                    }
                    .buttonStyle(NovaSpringButtonStyle(scale: 0.94))
                }
            }
        }
    }

    private func studioTile(_ title: String, accent: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title)
                .font(.caption.weight(.bold))
                .foregroundColor(NovaTheme.textPrimary(dark: true))
                .frame(maxWidth: .infinity)
                .padding(.vertical, 13)
                .background(
                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                        .fill(NovaTheme.surfaceColor(dark: true))
                        .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).stroke(accent.opacity(0.45), lineWidth: 1.0))
                )
        }
        .buttonStyle(NovaSpringButtonStyle(scale: 0.95))
    }

    private func addAndDismiss(_ item: ControlItem) {
        onAddItem(item)
        dismiss()
    }
}

// MARK: - 3. Simultaneous Combo Builder (+ 组合键)

public struct ComboBuilderSheet: View {
    @Environment(\.dismiss) private var dismiss
    let onSave: (ControlItem) -> Void
    @State private var slots: [(String, String)] = []

    private let quickTokens: [(String, String)] = [
        ("Ctrl","CTRL"),("Alt","ALT"),("Shift","SHIFT"),("Win","WIN"),
        ("左键","MOUSE_L"),("右键","MOUSE_R"),("中键","MOUSE_M"),("Tab","TAB"),
        ("Esc","ESC"),("Space","SPACE"),("Enter","ENTER"),("Del","DEL"),
        ("C","C"),("V","V"),("Z","Z"),("X","X"),("A","A"),("D","D"),
        ("Q","Q"),("E","E"),("R","R"),("F","F"),("1","1"),("2","2")
    ]

    public var body: some View {
        ZStack {
            NovaTheme.canvasColor(dark: true).ignoresSafeArea()
            VStack(spacing: 12) {
                HStack {
                    Button("关闭") { dismiss() }
                        .foregroundColor(NovaTheme.textSecondary(dark: true))
                    Spacer()
                    Text("添加 2~4 个按键作为同时触发组合键")
                        .font(.subheadline.bold())
                        .foregroundColor(NovaTheme.champagneGoldBright)
                    Spacer()
                    Button("清空") { slots.removeAll() }
                        .foregroundColor(NovaTheme.amber)
                    Button {
                        let lbl = slots.map(\.0).joined(separator: "+")
                        let act = slots.map(\.1).joined(separator: ",")
                        onSave(ControlItem(type: VirtualControlType.combo, label: lbl, action: act, xPct: 0.5, yPct: 0.5, widthDp: 68, heightDp: 42, color: 0xCC2563EB))
                        dismiss()
                    } label: {
                        Text("保存")
                            .font(.caption.bold())
                            .foregroundColor(slots.count >= 2 ? NovaTheme.onAccentText(dark: true) : NovaTheme.textSecondary(dark: true))
                            .padding(.horizontal, 14).padding(.vertical, 6.5)
                            .background(Capsule().fill(slots.count >= 2 ? AnyShapeStyle(NovaTheme.primaryGradient) : AnyShapeStyle(NovaTheme.surfaceColor(dark: true))))
                    }
                    .disabled(slots.count < 2)
                }
                .padding(.horizontal, 14).padding(.top, 10)

                HStack(spacing: 8) {
                    ForEach(0..<4, id: \.self) { i in
                        if i > 0 { Text("+").foregroundColor(NovaTheme.champagneGold).bold() }
                        if i < slots.count {
                            Button { slots.remove(at: i) } label: {
                                Text("\(slots[i].0) ✕")
                                    .font(.caption.bold())
                                    .foregroundColor(NovaTheme.onAccentText(dark: true))
                                    .padding(.horizontal, 12).padding(.vertical, 8)
                                    .background(RoundedRectangle(cornerRadius: 10).fill(NovaTheme.primaryGradient))
                            }
                            .buttonStyle(NovaSpringButtonStyle())
                        } else {
                            Text(i == slots.count ? "请添加" : "空槽")
                                .font(.caption)
                                .foregroundColor(i == slots.count ? NovaTheme.kineticCyan : NovaTheme.textSecondary(dark: true))
                                .padding(.horizontal, 12).padding(.vertical, 8)
                                .background(RoundedRectangle(cornerRadius: 10).stroke(i == slots.count ? NovaTheme.kineticCyan : NovaTheme.borderColor(dark: true), style: StrokeStyle(lineWidth: 1.2, dash: [4])))
                        }
                    }
                }

                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 6), count: 8), spacing: 6) {
                    ForEach(quickTokens, id: \.1) { tk in
                        Button {
                            if slots.count < 4 { slots.append(tk) }
                        } label: {
                            Text(tk.0)
                                .font(.caption.bold())
                                .foregroundColor(NovaTheme.textPrimary(dark: true))
                                .frame(maxWidth: .infinity).frame(height: 36)
                                .background(
                                    RoundedRectangle(cornerRadius: 9, style: .continuous)
                                        .fill(NovaTheme.surfaceColor(dark: true))
                                        .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).stroke(NovaTheme.borderColor(dark: true), lineWidth: 0.8))
                                )
                        }
                        .buttonStyle(NovaSpringButtonStyle(scale: 0.94))
                    }
                }
                .padding(.horizontal, 14)
                Spacer()
            }
        }
        .preferredColorScheme(.dark)
    }
}

// MARK: - 4. 3D Camera Control Config Sheet (◎ 3D视角控制)

public struct Cam3dConfigSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Binding var cam3d: Cam3dConfig

    public var body: some View {
        NavigationStack {
            Form {
                Section {
                    Toggle("◎ 开启 3D 视角控制", isOn: $cam3d.enabled)
                }
                Section("基础设置") {
                    Picker("触发方式", selection: $cam3d.triggerMode) {
                        Text("跟随鼠标移动").tag(0)
                        Text("左键按住拖拽").tag(1)
                        Text("右键按住拖拽").tag(2)
                        Text("中键按住拖拽").tag(3)
                    }
                    Picker("滑动区域", selection: $cam3d.region) {
                        Text("全屏滑动转视角").tag(0)
                        Text("仅右半屏转视角").tag(1)
                    }
                    VStack(alignment: .leading) {
                        Text(String(format: "横向灵敏度 (X)：%.1fx", cam3d.sensX))
                        Slider(value: Binding(get: { Double(cam3d.sensX) }, set: { cam3d.sensX = Float($0) }), in: 0.2...3.5, step: 0.1)
                    }
                    VStack(alignment: .leading) {
                        Text(String(format: "纵向灵敏度 (Y)：%.1fx", cam3d.sensY))
                        Slider(value: Binding(get: { Double(cam3d.sensY) }, set: { cam3d.sensY = Float($0) }), in: 0.2...3.5, step: 0.1)
                    }
                }
                Section("智能光标联动（M7KR 实时探测）") {
                    Toggle("呼出游戏鼠标时自动隐藏虚拟按键", isOn: $cam3d.autoHideKeys)
                    Toggle("锁视角时禁用背景点击触发左键", isOn: $cam3d.disableBgClick)
                }
            }
            .tint(NovaTheme.champagneGold)
            .navigationTitle("3D 视角控制")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarTrailing) {
                    Button("完成") { dismiss() }
                        .foregroundColor(NovaTheme.champagneGoldBright)
                }
            }
        }
        .preferredColorScheme(.dark)
    }
}

// MARK: - 5. Visual Macro Step Builder (With 4 Popular Game Templates)

public struct MacroBuilderSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State var item: ControlItem
    let onSave: (ControlItem) -> Void
    @State private var newToken = "E"

    public init(item: ControlItem, onSave: @escaping (ControlItem) -> Void) {
        self._item = State(initialValue: item)
        self.onSave = onSave
    }

    private var stepsBinding: [MacroStep] { item.macroSteps ?? [] }

    public var body: some View {
        NavigationStack {
            HStack(spacing: 12) {
                // Left: Name + Loop Mode + Steps List
                VStack(alignment: .leading, spacing: 10) {
                    HStack {
                        TextField("宏名称", text: $item.label)
                            .textFieldStyle(.roundedBorder)
                        Picker("循环", selection: $item.macroLoopMode) {
                            Text("单次").tag(0)
                            Text("长按循环").tag(1)
                            Text("开关循环").tag(2)
                        }
                        .pickerStyle(.segmented)
                        .frame(maxWidth: 220)
                    }

                    List {
                        ForEach(Array(stepsBinding.enumerated()), id: \.offset) { idx, st in
                            HStack(spacing: 8) {
                                Text("\(idx + 1).").font(.caption.monospaced()).foregroundColor(NovaTheme.champagneGold)
                                Button(st.kind == "WAIT" ? "⏱ 停顿" : (st.kind == "DOWN" ? "⬇ 按下" : (st.kind == "UP" ? "⬆ 松开" : "◉ 点击"))) {
                                    if st.kind != "WAIT" {
                                        var arr = stepsBinding
                                        arr[idx].kind = (st.kind == "CLICK") ? "DOWN" : (st.kind == "DOWN" ? "UP" : "CLICK")
                                        item.macroSteps = arr
                                    }
                                }
                                .buttonStyle(.bordered)
                                .controlSize(.mini)

                                Text(st.kind == "WAIT" ? "\(st.ms)ms" : "\(st.label) (\(st.ms)ms)")
                                    .font(.caption.bold())
                                Spacer()
                                Button("-50") { adjustMs(idx, -50) }.buttonStyle(.bordered).controlSize(.mini)
                                Button("+50") { adjustMs(idx, 50) }.buttonStyle(.bordered).controlSize(.mini)
                                Button {
                                    var arr = stepsBinding; arr.remove(at: idx); item.macroSteps = arr
                                } label: { Image(systemName: "trash").foregroundColor(NovaTheme.crimson) }
                                .buttonStyle(.plain)
                            }
                        }
                    }
                    .listStyle(.plain)
                }

                // Right: Quick Adds + 4 Popular Templates
                ScrollView {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("添加按键步骤").font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)
                        HStack {
                            TextField("键名(如 E/MOUSE_L)", text: $newToken)
                                .textFieldStyle(.roundedBorder)
                                .textInputAutocapitalization(.characters)
                            Button("+ 添加") {
                                var arr = stepsBinding
                                let t = newToken.trimmingCharacters(in: .whitespaces).uppercased()
                                if !t.isEmpty { arr.append(MacroStep(kind: "CLICK", token: t, label: t, ms: 70)); item.macroSteps = arr }
                            }.buttonStyle(.borderedProminent)
                        }

                        Text("快捷延时").font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)
                        HStack(spacing: 6) {
                            ForEach([50, 100, 200, 500], id: \.self) { ms in
                                Button("+\(ms)ms") {
                                    var arr = stepsBinding; arr.append(MacroStep(kind: "WAIT", ms: ms)); item.macroSteps = arr
                                }.buttonStyle(.bordered).controlSize(.small)
                            }
                        }

                        Divider()
                        Text("热门游戏一键模板").font(.caption.bold()).foregroundColor(NovaTheme.champagneGold)
                        templateBtn("⚡ 原神切2号开大") {
                            item.label = "⚡切2开大"; item.macroLoopMode = 0
                            item.macroSteps = [MacroStep(kind: "CLICK", token: "2", label: "切2", ms: 60), MacroStep(kind: "WAIT", ms: 180), MacroStep(kind: "CLICK", token: "Q", label: "大招Q", ms: 80)]
                        }
                        templateBtn("⚔ 永劫一键升龙") {
                            item.label = "⚔升龙"; item.macroLoopMode = 0
                            item.macroSteps = [MacroStep(kind: "DOWN", token: "C", label: "蹲C", ms: 30), MacroStep(kind: "WAIT", ms: 40), MacroStep(kind: "CLICK", token: "MOUSE_R", label: "右键", ms: 90), MacroStep(kind: "UP", token: "C", label: "松C", ms: 30)]
                        }
                        templateBtn("🎯 FPS 瞬镜射击") {
                            item.label = "🎯瞬镜"; item.macroLoopMode = 0
                            item.macroSteps = [MacroStep(kind: "DOWN", token: "MOUSE_R", label: "开镜", ms: 30), MacroStep(kind: "WAIT", ms: 60), MacroStep(kind: "CLICK", token: "MOUSE_L", label: "开火", ms: 70), MacroStep(kind: "UP", token: "MOUSE_R", label: "关镜", ms: 30)]
                        }
                        templateBtn("🔁 左键自动连点") {
                            item.label = "🔁连点"; item.macroLoopMode = 1
                            item.macroSteps = [MacroStep(kind: "CLICK", token: "MOUSE_L", label: "左键", ms: 50), MacroStep(kind: "WAIT", ms: 80)]
                        }
                    }
                    .padding(8)
                }
                .frame(width: 240)
            }
            .padding(12)
            .tint(NovaTheme.champagneGold)
            .navigationTitle("可视化宏编排")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) { Button("取消") { dismiss() } }
                ToolbarItem(placement: .topBarTrailing) {
                    Button("保存宏") { onSave(item); dismiss() }
                        .bold()
                        .foregroundColor(NovaTheme.champagneGoldBright)
                }
            }
        }
        .preferredColorScheme(.dark)
    }

    private func adjustMs(_ idx: Int, _ delta: Int) {
        var arr = stepsBinding
        arr[idx].ms = max(20, min(3000, arr[idx].ms + delta))
        item.macroSteps = arr
    }

    private func templateBtn(_ title: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(.caption.bold()).frame(maxWidth: .infinity)
        }
        .buttonStyle(.bordered)
    }
}

// MARK: - 6. Right-Docked Single-Button Property Inspector (360pt)

public struct ButtonPropertyInspectorView: View {
    @Binding var item: ControlItem
    let onDuplicate: () -> Void
    let onDelete: () -> Void
    let onOpenMacroEditor: () -> Void
    let onClose: () -> Void

    private let palette: [UInt32] = [0xCC1E293B, 0xCC0D9488, 0xCC2563EB, 0xCC7C3AED, 0xCCB91C1C, 0xCCD97706, 0xCC15803D, 0xCC0F172A]

    private var isButtonLike: Bool {
        [VirtualControlType.key, VirtualControlType.mouse, VirtualControlType.combo, VirtualControlType.gpBtn, VirtualControlType.screenTap].contains(item.type)
    }

    public var body: some View {
        HStack {
            Color.black.opacity(0.45)
                .ignoresSafeArea()
                .onTapGesture(perform: onClose)

            VStack(spacing: 0) {
                HStack {
                    Text("按键属性 · \(item.type)")
                        .font(.subheadline.bold())
                        .foregroundColor(NovaTheme.champagneGoldBright)
                    Spacer()
                    Button("完成", action: onClose)
                        .font(.caption.bold())
                        .foregroundColor(NovaTheme.onAccentText(dark: true))
                        .padding(.horizontal, 12).padding(.vertical, 5)
                        .background(Capsule().fill(NovaTheme.primaryGradient))
                }
                .padding(.horizontal, 14).padding(.vertical, 10)
                .background(NovaTheme.subSurfaceColor(dark: true))

                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        // Display Label + Action
                        VStack(alignment: .leading, spacing: 6) {
                            Text("显示名称 / 绑定键值").font(.caption).foregroundColor(NovaTheme.textSecondary(dark: true))
                            HStack {
                                TextField("按键名", text: $item.label)
                                    .textFieldStyle(.roundedBorder)
                                if item.type == VirtualControlType.macro {
                                    Button("编排宏步骤", action: onOpenMacroEditor)
                                        .buttonStyle(.borderedProminent)
                                        .tint(NovaTheme.violet)
                                        .controlSize(.small)
                                } else if item.type == VirtualControlType.key || item.type == VirtualControlType.mouse {
                                    TextField("键值", text: $item.action)
                                        .textFieldStyle(.roundedBorder)
                                        .frame(width: 90)
                                        .textInputAutocapitalization(.characters)
                                }
                            }
                        }

                        // Scale
                        VStack(alignment: .leading, spacing: 4) {
                            Text("单独缩放：\(Int(item.scale * 100))%").font(.caption).foregroundColor(.white)
                            Slider(value: Binding(get: { Double(item.scale) }, set: { item.scale = Float($0) }), in: 0.5...2.2, step: 0.05)
                                .tint(NovaTheme.champagneGold)
                        }

                        // Opacity + Quick Presets (0% Invisible!)
                        VStack(alignment: .leading, spacing: 6) {
                            Text("单独透明度：\(Int(item.opacity * 100))%\(item.isInvisibleInPlay ? "（实战完全隐形）" : "")").font(.caption).foregroundColor(.white)
                            Slider(value: Binding(get: { Double(item.opacity) }, set: { item.opacity = Float($0) }), in: 0.0...1.0, step: 0.05)
                                .tint(NovaTheme.kineticCyan)
                            HStack(spacing: 6) {
                                ForEach([(0.0, "隐形 0%"), (0.25, "25%"), (0.5, "50%"), (1.0, "100%")], id: \.0) { p in
                                    let on = abs(Double(item.opacity) - p.0) < 0.04
                                    Button(p.1) { item.opacity = Float(p.0) }
                                        .font(.caption2.bold())
                                        .foregroundColor(on ? NovaTheme.onAccentText(dark: true) : .white)
                                        .padding(.horizontal, 9).padding(.vertical, 4.5)
                                        .background(Capsule().fill(on ? AnyShapeStyle(NovaTheme.primaryGradient) : AnyShapeStyle(Color.white.opacity(0.10))))
                                }
                            }
                        }

                        if isButtonLike {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("触发方式").font(.caption).foregroundColor(NovaTheme.textSecondary(dark: true))
                                Picker("", selection: Binding(get: { item.triggerMode }, set: { item.triggerMode = $0; item.toggleMode = ($0 == 1) })) {
                                    Text("按住").tag(0)
                                    Text("锁定").tag(1)
                                    Text("连发").tag(2)
                                    Text("抬起").tag(3)
                                }
                                .pickerStyle(.segmented)

                                if item.triggerMode == VirtualControlType.triggerRapidFire {
                                    Text("连发频率：\(item.rapidRateHz) 次/秒").font(.caption).foregroundColor(.white)
                                    Slider(value: Binding(get: { Double(item.rapidRateHz) }, set: { item.rapidRateHz = Int($0) }), in: 2...20, step: 1)
                                        .tint(NovaTheme.champagneGold)
                                }

                                Toggle("按住移动鼠标视角（边按边瞄准）", isOn: $item.aimOnDrag)
                                    .font(.caption).foregroundColor(.white)
                            }
                        }

                        if item.type == VirtualControlType.wasd {
                            Toggle("上推轮盘边缘自动疾跑 (Shift)", isOn: $item.sprintLock).font(.caption).foregroundColor(.white)
                            Toggle("动态摇杆中心（随手指落点定位）", isOn: $item.dynamicStick).font(.caption).foregroundColor(.white)
                            Toggle("绑定方向键 (↑↓←→ 替代 WASD)", isOn: Binding(
                                get: { item.action.caseInsensitiveCompare("ARROWS") == .orderedSame },
                                set: { item.action = $0 ? "ARROWS" : "WASD" }
                            )).font(.caption).foregroundColor(.white)
                        }

                        if isButtonLike || item.type == VirtualControlType.lookPad || item.type == VirtualControlType.scrollBar {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(String(format: "拖拽/滚动灵敏度：%.1fx", item.sensitivity)).font(.caption).foregroundColor(.white)
                                Slider(value: Binding(get: { Double(item.sensitivity) }, set: { item.sensitivity = Float($0) }), in: 0.4...3.5, step: 0.1)
                                    .tint(NovaTheme.champagneGold)
                            }
                        }

                        Toggle("圆形外观", isOn: $item.round).font(.caption).foregroundColor(.white)

                        // 8 Color Swatches
                        HStack(spacing: 8) {
                            ForEach(palette, id: \.self) { c in
                                Circle()
                                    .fill(NovaTheme.color(fromArgb: c))
                                    .frame(width: 26, height: 26)
                                    .overlay(Circle().stroke(NovaTheme.champagneGoldBright, lineWidth: item.colorUInt32 == c ? 2.5 : 0))
                                    .onTapGesture { item.color = Int32(bitPattern: c) }
                            }
                        }

                        // 1% Precision Nudge
                        VStack(alignment: .leading, spacing: 6) {
                            Text("位置微调 (1%)").font(.caption).foregroundColor(NovaTheme.textSecondary(dark: true))
                            HStack(spacing: 8) {
                                Button("← 左") { item.xPct = max(0.02, item.xPct - 0.01) }.buttonStyle(.bordered)
                                Button("→ 右") { item.xPct = min(0.98, item.xPct + 0.01) }.buttonStyle(.bordered)
                                Button("↑ 上") { item.yPct = max(0.04, item.yPct - 0.01) }.buttonStyle(.bordered)
                                Button("↓ 下") { item.yPct = min(0.96, item.yPct + 0.01) }.buttonStyle(.bordered)
                            }
                            .controlSize(.small)
                        }

                        HStack(spacing: 10) {
                            Button("❐ 复制按键", action: onDuplicate)
                                .buttonStyle(.bordered)
                                .frame(maxWidth: .infinity)
                            Button("🗑 删除按键", role: .destructive, action: onDelete)
                                .buttonStyle(.borderedProminent)
                                .tint(NovaTheme.crimson)
                                .frame(maxWidth: .infinity)
                        }
                    }
                    .padding(14)
                }
            }
            .tint(NovaTheme.champagneGold)
            .frame(maxWidth: 348)
            .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
            .liquidGlassCard(cornerRadius: 20, isNavBar: true, forceDark: true)
            .padding(.vertical, 8)
            .padding(.trailing, 8)
        }
        .zIndex(70)
    }
}
