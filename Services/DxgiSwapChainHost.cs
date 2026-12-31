using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;

namespace MoonShineLink.Services;

/// <summary>
/// Lightweight Win32 child HWND host for native DXGI Flip-Model SwapChain presentation
/// (4K 120Hz/144Hz AllowTearing + true 10-bit HDR10 BT.2020 PQ output bypassing WPF D3D9 D3DImage).
/// Forwards low-latency Win32 mouse &amp; cursor messages directly back to RemoteViewerWindow.
/// </summary>
public sealed class DxgiSwapChainHost : HwndHost
{
    private const int WS_CHILD = 0x40000000;
    private const int WS_VISIBLE = 0x10000000;
    private const int WS_CLIPSIBLINGS = 0x04000000;
    private const int WS_CLIPCHILDREN = 0x02000000;

    private const int WM_SIZE = 0x0005;
    private const int WM_ERASEBKGND = 0x0014;
    private const int WM_SETCURSOR = 0x0020;
    private const int WM_MOUSEMOVE = 0x0200;
    private const int WM_LBUTTONDOWN = 0x0201;
    private const int WM_LBUTTONUP = 0x0202;
    private const int WM_RBUTTONDOWN = 0x0204;
    private const int WM_RBUTTONUP = 0x0205;
    private const int WM_MBUTTONDOWN = 0x0207;
    private const int WM_MBUTTONUP = 0x0208;
    private const int WM_MOUSEWHEEL = 0x020A;
    private const int WM_XBUTTONDOWN = 0x020B;
    private const int WM_XBUTTONUP = 0x020C;
    private const int WM_MOUSEHWHEEL = 0x020E;
    private const int HTCLIENT = 1;

    private static readonly string HostClassName = "NovaLinkDxgiSwapChainChild_" + Environment.ProcessId;
    private static bool _classRegistered;
    private static WndProcDelegate? _staticWndProc;

    private delegate IntPtr WndProcDelegate(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct WNDCLASSEX
    {
        public uint cbSize;
        public uint style;
        public IntPtr lpfnWndProc;
        public int cbClsExtra;
        public int cbWndExtra;
        public IntPtr hInstance;
        public IntPtr hIcon;
        public IntPtr hCursor;
        public IntPtr hbrBackground;
        public string? lpszMenuName;
        public string lpszClassName;
        public IntPtr hIconSm;
    }

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern ushort RegisterClassEx(ref WNDCLASSEX lpwcx);

    [DllImport("user32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern IntPtr CreateWindowEx(
        int dwExStyle, string lpClassName, string lpWindowName, int dwStyle,
        int x, int y, int nWidth, int nHeight,
        IntPtr hWndParent, IntPtr hMenu, IntPtr hInstance, IntPtr lpParam);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool DestroyWindow(IntPtr hWnd);

    [DllImport("user32.dll")]
    private static extern IntPtr DefWindowProc(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam);

    [DllImport("user32.dll")]
    private static extern IntPtr SetCursor(IntPtr hCursor);

    [DllImport("user32.dll")]
    private static extern IntPtr LoadCursor(IntPtr hInstance, IntPtr lpCursorName);

    [DllImport("gdi32.dll")]
    private static extern IntPtr GetStockObject(int fnObject);

    [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr GetModuleHandle(string? lpModuleName);

    public IntPtr NativeHwnd { get; private set; }
    public int PixelWidth { get; private set; }
    public int PixelHeight { get; private set; }
    public bool HideLocalCursor { get; set; }

    public event Action<IntPtr, int, int>? SwapChainSurfaceReady;
    public event Action<int, int>? SwapChainResized;
    public event Action<int, int, int, int>? NativeMouseMove; // (x, y, width, height)
    public event Action<int, bool>? NativeMouseButton;        // (btnCode: 1=L,2=M,3=R,4=X1,5=X2, down)
    public event Action<int, bool>? NativeMouseWheel;         // (delta, isHorizontal)
    public event Action? NativeTopEdgeHovered;

    protected override HandleRef BuildWindowCore(HandleRef hwndParent)
    {
        EnsureClassRegistered();
        int w = Math.Max(64, (int)Math.Round(ActualWidth));
        int h = Math.Max(64, (int)Math.Round(ActualHeight));
        PixelWidth = w;
        PixelHeight = h;

        NativeHwnd = CreateWindowEx(
            0,
            HostClassName,
            "",
            WS_CHILD | WS_VISIBLE | WS_CLIPSIBLINGS | WS_CLIPCHILDREN,
            0, 0, w, h,
            hwndParent.Handle,
            IntPtr.Zero,
            GetModuleHandle(null),
            IntPtr.Zero);

        if (NativeHwnd != IntPtr.Zero)
        {
            SwapChainSurfaceReady?.Invoke(NativeHwnd, PixelWidth, PixelHeight);
        }
        return new HandleRef(this, NativeHwnd);
    }

    protected override void DestroyWindowCore(HandleRef hwnd)
    {
        if (hwnd.Handle != IntPtr.Zero)
        {
            DestroyWindow(hwnd.Handle);
        }
        NativeHwnd = IntPtr.Zero;
    }

    protected override IntPtr WndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        switch (msg)
        {
            case WM_ERASEBKGND:
                handled = true;
                return (IntPtr)1;

            case WM_SETCURSOR:
                if (((int)lParam & 0xFFFF) == HTCLIENT)
                {
                    SetCursor(HideLocalCursor ? IntPtr.Zero : LoadCursor(IntPtr.Zero, (IntPtr)32512));
                    handled = true;
                    return (IntPtr)1;
                }
                break;

            case WM_SIZE:
            {
                int w = Math.Max(16, (int)(lParam.ToInt64() & 0xFFFF));
                int h = Math.Max(16, (int)((lParam.ToInt64() >> 16) & 0xFFFF));
                if (w != PixelWidth || h != PixelHeight)
                {
                    PixelWidth = w;
                    PixelHeight = h;
                    SwapChainResized?.Invoke(w, h);
                }
                break;
            }

            case WM_MOUSEMOVE:
            {
                int x = (short)(lParam.ToInt64() & 0xFFFF);
                int y = (short)((lParam.ToInt64() >> 16) & 0xFFFF);
                if (y <= 10) NativeTopEdgeHovered?.Invoke();
                NativeMouseMove?.Invoke(x, y, Math.Max(1, PixelWidth), Math.Max(1, PixelHeight));
                break;
            }

            case WM_LBUTTONDOWN:
                NativeMouseButton?.Invoke(1, true);
                break;
            case WM_LBUTTONUP:
                NativeMouseButton?.Invoke(1, false);
                break;
            case WM_RBUTTONDOWN:
                NativeMouseButton?.Invoke(3, true);
                break;
            case WM_RBUTTONUP:
                NativeMouseButton?.Invoke(3, false);
                break;
            case WM_MBUTTONDOWN:
                NativeMouseButton?.Invoke(2, true);
                break;
            case WM_MBUTTONUP:
                NativeMouseButton?.Invoke(2, false);
                break;
            case WM_XBUTTONDOWN:
            {
                int xb = (int)((wParam.ToInt64() >> 16) & 0xFFFF);
                NativeMouseButton?.Invoke(xb == 2 ? 5 : 4, true);
                break;
            }
            case WM_XBUTTONUP:
            {
                int xb = (int)((wParam.ToInt64() >> 16) & 0xFFFF);
                NativeMouseButton?.Invoke(xb == 2 ? 5 : 4, false);
                break;
            }
            case WM_MOUSEWHEEL:
            {
                int delta = (short)((wParam.ToInt64() >> 16) & 0xFFFF);
                NativeMouseWheel?.Invoke(delta, false);
                break;
            }
            case WM_MOUSEHWHEEL:
            {
                int delta = (short)((wParam.ToInt64() >> 16) & 0xFFFF);
                NativeMouseWheel?.Invoke(delta, true);
                break;
            }
        }
        return base.WndProc(hwnd, msg, wParam, lParam, ref handled);
    }

    private static void EnsureClassRegistered()
    {
        if (_classRegistered) return;
        _staticWndProc = DefaultClassWndProc;
        var wc = new WNDCLASSEX
        {
            cbSize = (uint)Marshal.SizeOf<WNDCLASSEX>(),
            style = 0x0003, // CS_HREDRAW | CS_VREDRAW
            lpfnWndProc = Marshal.GetFunctionPointerForDelegate(_staticWndProc),
            hInstance = GetModuleHandle(null),
            hbrBackground = GetStockObject(4), // BLACK_BRUSH
            lpszClassName = HostClassName
        };
        RegisterClassEx(ref wc);
        _classRegistered = true;
    }

    private static IntPtr DefaultClassWndProc(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam)
        => DefWindowProc(hWnd, msg, wParam, lParam);
}
