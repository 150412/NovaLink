; NovaLink v1.0.5 Windows Standard Installer Script (Inno Setup 6)

#define MyAppName "NovaLink"
#define MyAppShortName "NovaLink"
#ifndef MyAppVersion
  #define MyAppVersion "1.0.6"
#endif
#ifndef MyAppVersionNumeric
  #define MyAppVersionNumeric "1.0.6.0"
#endif
#define MyAppPublisher "NovaLink"
#define MyAppURL "https://github.com/150412/NovaLink"
#define MyAppExeName "MoonShineLink.exe"

[Setup]
AppId={{A7E9C4B2-5D31-4E8A-9F2C-1007B4E2D9A1}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppVerName={#MyAppName} {#MyAppVersion}
AppPublisher={#MyAppPublisher}
AppPublisherURL={#MyAppURL}
AppSupportURL={#MyAppURL}
AppUpdatesURL={#MyAppURL}
DefaultDirName={autopf}\NovaLink
DefaultGroupName={#MyAppName}
AllowNoIcons=yes
PrivilegesRequired=admin
PrivilegesRequiredOverridesAllowed=dialog
OutputDir=..\dist
OutputBaseFilename=NovaLink-{#MyAppVersion}-Setup
SetupIconFile=..\Assets\app.ico
UninstallDisplayIcon={app}\{#MyAppExeName}
UninstallDisplayName={#MyAppName}
VersionInfoVersion={#MyAppVersionNumeric}
VersionInfoTextVersion={#MyAppVersion}
VersionInfoCompany={#MyAppPublisher}
VersionInfoProductName={#MyAppName}
VersionInfoProductVersion={#MyAppVersionNumeric}
VersionInfoProductTextVersion={#MyAppVersion}
VersionInfoDescription={#MyAppName} Windows 安装程序
WizardStyle=modern
WizardImageFile=wizard-banner.bmp
WizardSmallImageFile=wizard-small.bmp
Compression=lzma2/fast
SolidCompression=yes
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
CloseApplications=force
CloseApplicationsFilter=MoonShineLink.exe
RestartApplications=no
DisableProgramGroupPage=auto

[Languages]
Name: "chinesesimp"; MessagesFile: "compiler:Default.isl"

[Messages]
SetupWindowTitle=%1 安装向导
SetupAppTitle=%1 安装程序
UninstallAppTitle=%1 卸载程序
UninstallAppFullTitle=%1 卸载向导
ButtonBack=< 上一步(&B)
ButtonNext=下一步(&N) >
ButtonInstall=立即安装(&I)
ButtonOK=确定
ButtonCancel=取消
ButtonYes=是(&Y)
ButtonYesToAll=全部是(&A)
ButtonNo=否(&N)
ButtonNoToAll=全部否(&O)
ButtonFinish=完成(&F)
ButtonBrowse=浏览(&R)...
ButtonWizardBrowse=浏览(&R)...
ButtonNewFolder=新建文件夹(&M)
WelcomeLabel1=欢迎使用 [name] 安装向导
WelcomeLabel2=本程序将在您的电脑上安装 [name/ver]（4K 120Hz HDR10 + 真彩 4:4:4 + 零 VPN 异地直连 + 48kHz 无损音频）。%n%n建议您在继续之前关闭其他应用程序。
ClickNext=点击「下一步」继续，或点击「取消」退出安装程序。
WizardSelectDir=选择安装位置
SelectDirDesc=您想将 [name] 安装到哪里？
SelectDirLabel3=安装程序将把 [name] 安装到以下文件夹。
SelectDirBrowseLabel=如要继续，请点击「下一步」。如要选择其他文件夹，请点击「浏览」。
DiskSpaceMBLabel=至少需要 [mb] MB 的可用磁盘空间。
WizardSelectTasks=选择附加任务
SelectTasksDesc=您希望安装程序执行哪些附加任务？
SelectTasksLabel2=请选择在安装 [name] 时要执行的附加任务，然后点击「下一步」。
WizardReady=准备安装
ReadyLabel1=安装程序现已准备好在您的电脑上安装 [name]。
ReadyLabel2a=点击「安装」继续此安装程序，或点击「上一步」查看或更改任何设置。
ReadyMemoDir=目标位置：
ReadyMemoGroup=开始菜单文件夹：
ReadyMemoTasks=附加任务：
WizardInstalling=正在安装
InstallingLabel=正在您的电脑上安装 [name]，请稍候...
FinishedHeadingLabel=正在完成 [name] 安装向导
FinishedLabelNoIcons=安装程序已在您的电脑上安装 [name]。
FinishedLabel=安装程序已在您的电脑上安装 [name]。您可以通过点击桌面或开始菜单快捷方式运行此应用程序。
ClickFinish=点击「完成」退出安装程序。
RunEntryShellExec=运行 %1
StatusExtractFiles=正在释放核心程序文件...
StatusCreateIcons=正在创建快捷方式...
StatusCreateIniEntries=正在写入配置...
StatusCreateRegistryEntries=正在写入系统注册表...
StatusRunProgram=正在完成安装配置...
ConfirmUninstall=您确定要彻底卸载 %1 及其所有组件吗？
UninstalledAll=%1 已成功从您的电脑上卸载。
ExitSetupTitle=退出安装程序
ExitSetupMessage=安装尚未完成。如果现在退出，将不会安装此程序。%n%n您确定要退出安装程序吗？

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式（NovaLink）"; GroupDescription: "快捷方式与启动："
Name: "autostart"; Description: "开机自动启动 NovaLink（后台静默守护）"; GroupDescription: "快捷方式与启动："; Flags: unchecked
Name: "firewall"; Description: "自动放行 Windows 防火墙端口（推荐，确保局域网与异地直连畅通）"; GroupDescription: "网络配置："

[Files]
Source: "..\publish-installer\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs
Source: "..\Assets\app.ico"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{group}\{#MyAppShortName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\app.ico"; Comment: "NovaLink v{#MyAppVersion} - 2K 120Hz Low-Latency Remote Desktop"
Name: "{group}\Uninstall {#MyAppShortName}"; Filename: "{uninstallexe}"
Name: "{autodesktop}\{#MyAppShortName}"; Filename: "{app}\{#MyAppExeName}"; IconFilename: "{app}\app.ico"; Comment: "NovaLink v{#MyAppVersion} - 2K 120Hz Low-Latency Remote Desktop"; Tasks: desktopicon

[Registry]
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueType: string; ValueName: "NovaLink"; ValueData: """{app}\{#MyAppExeName}"" --tray"; Flags: uninsdeletevalue; Tasks: autostart; Check: not IsAdminInstallMode
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueName: "NovaLink"; Flags: deletevalue; Check: IsAdminInstallMode
Root: HKCU; Subkey: "Software\Microsoft\Windows\CurrentVersion\Run"; ValueName: "MoonShineLink"; Flags: deletevalue uninsdeletevalue
Root: HKLM; Subkey: "SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System"; ValueType: dword; ValueName: "SoftwareSASGeneration"; ValueData: "1"; Flags: uninsdeletevalue; Tasks: autostart; Check: IsAdminInstallMode

[Run]
Filename: "sc.exe"; Parameters: "stop NovaLinkService"; Flags: runhidden; Check: IsAdminInstallMode
Filename: "sc.exe"; Parameters: "delete NovaLinkService"; Flags: runhidden; Check: IsAdminInstallMode
Filename: "powershell.exe"; Parameters: "-NoProfile -Command ""for ($i=0; $i -lt 15; $i++) {{ if (-not (Get-Service -Name NovaLinkService -ErrorAction SilentlyContinue)) {{ break }}; Start-Sleep -Milliseconds 300 }}"""; Flags: runhidden; Tasks: autostart; Check: IsAdminInstallMode
Filename: "sc.exe"; Parameters: "create NovaLinkService binPath= ""\""{app}\{#MyAppExeName}\"" --service"" start= auto obj= LocalSystem DisplayName= ""NovaLink Pre-Login Guard Service"""; StatusMsg: "正在安装开机最高优先级锁屏守护服务..."; Flags: runhidden; Tasks: autostart; Check: IsAdminInstallMode
Filename: "sc.exe"; Parameters: "failure NovaLinkService reset= 0 actions= restart/3000/restart/5000/restart/10000"; Flags: runhidden; Tasks: autostart; Check: IsAdminInstallMode
Filename: "sc.exe"; Parameters: "start NovaLinkService"; Flags: runhidden; Tasks: autostart; Check: IsAdminInstallMode
Filename: "schtasks.exe"; Parameters: "/Delete /TN ""NovaLinkAutoStart"" /F"; Flags: runhidden; Check: IsAdminInstallMode
Filename: "schtasks.exe"; Parameters: "/Create /TN ""NovaLinkAutoStart"" /SC ONLOGON /RL HIGHEST /TR ""\""{app}\{#MyAppExeName}\"" --tray"" /F"; StatusMsg: "正在配置开机静默自启任务..."; Flags: runhidden; Tasks: autostart; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""MoonShineLink-UltraLink-v7-UDP"""; Flags: runhidden; Tasks: firewall; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""MoonShineLink-UltraLink-v7-TCP"""; Flags: runhidden; Tasks: firewall; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""NovaLink-UltraLink-UDP"""; Flags: runhidden; Tasks: firewall; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""NovaLink-UltraLink-TCP"""; Flags: runhidden; Tasks: firewall; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=all program=""{app}\{#MyAppExeName}"""; Flags: runhidden; Tasks: firewall; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""NovaLink-App-Allow"" dir=in action=allow program=""{app}\{#MyAppExeName}"" profile=any"; StatusMsg: "正在配置 Windows 防火墙程序放行规则..."; Flags: runhidden; Tasks: firewall; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""NovaLink-UltraLink-UDP"" dir=in action=allow protocol=UDP localport=47992,47996,47997 profile=any"; StatusMsg: "正在配置 Windows 防火墙放行规则 (UDP)..."; Flags: runhidden; Tasks: firewall; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall add rule name=""NovaLink-UltraLink-TCP"" dir=in action=allow protocol=TCP localport=47991,47995 profile=any"; StatusMsg: "正在配置 Windows 防火墙放行规则 (TCP)..."; Flags: runhidden; Tasks: firewall; Check: IsAdminInstallMode
Filename: "{app}\{#MyAppExeName}"; Description: "立即启动 {#MyAppName}"; Flags: nowait postinstall skipifsilent

[UninstallRun]
Filename: "sc.exe"; Parameters: "stop NovaLinkService"; Flags: runhidden; RunOnceId: "StopNovaLinkSvc"; Check: IsAdminInstallMode
Filename: "sc.exe"; Parameters: "delete NovaLinkService"; Flags: runhidden; RunOnceId: "DelNovaLinkSvc"; Check: IsAdminInstallMode
Filename: "schtasks.exe"; Parameters: "/Delete /TN ""NovaLinkAutoStart"" /F"; Flags: runhidden; RunOnceId: "DelAutoStartTask"; Check: IsAdminInstallMode
Filename: "taskkill"; Parameters: "/F /IM MoonShineLink.exe"; Flags: runhidden; RunOnceId: "KillNovaLinkOnUninstall"
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""NovaLink-App-Allow"""; Flags: runhidden; RunOnceId: "DelFwApp"; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""NovaLink-UltraLink-UDP"""; Flags: runhidden; RunOnceId: "DelFwUdp"; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""NovaLink-UltraLink-TCP"""; Flags: runhidden; RunOnceId: "DelFwTcp"; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""MoonShineLink-UltraLink-v7-UDP"""; Flags: runhidden; RunOnceId: "DelFwLegacyUdp"; Check: IsAdminInstallMode
Filename: "netsh"; Parameters: "advfirewall firewall delete rule name=""MoonShineLink-UltraLink-v7-TCP"""; Flags: runhidden; RunOnceId: "DelFwLegacyTcp"; Check: IsAdminInstallMode

[Code]
function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  ResultCode: Integer;
begin
  // Gracefully stop pre-login service and any running MoonShineLink / NovaLink instance before replacing files
  Exec('sc.exe', 'stop NovaLinkService', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Exec('taskkill.exe', '/F /IM MoonShineLink.exe', '', SW_HIDE, ewWaitUntilTerminated, ResultCode);
  Sleep(300);
  Result := '';
end;
