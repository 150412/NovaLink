using System.Diagnostics;
using System.Runtime.InteropServices;
using System.Text;
using System.Text.Json;

namespace MoonShineLink.Services;

/// <summary>
/// Win32 Desktop Switcher & SAS (Ctrl+Alt+Del) helper:
/// Allows a LocalSystem service-host running in the active console session to seamlessly capture
/// and inject mouse/keyboard/touch input onto the Windows Lock Screen (Winlogon), UAC Secure Desktop,
/// and normal User Desktop (Default) without disconnecting!
/// </summary>
public static class DesktopSwitcher
{
    private const uint DESKTOP_READOBJECTS = 0x0001;
    private const uint DESKTOP_CREATEWINDOW = 0x0002;
    private const uint DESKTOP_CREATEMENU = 0x0004;
    private const uint DESKTOP_HOOKCONTROL = 0x0008;
    private const uint DESKTOP_JOURNALRECORD = 0x0010;
    private const uint DESKTOP_JOURNALPLAYBACK = 0x0020;
    private const uint DESKTOP_ENUMERATE = 0x0040;
    private const uint DESKTOP_WRITEOBJECTS = 0x0080;
    private const uint DESKTOP_SWITCHDESKTOP = 0x0100;
    private const uint DESKTOP_ALL = DESKTOP_READOBJECTS | DESKTOP_CREATEWINDOW | DESKTOP_CREATEMENU
        | DESKTOP_HOOKCONTROL | DESKTOP_JOURNALRECORD | DESKTOP_JOURNALPLAYBACK
        | DESKTOP_ENUMERATE | DESKTOP_WRITEOBJECTS | DESKTOP_SWITCHDESKTOP;

    private const int UOI_NAME = 2;

    [ThreadStatic]
    private static string? _threadDesktopName;

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr OpenInputDesktop(uint dwFlags, bool fInherit, uint dwDesiredAccess);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr GetThreadDesktop(uint dwThreadId);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetThreadDesktop(IntPtr hDesktop);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool CloseDesktop(IntPtr hDesktop);

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool GetUserObjectInformationW(IntPtr hObj, int nIndex, byte[]? pvInfo, int nLength, out int lpnLengthNeeded);

    [DllImport("kernel32.dll")]
    private static extern uint GetCurrentThreadId();

    [DllImport("sas.dll", SetLastError = true)]
    private static extern void SendSAS([MarshalAs(UnmanagedType.Bool)] bool asUser);

    public static string GetDesktopName(IntPtr hDesk)
    {
        if (hDesk == IntPtr.Zero) return "";
        try
        {
            byte[] buf = new byte[256];
            if (GetUserObjectInformationW(hDesk, UOI_NAME, buf, buf.Length, out int needed) && needed >= 2)
            {
                return Encoding.Unicode.GetString(buf, 0, Math.Min(buf.Length, needed)).TrimEnd('\0');
            }
        }
        catch { }
        return "";
    }

    public static bool IsInputDesktopSecure()
    {
        IntPtr hIn = OpenInputDesktop(0, false, DESKTOP_READOBJECTS);
        if (hIn == IntPtr.Zero) return false;
        try
        {
            string name = GetDesktopName(hIn);
            return string.Equals(name, "Winlogon", StringComparison.OrdinalIgnoreCase);
        }
        finally { CloseDesktop(hIn); }
    }

    /// <summary>
    /// Attaches the calling thread to whichever Windows desktop is currently receiving input
    /// (Default user desktop, Winlogon Lock/Login Screen, or UAC Secure Desktop).
    /// </summary>
    public static bool SyncThreadToInputDesktop(out bool switched)
    {
        switched = false;
        IntPtr hIn = IntPtr.Zero;
        try
        {
            hIn = OpenInputDesktop(0, false, DESKTOP_ALL);
            if (hIn == IntPtr.Zero)
            {
                hIn = OpenInputDesktop(0, false, DESKTOP_READOBJECTS | DESKTOP_WRITEOBJECTS | DESKTOP_SWITCHDESKTOP);
                if (hIn == IntPtr.Zero) return false;
            }

            string inName = GetDesktopName(hIn);
            if (string.IsNullOrEmpty(inName)) return false;

            if (_threadDesktopName == null)
            {
                _threadDesktopName = GetDesktopName(GetThreadDesktop(GetCurrentThreadId()));
            }

            if (string.Equals(_threadDesktopName, inName, StringComparison.OrdinalIgnoreCase))
            {
                return true;
            }

            if (SetThreadDesktop(hIn))
            {
                _threadDesktopName = inName;
                switched = true;
                return true;
            }
            return false;
        }
        catch
        {
            return false;
        }
        finally
        {
            if (hIn != IntPtr.Zero) CloseDesktop(hIn);
        }
    }

    /// <summary>
    /// Triggers the Secure Attention Sequence (Ctrl+Alt+Del) so the phone can dismiss the Windows Lock Screen
    /// and open the PIN/Password sign-in box when NovaLinkService is active.
    /// </summary>
    public static bool TrySendCtrlAltDel()
    {
        try
        {
            SendSAS(asUser: false);
            return true;
        }
        catch
        {
            try
            {
                SendSAS(asUser: true);
                return true;
            }
            catch { return false; }
        }
    }
}

/// <summary>
/// Shared machine-wide config pointer in C:\ProgramData\NovaLink\service-config.json so the
/// LocalSystem pre-login service loads the exact same Device ID, Passcode & Paired Devices as the user UI!
/// </summary>
public static class ServiceConfigBridge
{
    public static string SharedDir => Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "NovaLink");

    public static string ConfigFilePath => Path.Combine(SharedDir, "service-config.json");

    public sealed class ServiceBridgeConfig
    {
        public string DataDirectory { get; set; } = "";
        public string ExePath { get; set; } = "";
    }

    public static void EnsureLockedSharedDir()
    {
        try
        {
            Directory.CreateDirectory(SharedDir);
            var di = new DirectoryInfo(SharedDir);
            var sec = di.GetAccessControl();
            sec.SetAccessRuleProtection(isProtected: true, preserveInheritance: false);
            var admins = new System.Security.Principal.SecurityIdentifier(System.Security.Principal.WellKnownSidType.BuiltinAdministratorsSid, null);
            var system = new System.Security.Principal.SecurityIdentifier(System.Security.Principal.WellKnownSidType.LocalSystemSid, null);
            var users = new System.Security.Principal.SecurityIdentifier(System.Security.Principal.WellKnownSidType.BuiltinUsersSid, null);
            var inherit = System.Security.AccessControl.InheritanceFlags.ContainerInherit | System.Security.AccessControl.InheritanceFlags.ObjectInherit;
            sec.SetAccessRule(new System.Security.AccessControl.FileSystemAccessRule(system, System.Security.AccessControl.FileSystemRights.FullControl, inherit, System.Security.AccessControl.PropagationFlags.None, System.Security.AccessControl.AccessControlType.Allow));
            sec.SetAccessRule(new System.Security.AccessControl.FileSystemAccessRule(admins, System.Security.AccessControl.FileSystemRights.FullControl, inherit, System.Security.AccessControl.PropagationFlags.None, System.Security.AccessControl.AccessControlType.Allow));
            sec.SetAccessRule(new System.Security.AccessControl.FileSystemAccessRule(users, System.Security.AccessControl.FileSystemRights.ReadAndExecute, inherit, System.Security.AccessControl.PropagationFlags.None, System.Security.AccessControl.AccessControlType.Allow));
            di.SetAccessControl(sec);
        }
        catch { }
    }

    public static void SaveCurrentUserDataDirectory(string dataDir)
    {
        try
        {
            if (string.IsNullOrWhiteSpace(dataDir)) return;
            // Never overwrite user dataDir with LocalSystem's systemprofile path!
            if (dataDir.Contains("systemprofile", StringComparison.OrdinalIgnoreCase)) return;

            Directory.CreateDirectory(SharedDir);
            var cfg = new ServiceBridgeConfig
            {
                DataDirectory = dataDir,
                ExePath = Environment.ProcessPath ?? ""
            };
            File.WriteAllText(ConfigFilePath, JsonSerializer.Serialize(cfg), Encoding.UTF8);
        }
        catch { }
    }

    public static string LoadSavedUserDataDirectory()
    {
        try
        {
            if (File.Exists(ConfigFilePath))
            {
                var cfg = JsonSerializer.Deserialize<ServiceBridgeConfig>(File.ReadAllText(ConfigFilePath, Encoding.UTF8));
                if (!string.IsNullOrWhiteSpace(cfg?.DataDirectory) && Directory.Exists(cfg.DataDirectory))
                {
                    return cfg.DataDirectory;
                }
            }
        }
        catch { }
        // Fallback: scan C:\Users\*\AppData\Local\MoonShineLink for the most recently updated settings.json
        try
        {
            string usersRoot = Path.Combine(Path.GetPathRoot(Environment.SystemDirectory) ?? "C:\\", "Users");
            if (Directory.Exists(usersRoot))
            {
                string? bestDir = null;
                DateTime bestTime = DateTime.MinValue;
                foreach (string userDir in Directory.GetDirectories(usersRoot))
                {
                    string cand = Path.Combine(userDir, "AppData", "Local", "MoonShineLink");
                    string sf = Path.Combine(cand, "settings.json");
                    if (File.Exists(sf))
                    {
                        DateTime t = File.GetLastWriteTimeUtc(sf);
                        if (t > bestTime) { bestTime = t; bestDir = cand; }
                    }
                }
                if (!string.IsNullOrEmpty(bestDir)) return bestDir;
            }
        }
        catch { }
        return Path.Combine(SharedDir, "data");
    }
}

/// <summary>
/// Native Win32 LocalSystem Windows Service ("NovaLinkService") with ZERO external NuGet dependencies:
/// - Runs automatically at Windows Boot BEFORE user login (SERVICE_AUTO_START, LocalSystem)
/// - Spawns MoonShineLink.exe --service-host inside the active console session (Winlogon / Lock Screen)
///   whenever no interactive user UI owns Global\MoonShineLink_HostOwner_v7
/// - Automatically respawns on session switches (Boot -> Login -> Lock -> Sign Out -> Fast User Switch)
/// </summary>
public static class PreLoginWindowsService
{
    public const string ServiceName = "NovaLinkService";
    public const string GlobalHostOwnerMutex = "Global\\MoonShineLink_HostOwner_v7";
    public const string GlobalServiceStreamingEvent = "Global\\MoonShineLink_ServiceStreaming_v7";
    public const string GlobalYieldServiceHostEvent = "Global\\MoonShineLink_YieldServiceHost_v7";

    private const uint SERVICE_WIN32_OWN_PROCESS = 0x00000010;
    private const uint SERVICE_START_PENDING = 0x00000002;
    private const uint SERVICE_RUNNING = 0x00000004;
    private const uint SERVICE_STOP_PENDING = 0x00000003;
    private const uint SERVICE_STOPPED = 0x00000001;
    private const uint SERVICE_ACCEPT_STOP = 0x00000001;
    private const uint SERVICE_ACCEPT_SHUTDOWN = 0x00000004;
    private const uint SERVICE_CONTROL_STOP = 0x00000001;
    private const uint SERVICE_CONTROL_SHUTDOWN = 0x00000005;

    private const uint MAXIMUM_ALLOWED = 0x02000000;
    private const int SecurityIdentification = 2;
    private const int TokenPrimary = 1;
    private const int TokenSessionId = 12;
    private const uint CREATE_NO_WINDOW = 0x08000000;
    private const uint CREATE_UNICODE_ENVIRONMENT = 0x00000400;

    private delegate void ServiceMainDelegate(uint argc, IntPtr argv);
    private delegate uint HandlerExDelegate(uint control, uint eventType, IntPtr eventData, IntPtr context);

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct SERVICE_TABLE_ENTRY
    {
        public string? lpServiceName;
        public ServiceMainDelegate? lpServiceProc;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct SERVICE_STATUS
    {
        public uint dwServiceType;
        public uint dwCurrentState;
        public uint dwControlsAccepted;
        public uint dwWin32ExitCode;
        public uint dwServiceSpecificExitCode;
        public uint dwCheckPoint;
        public uint dwWaitHint;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct SECURITY_ATTRIBUTES
    {
        public int nLength;
        public IntPtr lpSecurityDescriptor;
        public bool bInheritHandle;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct STARTUPINFO
    {
        public int cb;
        public string? lpReserved;
        public string? lpDesktop;
        public string? lpTitle;
        public int dwX, dwY, dwXSize, dwYSize, dwXCountChars, dwYCountChars, dwFillAttribute, dwFlags;
        public short wShowWindow, cbReserved2;
        public IntPtr lpReserved2, hStdInput, hStdOutput, hStdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROCESS_INFORMATION
    {
        public IntPtr hProcess;
        public IntPtr hThread;
        public uint dwProcessId;
        public uint dwThreadId;
    }

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool StartServiceCtrlDispatcherW([In] SERVICE_TABLE_ENTRY[] lpServiceStartTable);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr RegisterServiceCtrlHandlerExW(string lpServiceName, HandlerExDelegate lpHandlerProc, IntPtr lpContext);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool SetServiceStatus(IntPtr hServiceStatus, ref SERVICE_STATUS lpServiceStatus);

    [DllImport("kernel32.dll")]
    private static extern uint WTSGetActiveConsoleSessionId();

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool OpenProcessToken(IntPtr ProcessHandle, uint DesiredAccess, out IntPtr TokenHandle);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool DuplicateTokenEx(IntPtr hExistingToken, uint dwDesiredAccess, IntPtr lpTokenAttributes,
        int ImpersonationLevel, int TokenType, out IntPtr phNewToken);

    [DllImport("advapi32.dll", SetLastError = true)]
    private static extern bool SetTokenInformation(IntPtr TokenHandle, int TokenInformationClass, ref uint TokenInformation, uint TokenInformationLength);

    [DllImport("advapi32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern bool CreateProcessAsUserW(IntPtr hToken, string? lpApplicationName, string lpCommandLine,
        IntPtr lpProcessAttributes, IntPtr lpThreadAttributes, bool bInheritHandles, uint dwCreationFlags,
        IntPtr lpEnvironment, string? lpCurrentDirectory, ref STARTUPINFO lpStartupInfo, out PROCESS_INFORMATION lpProcessInformation);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern bool CloseHandle(IntPtr hObject);

    private static IntPtr _statusHandle;
    private static SERVICE_STATUS _status;
    private static readonly ManualResetEventSlim _stopEvent = new(false);
    private static HandlerExDelegate? _ctrlHandlerPin;
    private static ServiceMainDelegate? _serviceMainPin;
    private static Process? _activeWorker;
    private static uint _activeWorkerSessionId = 0xFFFFFFFF;

    public static int RunAsWindowsService()
    {
        _serviceMainPin = ServiceMain;
        var table = new[]
        {
            new SERVICE_TABLE_ENTRY { lpServiceName = ServiceName, lpServiceProc = _serviceMainPin },
            new SERVICE_TABLE_ENTRY { lpServiceName = null, lpServiceProc = null }
        };
        return StartServiceCtrlDispatcherW(table) ? 0 : Marshal.GetLastWin32Error();
    }

    private static void ServiceMain(uint argc, IntPtr argv)
    {
        _ctrlHandlerPin = ControlHandler;
        _statusHandle = RegisterServiceCtrlHandlerExW(ServiceName, _ctrlHandlerPin, IntPtr.Zero);
        if (_statusHandle == IntPtr.Zero) return;

        UpdateStatus(SERVICE_START_PENDING, 0);
        UpdateStatus(SERVICE_RUNNING, SERVICE_ACCEPT_STOP | SERVICE_ACCEPT_SHUTDOWN);

        try
        {
            SupervisorLoop();
        }
        catch { }
        finally
        {
            StopWorkerProcess();
            UpdateStatus(SERVICE_STOPPED, 0);
        }
    }

    private static uint ControlHandler(uint control, uint eventType, IntPtr eventData, IntPtr context)
    {
        if (control == SERVICE_CONTROL_STOP || control == SERVICE_CONTROL_SHUTDOWN)
        {
            UpdateStatus(SERVICE_STOP_PENDING, 0);
            _stopEvent.Set();
            return 0;
        }
        return 0;
    }

    private static void UpdateStatus(uint state, uint accepted)
    {
        _status = new SERVICE_STATUS
        {
            dwServiceType = SERVICE_WIN32_OWN_PROCESS,
            dwCurrentState = state,
            dwControlsAccepted = accepted,
            dwWin32ExitCode = 0,
            dwCheckPoint = 0,
            dwWaitHint = 3000
        };
        SetServiceStatus(_statusHandle, ref _status);
    }

    private static void SupervisorLoop()
    {
        string exe = Environment.ProcessPath ?? "";
        while (!_stopEvent.IsSet)
        {
            try
            {
                uint consoleSid = WTSGetActiveConsoleSessionId();
                bool workerAlive = _activeWorker != null && !_activeWorker.HasExited;

                // If active console session changed (e.g. Fast User Switching / reconnect), respawn worker in the new console session
                if (workerAlive && consoleSid != 0xFFFFFFFF && _activeWorkerSessionId != consoleSid)
                {
                    StopWorkerProcess();
                    workerAlive = false;
                }

                // Only launch --service-host if NO interactive user UI currently owns the streaming host ports!
                bool hostAlreadyOwned = IsGlobalMutexHeld(GlobalHostOwnerMutex);
                if (!workerAlive && !hostAlreadyOwned && consoleSid != 0xFFFFFFFF && File.Exists(exe))
                {
                    string dataDir = ServiceConfigBridge.LoadSavedUserDataDirectory();
                    if (LaunchWorkerInSession(consoleSid, exe, dataDir, out var proc))
                    {
                        _activeWorker = proc;
                        _activeWorkerSessionId = consoleSid;
                    }
                }
            }
            catch { }

            _stopEvent.Wait(1500);
        }
    }

    private static bool IsGlobalMutexHeld(string name)
    {
        Mutex? m = null;
        try
        {
            if (!Mutex.TryOpenExisting(name, out m) || m == null)
                return false;
            bool acquired;
            try { acquired = m.WaitOne(0); }
            catch (AbandonedMutexException) { acquired = true; }
            if (acquired)
            {
                try { m.ReleaseMutex(); } catch { }
                return false;
            }
            return true;
        }
        catch
        {
            return false;
        }
        finally
        {
            try { m?.Dispose(); } catch { }
        }
    }

    private static bool LaunchWorkerInSession(uint sessionId, string exePath, string dataDir, out Process? proc)
    {
        proc = null;
        IntPtr sysToken = IntPtr.Zero;
        IntPtr dupToken = IntPtr.Zero;
        try
        {
            ServiceConfigBridge.EnsureLockedSharedDir();
            string safeDataDir = Path.GetFullPath((dataDir ?? "").Trim().Trim('"')).TrimEnd('\\', '/');
            if (string.IsNullOrWhiteSpace(safeDataDir) || safeDataDir.Contains('"') || safeDataDir.Contains('\0'))
                safeDataDir = Path.Combine(ServiceConfigBridge.SharedDir, "data");

            if (!OpenProcessToken(Process.GetCurrentProcess().Handle, MAXIMUM_ALLOWED, out sysToken))
                return false;
            if (!DuplicateTokenEx(sysToken, MAXIMUM_ALLOWED, IntPtr.Zero, SecurityIdentification, TokenPrimary, out dupToken))
                return false;
            if (!SetTokenInformation(dupToken, TokenSessionId, ref sessionId, sizeof(uint)))
                return false;

            string cmdLine = $"\"{exePath}\" --service-host --data-dir \"{safeDataDir}\"";
            var si = new STARTUPINFO
            {
                cb = Marshal.SizeOf<STARTUPINFO>(),
                lpDesktop = "winsta0\\default"
            };
            if (!CreateProcessAsUserW(dupToken, exePath, cmdLine, IntPtr.Zero, IntPtr.Zero, false,
                    CREATE_NO_WINDOW | CREATE_UNICODE_ENVIRONMENT, IntPtr.Zero, Path.GetDirectoryName(exePath),
                    ref si, out var pi))
            {
                return false;
            }
            CloseHandle(pi.hThread);
            CloseHandle(pi.hProcess);
            try { proc = Process.GetProcessById((int)pi.dwProcessId); } catch { }
            return true;
        }
        catch
        {
            return false;
        }
        finally
        {
            if (dupToken != IntPtr.Zero) CloseHandle(dupToken);
            if (sysToken != IntPtr.Zero) CloseHandle(sysToken);
        }
    }

    private static void StopWorkerProcess()
    {
        try
        {
            if (_activeWorker != null && !_activeWorker.HasExited)
            {
                _activeWorker.Kill(entireProcessTree: true);
                _activeWorker.WaitForExit(2000);
            }
        }
        catch { }
        finally
        {
            try { _activeWorker?.Dispose(); } catch { }
            _activeWorker = null;
            _activeWorkerSessionId = 0xFFFFFFFF;
        }
    }
}
