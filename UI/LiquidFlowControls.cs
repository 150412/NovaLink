using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using Brush = System.Windows.Media.Brush;
using Brushes = System.Windows.Media.Brushes;
using Color = System.Windows.Media.Color;
using Pen = System.Windows.Media.Pen;
using Point = System.Windows.Point;
using Size = System.Windows.Size;

namespace MoonShineLink.UI;

/// <summary>
/// High-frame-rate (120Hz) liquid water-droplet indicator with real Bezier metaball bridge transition.
/// Place inside a Grid behind a horizontal row of function/tab buttons (StackPanel / WrapPanel).
/// When MoveTo(targetButton) is called, the glossy translucent water droplet stretches a curved
/// concave liquid bridge from the old button to the new button, merges with elastic jelly bounce,
/// and settles with specular wet-glass highlight sheen.
/// </summary>
public sealed class LiquidFlowIndicator : FrameworkElement
{
    private double _curX, _curW, _curY, _curH;
    private double _fromX, _fromW, _toX, _toW;
    private double _animT = 1.0;
    private bool _hasTarget;
    private bool _isAnimating;
    private long _animStartTicks;
    private double _rippleT = 1.0;
    private FrameworkElement? _activeElement;

    public Color PrimaryColor { get; set; } = Color.FromRgb(0xF5, 0xC7, 0x6B); // Champagne Gold
    public Color SecondaryColor { get; set; } = Color.FromRgb(0x3F, 0xE3, 0xC5); // Emerald Cyan
    public bool CyanAccentMode { get; set; }

    public LiquidFlowIndicator()
    {
        IsHitTestVisible = false;
        Loaded += (_, _) => SnapToCurrent();
        SizeChanged += (_, _) => SnapToCurrent();
        Unloaded += (_, _) => StopRenderHook();
    }

    public void MoveTo(FrameworkElement? target, bool animate = true)
    {
        if (target == null) return;
        _activeElement = target;

        if (!IsLoaded || ActualWidth <= 1 || target.ActualWidth <= 1)
        {
            Dispatcher.BeginInvoke(System.Windows.Threading.DispatcherPriority.Loaded, new Action(() => MoveTo(target, false)));
            return;
        }

        if (!TryGetTargetRect(target, out Rect rect)) return;

        if (!_hasTarget || !animate)
        {
            _hasTarget = true;
            _curX = _fromX = _toX = rect.X;
            _curW = _fromW = _toW = rect.Width;
            _curY = rect.Y;
            _curH = rect.Height;
            _animT = 1.0;
            _rippleT = 1.0;
            StopRenderHook();
            InvalidateVisual();
            return;
        }

        if (Math.Abs(_toX - rect.X) < 0.8 && Math.Abs(_toW - rect.Width) < 0.8 && _animT >= 0.99)
        {
            _curY = rect.Y;
            _curH = rect.Height;
            InvalidateVisual();
            return;
        }

        _fromX = _curX;
        _fromW = _curW;
        _toX = rect.X;
        _toW = rect.Width;
        _curY = rect.Y;
        _curH = rect.Height;
        _animT = 0.0;
        _rippleT = 0.0;
        _animStartTicks = Environment.TickCount64;
        StartRenderHook();
    }

    public void SnapToCurrent()
    {
        if (_activeElement != null && TryGetTargetRect(_activeElement, out Rect rect))
        {
            _hasTarget = true;
            _curX = _fromX = _toX = rect.X;
            _curW = _fromW = _toW = rect.Width;
            _curY = rect.Y;
            _curH = rect.Height;
            _animT = 1.0;
            _rippleT = 1.0;
            StopRenderHook();
            InvalidateVisual();
        }
    }

    private bool TryGetTargetRect(FrameworkElement target, out Rect rect)
    {
        rect = Rect.Empty;
        try
        {
            if (!target.IsVisible || target.ActualWidth <= 0 || target.ActualHeight <= 0) return false;
            var transform = target.TransformToVisual(this);
            Point topLeft = transform.Transform(new Point(0, 0));
            rect = new Rect(topLeft.X, topLeft.Y, target.ActualWidth, target.ActualHeight);
            return true;
        }
        catch
        {
            return false;
        }
    }

    private void StartRenderHook()
    {
        if (_isAnimating) return;
        _isAnimating = true;
        CompositionTarget.Rendering += OnRendering;
    }

    private void StopRenderHook()
    {
        if (!_isAnimating) return;
        _isAnimating = false;
        CompositionTarget.Rendering -= OnRendering;
    }

    private void OnRendering(object? sender, EventArgs e)
    {
        double elapsed = (Environment.TickCount64 - _animStartTicks) / 390.0;
        if (elapsed >= 1.0)
        {
            _animT = 1.0;
            _rippleT = 1.0;
            _curX = _toX;
            _curW = _toW;
            StopRenderHook();
        }
        else
        {
            _animT = Math.Clamp(elapsed, 0.0, 1.0);
            _rippleT = Math.Clamp((elapsed - 0.55) / 0.45, 0.0, 1.0);
            double ease = EaseOutCubic(_animT);
            _curX = _fromX + (_toX - _fromX) * ease;
            _curW = _fromW + (_toW - _fromW) * ease;
        }
        InvalidateVisual();
    }

    protected override void OnRender(DrawingContext dc)
    {
        if (!_hasTarget || _curW <= 2 || _curH <= 2) return;

        Color cMain = CyanAccentMode ? SecondaryColor : PrimaryColor;
        Color cEdge = CyanAccentMode ? PrimaryColor : SecondaryColor;

        double y = _curY;
        double h = _curH;
        double r = h * 0.5;

        // Compute leading/trailing liquid meniscus edges during transition
        bool movingRight = _toX >= _fromX;
        double t = _animT;

        double leadEase = EaseOutQuint(Math.Min(1.0, t * 1.28));
        double trailEase = EaseInOutQuart(Math.Max(0.0, (t - 0.16) / 0.84));

        double leftEdge, rightEdge;
        if (t < 0.999)
        {
            if (movingRight)
            {
                leftEdge = _fromX + (_toX - _fromX) * trailEase;
                rightEdge = (_fromX + _fromW) + ((_toX + _toW) - (_fromX + _fromW)) * leadEase;
            }
            else
            {
                leftEdge = _fromX + (_toX - _fromX) * leadEase;
                rightEdge = (_fromX + _fromW) + ((_toX + _toW) - (_fromX + _fromW)) * trailEase;
            }
        }
        else
        {
            leftEdge = _toX;
            rightEdge = _toX + _toW;
        }

        double spanW = Math.Max(h, rightEdge - leftEdge);

        // Elastic water-droplet jelly squash/stretch near arrival
        double wobble = 0.0;
        if (t > 0.62 && t < 0.999)
        {
            double wt = (t - 0.62) / 0.38;
            wobble = Math.Sin(wt * Math.PI * 2.0) * (1.0 - wt) * 1.65;
        }

        double drawY = y - wobble * 0.5;
        double drawH = Math.Max(8, h + wobble);
        double drawR = drawH * 0.5;

        // Compute metaball concave neck pinch when the droplet stretches across gap between buttons
        double baseW = _fromW + (_toW - _fromW) * EaseOutCubic(t);
        double stretchRatio = Math.Clamp((spanW - baseW) / Math.Max(24.0, baseW * 1.15), 0.0, 1.0);
        double neckPinch = stretchRatio * drawH * 0.24 * Math.Sin(Math.Clamp(t * 1.15, 0.0, 1.0) * Math.PI);

        // Build smooth liquid water-droplet / metaball bridge path
        Geometry dropletGeom = BuildLiquidDropletGeometry(leftEdge, drawY, spanW, drawH, drawR, neckPinch);

        // 1. Soft Ambient Liquid Glow Halo underneath
        var haloBrush = new LinearGradientBrush
        {
            StartPoint = new Point(0, 0),
            EndPoint = new Point(1, 1)
        };
        haloBrush.GradientStops.Add(new GradientStop(Color.FromArgb(CyanAccentMode ? (byte)54 : (byte)64, cMain.R, cMain.G, cMain.B), 0.0));
        haloBrush.GradientStops.Add(new GradientStop(Color.FromArgb(32, cEdge.R, cEdge.G, cEdge.B), 1.0));
        var haloPen = new Pen(new SolidColorBrush(Color.FromArgb(42, cMain.R, cMain.G, cMain.B)), 5.0)
        {
            LineJoin = PenLineJoin.Round
        };
        dc.DrawGeometry(null, haloPen, dropletGeom);

        // 2. Main Translucent Liquid Water-Droplet Body (rich glass volume)
        var fillBrush = new LinearGradientBrush
        {
            StartPoint = new Point(0.05, 0.0),
            EndPoint = new Point(0.95, 1.0)
        };
        if (CyanAccentMode)
        {
            fillBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0x66, 0x5A, 0xF5, 0xDC), 0.0));
            fillBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0x42, 0x26, 0xC6, 0xAD), 0.52));
            fillBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0x30, 0x10, 0x60, 0x5C), 1.0));
        }
        else
        {
            fillBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0xFF, 0xFF, 0xE6, 0xA8), 0.0));
            fillBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0xFF, 0xF0, 0xBD, 0x5E), 0.55));
            fillBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0xFF, 0xD2, 0x94, 0x35), 1.0));
        }

        var rimBrush = new LinearGradientBrush
        {
            StartPoint = new Point(0, 0),
            EndPoint = new Point(1, 1)
        };
        rimBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0xE8, 0xFF, 0xFF, 0xFF), 0.0));
        rimBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0xCC, cMain.R, cMain.G, cMain.B), 0.42));
        rimBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0x88, cEdge.R, cEdge.G, cEdge.B), 1.0));

        dc.DrawGeometry(fillBrush, new Pen(rimBrush, 1.15), dropletGeom);

        // 3. Top Wet-Droplet Specular Caustic Highlight Crescent (gives unmistakable 3D water-bead look)
        double specInsetX = Math.Max(6.0, drawR * 0.45);
        double specW = Math.Max(8.0, spanW - specInsetX * 2.0);
        double specH = Math.Max(3.0, drawH * 0.34);
        var specRect = new Rect(leftEdge + specInsetX, drawY + 1.8, specW, specH);
        var specBrush = new LinearGradientBrush
        {
            StartPoint = new Point(0.5, 0.0),
            EndPoint = new Point(0.5, 1.0)
        };
        specBrush.GradientStops.Add(new GradientStop(Color.FromArgb(CyanAccentMode ? (byte)0x88 : (byte)0xAA, 0xFF, 0xFF, 0xFF), 0.0));
        specBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0x00, 0xFF, 0xFF, 0xFF), 1.0));
        dc.DrawRoundedRectangle(specBrush, null, specRect, specH * 0.5, specH * 0.5);

        // 4. Settling Liquid Ripple Ring on Arrival
        if (_rippleT > 0.01 && _rippleT < 0.99)
        {
            double expand = _rippleT * 8.0;
            byte alpha = (byte)(85 * (1.0 - _rippleT));
            var ripRect = new Rect(_toX - expand * 0.6, drawY - expand * 0.35, _toW + expand * 1.2, drawH + expand * 0.7);
            var ripPen = new Pen(new SolidColorBrush(Color.FromArgb(alpha, cMain.R, cMain.G, cMain.B)), 1.2);
            dc.DrawRoundedRectangle(null, ripPen, ripRect, (drawH + expand * 0.7) * 0.5, (drawH + expand * 0.7) * 0.5);
        }
    }

    private static Geometry BuildLiquidDropletGeometry(double x, double y, double w, double h, double r, double neckPinch)
    {
        if (neckPinch < 0.35 || w <= h * 1.15)
        {
            return new RectangleGeometry(new Rect(x, y, w, h), r, r);
        }

        double midX = x + w * 0.5;
        double topY = y;
        double botY = y + h;
        double leftCapEnd = x + r;
        double rightCapStart = x + w - r;

        var fig = new PathFigure { StartPoint = new Point(leftCapEnd, topY), IsClosed = true, IsFilled = true };
        // Top concave liquid meniscus bridge
        fig.Segments.Add(new QuadraticBezierSegment(new Point(midX, topY + neckPinch), new Point(rightCapStart, topY), true));
        // Right semicircular water-droplet cap
        fig.Segments.Add(new ArcSegment(new Point(rightCapStart, botY), new Size(r, r), 0, false, SweepDirection.Clockwise, true));
        // Bottom concave liquid meniscus bridge
        fig.Segments.Add(new QuadraticBezierSegment(new Point(midX, botY - neckPinch), new Point(leftCapEnd, botY), true));
        // Left semicircular water-droplet cap
        fig.Segments.Add(new ArcSegment(new Point(leftCapEnd, topY), new Size(r, r), 0, false, SweepDirection.Clockwise, true));

        var g = new PathGeometry();
        g.Figures.Add(fig);
        g.Freeze();
        return g;
    }

    private static double EaseOutCubic(double t) => 1.0 - Math.Pow(1.0 - t, 3.0);
    private static double EaseOutQuint(double t) => 1.0 - Math.Pow(1.0 - t, 5.0);
    private static double EaseInOutQuart(double t) => t < 0.5 ? 8 * t * t * t * t : 1.0 - Math.Pow(-2 * t + 2, 4) / 2.0;
}

/// <summary>
/// Live glowing dual-wave telemetry oscilloscope matching Reference Image 3:
/// Smooth champagne-gold & emerald-cyan neon waves with soft outer bloom, area glow fill, and crisp grid.
/// </summary>
public sealed class KineticWaveOscilloscope : FrameworkElement
{
    private double _phase;
    private double _energy = 0.55;
    private double _targetEnergy = 0.55;
    private long _lastTickMs;
    private bool _hooked;

    public bool IsDarkTheme { get; set; } = true;

    public KineticWaveOscilloscope()
    {
        IsHitTestVisible = false;
        ClipToBounds = true;
        Loaded += (_, _) => Start();
        Unloaded += (_, _) => Stop();
        IsVisibleChanged += (_, e) =>
        {
            if (e.NewValue is true) Start();
            else Stop();
        };
    }

    public void UpdateTelemetryEnergy(bool activeStreaming, double normalizedLoad)
    {
        _targetEnergy = activeStreaming ? Math.Clamp(0.45 + normalizedLoad * 0.55, 0.35, 1.0) : 0.42;
    }

    private void Start()
    {
        if (_hooked || !IsVisible) return;
        _hooked = true;
        _lastTickMs = Environment.TickCount64;
        CompositionTarget.Rendering += OnRenderTick;
    }

    private void Stop()
    {
        if (!_hooked) return;
        _hooked = false;
        CompositionTarget.Rendering -= OnRenderTick;
    }

    private void OnRenderTick(object? sender, EventArgs e)
    {
        long now = Environment.TickCount64;
        double dt = Math.Clamp((now - _lastTickMs) / 1000.0, 0.0, 0.08);
        if (dt < 0.015) return; // Cap ~60fps for ultra-low CPU
        _lastTickMs = now;
        _phase += dt * 1.65;
        _energy += (_targetEnergy - _energy) * Math.Min(1.0, dt * 4.0);
        InvalidateVisual();
    }

    protected override void OnRender(DrawingContext dc)
    {
        double w = ActualWidth;
        double h = ActualHeight;
        if (w < 16 || h < 16) return;

        // Subtle dark technical grid matching Image 3
        byte gridAlpha = IsDarkTheme ? (byte)22 : (byte)28;
        Color gridCol = IsDarkTheme ? Color.FromArgb(gridAlpha, 0xFF, 0xFF, 0xFF) : Color.FromArgb(gridAlpha, 0x88, 0x6A, 0x2F);
        var gridPen = new Pen(new SolidColorBrush(gridCol), 0.75);
        for (int row = 1; row <= 3; row++)
        {
            double gy = h * row / 4.0;
            dc.DrawLine(gridPen, new Point(0, gy), new Point(w, gy));
        }
        int cols = 12;
        for (int col = 1; col < cols; col++)
        {
            double gx = w * col / cols;
            dc.DrawLine(gridPen, new Point(gx, 0), new Point(gx, h));
        }

        Color cyan = IsDarkTheme ? Color.FromRgb(0x3F, 0xE3, 0xC5) : Color.FromRgb(0x0D, 0x94, 0x88);
        Color gold = IsDarkTheme ? Color.FromRgb(0xF5, 0xD2, 0x8C) : Color.FromRgb(0xB8, 0x86, 0x2D);

        DrawGlowingWave(dc, w, h, cyan, phaseOffset: 0.0, freq1: 2.8, freq2: 5.1, ampScale: 0.34 * _energy + 0.14);
        DrawGlowingWave(dc, w, h, gold, phaseOffset: 2.15, freq1: 2.2, freq2: 4.3, ampScale: 0.32 * _energy + 0.16);
    }

    private void DrawGlowingWave(DrawingContext dc, double w, double h, Color color, double phaseOffset, double freq1, double freq2, double ampScale)
    {
        int steps = 64;
        double midY = h * 0.52;
        double amp = h * ampScale;

        var strokeFig = new PathFigure();
        var areaFig = new PathFigure { StartPoint = new Point(0, h), IsClosed = true, IsFilled = true };

        for (int i = 0; i <= steps; i++)
        {
            double u = (double)i / steps;
            double x = u * w;
            // Smooth harmonic envelope matching Image 3 oscilloscope wave peaks
            double env = 0.55 + 0.45 * Math.Sin(u * Math.PI * 1.15 + 0.25) + 0.25 * Math.Exp(-Math.Pow((u - 0.82) * 9.0, 2.0));
            double v = Math.Sin(u * Math.PI * 2.0 * freq1 + _phase + phaseOffset) * 0.62
                     + Math.Sin(u * Math.PI * 2.0 * freq2 - _phase * 0.72 + phaseOffset * 1.7) * 0.38;
            double y = Math.Clamp(midY + v * amp * env, 5.0, h - 5.0);
            var pt = new Point(x, y);
            if (i == 0)
            {
                strokeFig.StartPoint = pt;
                areaFig.Segments.Add(new LineSegment(pt, false));
            }
            else
            {
                strokeFig.Segments.Add(new LineSegment(pt, true));
                areaFig.Segments.Add(new LineSegment(pt, false));
            }
        }
        areaFig.Segments.Add(new LineSegment(new Point(w, h), false));

        var areaGeom = new PathGeometry();
        areaGeom.Figures.Add(areaFig);
        var areaBrush = new LinearGradientBrush
        {
            StartPoint = new Point(0.5, 0.0),
            EndPoint = new Point(0.5, 1.0)
        };
        areaBrush.GradientStops.Add(new GradientStop(Color.FromArgb(40, color.R, color.G, color.B), 0.0));
        areaBrush.GradientStops.Add(new GradientStop(Color.FromArgb(0, color.R, color.G, color.B), 1.0));
        dc.DrawGeometry(areaBrush, null, areaGeom);

        var strokeGeom = new PathGeometry();
        strokeGeom.Figures.Add(strokeFig);

        // Soft outer bloom + crisp bright inner neon line
        var glowPen = new Pen(new SolidColorBrush(Color.FromArgb(58, color.R, color.G, color.B)), 6.0)
        {
            StartLineCap = PenLineCap.Round,
            EndLineCap = PenLineCap.Round,
            LineJoin = PenLineJoin.Round
        };
        var corePen = new Pen(new SolidColorBrush(color), 1.95)
        {
            StartLineCap = PenLineCap.Round,
            EndLineCap = PenLineCap.Round,
            LineJoin = PenLineJoin.Round
        };
        dc.DrawGeometry(null, glowPen, strokeGeom);
        dc.DrawGeometry(null, corePen, strokeGeom);
    }
}

/// <summary>
/// Glowing neon circular progress ring matching Reference Image 2's Screen Wall drag-drop transfer card.
/// </summary>
public sealed class LuminousTransferRing : FrameworkElement
{
    private double _sweepAngle = 295.0;
    private double _rotation;
    private long _lastTickMs;
    private bool _hooked;

    public double ProgressPercent
    {
        get => _sweepAngle / 3.6;
        set
        {
            _sweepAngle = Math.Clamp(value, 0, 100) * 3.6;
            InvalidateVisual();
        }
    }

    public LuminousTransferRing()
    {
        IsHitTestVisible = false;
        Loaded += (_, _) => Start();
        Unloaded += (_, _) => Stop();
        IsVisibleChanged += (_, e) =>
        {
            if (e.NewValue is true) Start();
            else Stop();
        };
    }

    private void Start()
    {
        if (_hooked || !IsVisible) return;
        _hooked = true;
        _lastTickMs = Environment.TickCount64;
        CompositionTarget.Rendering += OnTick;
    }

    private void Stop()
    {
        if (!_hooked) return;
        _hooked = false;
        CompositionTarget.Rendering -= OnTick;
    }

    private void OnTick(object? sender, EventArgs e)
    {
        long now = Environment.TickCount64;
        double dt = Math.Clamp((now - _lastTickMs) / 1000.0, 0.0, 0.08);
        if (dt < 0.02) return;
        _lastTickMs = now;
        _rotation = (_rotation + dt * 52.0) % 360.0;
        InvalidateVisual();
    }

    protected override void OnRender(DrawingContext dc)
    {
        double size = Math.Min(ActualWidth, ActualHeight);
        if (size < 12) return;
        double cx = ActualWidth * 0.5;
        double cy = ActualHeight * 0.5;
        double r = size * 0.5 - 4.0;

        // Track ring
        dc.DrawEllipse(null, new Pen(new SolidColorBrush(Color.FromArgb(42, 0x3F, 0xE3, 0xC5)), 3.2), new Point(cx, cy), r, r);

        // Luminous sweeping cyan -> gold neon arc
        double startDeg = -90.0 + _rotation;
        double sweep = Math.Clamp(_sweepAngle, 30.0, 355.0);
        double a0 = startDeg * Math.PI / 180.0;
        double a1 = (startDeg + sweep) * Math.PI / 180.0;

        Point p0 = new(cx + r * Math.Cos(a0), cy + r * Math.Sin(a0));
        Point p1 = new(cx + r * Math.Cos(a1), cy + r * Math.Sin(a1));

        var fig = new PathFigure { StartPoint = p0, IsClosed = false, IsFilled = false };
        fig.Segments.Add(new ArcSegment(p1, new Size(r, r), 0, sweep > 180.0, SweepDirection.Clockwise, true));
        var geom = new PathGeometry();
        geom.Figures.Add(fig);

        var grad = new LinearGradientBrush
        {
            StartPoint = new Point(0, 0),
            EndPoint = new Point(1, 1)
        };
        grad.GradientStops.Add(new GradientStop(Color.FromRgb(0x3F, 0xE3, 0xC5), 0.0));
        grad.GradientStops.Add(new GradientStop(Color.FromRgb(0xF5, 0xD2, 0x8C), 1.0));

        var bloomPen = new Pen(new SolidColorBrush(Color.FromArgb(72, 0x3F, 0xE3, 0xC5)), 6.5)
        {
            StartLineCap = PenLineCap.Round,
            EndLineCap = PenLineCap.Round
        };
        var arcPen = new Pen(grad, 3.2)
        {
            StartLineCap = PenLineCap.Round,
            EndLineCap = PenLineCap.Round
        };
        dc.DrawGeometry(null, bloomPen, geom);
        dc.DrawGeometry(null, arcPen, geom);
    }
}
