using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Globalization;
using System.IO;
using System.Net.Http;
using System.Runtime.CompilerServices;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using LibVLCSharp.WPF;
using Microsoft.Win32;
using QRCoder;
using LibVlc = LibVLCSharp.Shared.LibVLC;
using VlcMedia = LibVLCSharp.Shared.Media;
using VlcPlayer = LibVLCSharp.Shared.MediaPlayer;

namespace DriftX5;

/// <summary>Une vignette de la galerie.</summary>
public class MediaEntry : INotifyPropertyChanged
{
    public MediaItem Item { get; }
    public string Label => Item.Name;
    public string Icon => Item.IsVideo ? "▶" : "🖼";

    BitmapSource? _thumb;
    public BitmapSource? Thumb
    {
        get => _thumb;
        set { _thumb = value; OnChanged(); }
    }

    public MediaEntry(MediaItem item) => Item = item;

    public event PropertyChangedEventHandler? PropertyChanged;
    void OnChanged([CallerMemberName] string? name = null) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}

public partial class MainWindow : Window
{
    readonly Prefs _prefs = new();
    readonly LibVlc _libVlc = new("--no-video-title-show");
    VlcPlayer? _livePlayer;

    DriftApi? _api;
    bool _online;
    bool _recording;
    bool _photoMode;
    bool _laserOn;
    bool _polling;
    readonly DispatcherTimer _pollTimer = new() { Interval = TimeSpan.FromSeconds(3) };
    readonly DispatcherTimer _zoomTimer = new() { Interval = TimeSpan.FromMilliseconds(450) };
    readonly DispatcherTimer _restartTimer = new();
    DateTime _lastFrameCheck = DateTime.MinValue;
    long _lastTime = -1;

    readonly Dictionary<string, string> _settings = new();
    readonly Dictionary<string, string> _cameraSettings = new();
    string _cameraSettingsRaw = "";

    readonly ObservableCollection<MediaEntry> _media = new();
    readonly Dictionary<string, MediaItem> _thumbs = new(StringComparer.OrdinalIgnoreCase);
    readonly SemaphoreSlim _thumbGate = new(3);
    bool _mediaLoaded;
    string _downloadDir;

    readonly StringBuilder _log = new();

    public MainWindow()
    {
        InitializeComponent();

        foreach (var kv in _prefs.All.Where(kv => kv.Key.StartsWith("set_")))
            _settings[kv.Key[4..]] = kv.Value;

        ManualIp.Text = _prefs.Get("last_ip", Discovery.ApIp);
        SsidBox.Text = _prefs.Get("ssid");
        StaticIpBox.Text = _prefs.Get("static_ip");
        RouterBox.Text = _prefs.Get("static_router");
        RtmpUrl.Text = _prefs.Get("rtmp_url");
        AudioUrl.Text = _prefs.Get("audio_url");
        AudioRtsp.Text = _prefs.Get("audio_rtsp");
        AudioSdFile.Text = _prefs.Get("audio_sd", "audio_16K.aac");
        RecName.Text = _prefs.Get("rec_name", "T001");
        RecId.Text = _prefs.Get("rec_id", "L0000001");
        SrcRtsp.IsChecked = _prefs.Get("stream_mode_v2", "direct") == "rtsp";
        SrcRaw.IsChecked = !(SrcRtsp.IsChecked ?? false);
        _downloadDir = _prefs.Get("download_dir",
            Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "DriftX5"));

        foreach (var (v, l) in X5.Resolutions) RtmpRes.Items.Add(new ComboBoxItem { Content = l, Tag = v });
        foreach (var b in X5.Bitrates) RtmpBitrate.Items.Add(new ComboBoxItem { Content = X5.BitrateLabel(b), Tag = b.ToString() });
        SelectByTag(RtmpRes, _prefs.Get("rtmp_res", "3"));
        SelectByTag(RtmpBitrate, _prefs.Get("rtmp_bitrate", "6000000"));

        MediaList.ItemsSource = _media;
        UpdateConf();
        UpdateLaserUi();

        _pollTimer.Tick += async (_, _) => await Poll();
        _zoomTimer.Tick += (_, _) =>
        {
            _zoomTimer.Stop();
            var level = (int)ZoomSlider.Value;
            _prefs.Set("zoom", level.ToString());
            Exec($"dzoom={level}");
        };

        _restartTimer.Tick += (_, _) =>
        {
            _restartTimer.Stop();
            StartLive();
        };

        LiveView.Loaded += (_, _) =>
        {
            _livePlayer = new VlcPlayer(_libVlc);
            // La caméra redémarre son flux quand on lance/arrête un enregistrement ou change de mode :
            // on relance l'aperçu automatiquement dès qu'il s'arrête.
            _livePlayer.EncounteredError += (_, _) => Dispatcher.BeginInvoke(() =>
            {
                PlayerState.Visibility = Visibility.Visible;
                PlayerState.Text = "Flux interrompu, nouvelle tentative…";
                RestartPreview(2000);
            });
            _livePlayer.EndReached += (_, _) => Dispatcher.BeginInvoke(() => RestartPreview(1500));
            _livePlayer.Playing += (_, _) => Dispatcher.BeginInvoke(() => PlayerState.Visibility = Visibility.Collapsed);
            LiveView.MediaPlayer = _livePlayer;
            if (_api != null) StartLive();
        };
    }

    // ================================================================ Utilitaires

    void Message(string text) => MessageText.Text = $"{DateTime.Now:HH:mm:ss}  {text}";

    static void SelectByTag(ComboBox box, string tag)
    {
        foreach (var o in box.Items)
            if (o is ComboBoxItem i && (string)i.Tag == tag) { box.SelectedItem = i; return; }
        if (box.Items.Count > 0) box.SelectedIndex = 0;
    }

    static string TagOf(ComboBox box) => (box.SelectedItem as ComboBoxItem)?.Tag as string ?? "";

    async Task<ApiResult?> Call(string command) => _api == null ? null : await _api.Send(command);

    async void Exec(string command, string? success = null, Action<ApiResult>? after = null)
    {
        var r = await Call(command);
        if (r == null) return;
        if (r.Ok) { if (success != null) Message(success); }
        else Message($"Échec « {command.Split('=')[0]} » : {r.ShortError}");
        after?.Invoke(r);
    }

    void OnLogged(ApiResult r) => Dispatcher.Invoke(() =>
    {
        var head = $"[{r.At:HH:mm:ss}] {r.Command} → {(r.Ok ? $"HTTP {r.Code} · {r.Millis} ms" : r.ShortError)}";
        _log.Insert(0, head + Environment.NewLine + (string.IsNullOrWhiteSpace(r.Body) ? "" : r.Body.Trim() + Environment.NewLine) + Environment.NewLine);
        if (_log.Length > 200_000) _log.Length = 200_000;
        LogText.Text = _log.ToString();
    });

    // ================================================================ Connexion

    async void Search_Click(object sender, RoutedEventArgs e)
    {
        SearchButton.IsEnabled = false;
        SearchStatus.Text = "Recherche…";
        FoundList.Items.Clear();
        await Discovery.Search(
            cam => Dispatcher.Invoke(() =>
            {
                var existing = FoundList.Items.OfType<FoundCamera>().FirstOrDefault(c => c.Ip == cam.Ip);
                if (existing == null) FoundList.Items.Add(cam);
                else if (cam.Via == "Réseau local") FoundList.Items[FoundList.Items.IndexOf(existing)] = cam;
            }),
            err => Dispatcher.Invoke(() => Message(err)));
        SearchButton.IsEnabled = true;
        SearchStatus.Text = FoundList.Items.Count == 0
            ? "Aucune caméra trouvée. Vérifie le Wi-Fi, ou saisis l'adresse IP."
            : $"{FoundList.Items.Count} caméra(s) trouvée(s)";
        if (FoundList.Items.Count > 0) FoundList.SelectedIndex = 0;
    }

    void FoundList_DoubleClick(object sender, MouseButtonEventArgs e) => ConnectSelected_Click(sender, e);

    void ConnectSelected_Click(object sender, RoutedEventArgs e)
    {
        if (FoundList.SelectedItem is FoundCamera cam) Connect(cam.Ip);
        else Message("Sélectionne d'abord une caméra dans la liste");
    }

    void ConnectManual_Click(object sender, RoutedEventArgs e) => Connect(ManualIp.Text);

    void Connect(string ip)
    {
        ip = ip.Trim();
        if (ip.Length == 0) return;
        _api = new DriftApi(ip);
        _api.Logged += OnLogged;
        _prefs.Set("last_ip", ip);
        _online = false;
        _clockChecked = false;
        _media.Clear();
        _mediaLoaded = false;
        ConnectPanel.Visibility = Visibility.Collapsed;
        Tabs.Visibility = Visibility.Visible;
        DisconnectButton.Visibility = Visibility.Visible;
        Tabs.SelectedItem = LiveTab;
        ZoomSlider.Value = int.TryParse(_prefs.Get("zoom", "0"), out var z) ? z : 0;
        _zoomTimer.Stop();
        UpdateHeader();
        BuildSettings();
        StartLive();
        _pollTimer.Start();
        _ = Poll();
    }

    void Disconnect_Click(object sender, RoutedEventArgs e)
    {
        _pollTimer.Stop();
        _livePlayer?.Stop();
        _api = null;
        Tabs.Visibility = Visibility.Collapsed;
        ConnectPanel.Visibility = Visibility.Visible;
        DisconnectButton.Visibility = Visibility.Collapsed;
        ConnectionText.Text = "Non connectée";
    }

    void UpdateHeader()
    {
        if (_api == null) return;
        ConnectionText.Text = $"{_api.Host} · {(_online ? "connectée" : "injoignable…")}";
        ConnectionText.Foreground = _online
            ? new System.Windows.Media.SolidColorBrush(System.Windows.Media.Color.FromRgb(0x9F, 0xC8, 0xFF))
            : new System.Windows.Media.SolidColorBrush(System.Windows.Media.Color.FromRgb(0xFF, 0xA0, 0xA0));
    }

    async Task Poll()
    {
        var api = _api;
        if (api == null || _polling) return;
        _polling = true;
        try
        {
            CheckStall();
            var r = await api.Send("get_camera_status", 3000, false);
            if (api != _api) return;
            _online = r.Ok;
            UpdateHeader();
            if (!r.Ok) return;
            var v = Parsers.KeyValues(r.Body);
            var parts = new List<string>();
            string? Get(params string[] keys) => keys.Select(k => v.TryGetValue(k, out var x) ? x : null).FirstOrDefault(x => x != null);
            var bat = Get("battery", "battary", "bat");
            if (bat != null) parts.Add($"Batterie {bat} %");
            if (double.TryParse(Get("sd_free"), NumberStyles.Any, CultureInfo.InvariantCulture, out var free) &&
                double.TryParse(Get("sd_total"), NumberStyles.Any, CultureInfo.InvariantCulture, out var total) && total > 0)
                parts.Add($"Carte SD : {free / 1048576:0.0} Go libres sur {total / 1048576:0.0} Go");
            else if (Get("sd") is { } sd) parts.Add($"Carte SD {sd} % libre");
            var mode = Get("capture_mode", "mode");
            if (mode != null)
            {
                parts.Add(mode switch { "0" => "Vidéo", "1" => "Photo", "2" => "Timelapse", "3" => "Rafale", _ => $"mode {mode}" });
                _photoMode = mode == "1";
                ModePhoto.IsChecked = _photoMode;
                ModeVideo.IsChecked = !_photoMode;
            }
            var ver = Get("fw_ver", "ver", "version");
            if (ver != null) parts.Add($"firmware {ver}");
            SyncFromStatus(v);
            StatusText.Text = parts.Count > 0 ? string.Join("  ·  ", parts) : r.Body.Trim();
            if (int.TryParse(Get("rec_time"), out var rec))
            {
                _recording = rec > 0;
                RecBadge.Text = rec > 0 ? $"● REC {TimeSpan.FromSeconds(rec):mm\\:ss}" : "● REC";
            }
            UpdateRecordUi();
        }
        finally
        {
            _polling = false;
        }
    }

    bool _clockChecked;

    /// <summary>Réglages réels lus dans get_camera_status, et heure corrigée si elle dérive.</summary>
    void SyncFromStatus(Dictionary<string, string> v)
    {
        var changed = false;
        void Put(string from, string to)
        {
            if (v.TryGetValue(from, out var x) && (!_settings.TryGetValue(to, out var old) || old != x)) { _settings[to] = x; changed = true; }
        }
        Put("res", "video_res");
        Put("framerate", "video_framerate");
        Put("bitrate", "video_bitrate");
        Put("mic", "mic_sensitivity");
        foreach (var k in new[] { "stream_res", "stream_framerate", "stream_bitrate", "dzoom", "filter", "exposure", "led", "fov",
                     "thm", "stamp", "eis", "speaker_volume", "iso", "voice", "language", "cardv", "cardv_interval",
                     "video_timelapse", "video_timelapse_interval" })
            Put(k, k);
        if (changed && !SettingsPanel.IsKeyboardFocusWithin && !SettingsPanel.IsMouseOver) BuildSettings();

        if (!_clockChecked)
        {
            _clockChecked = true;
            if (v.TryGetValue("time", out var t) &&
                DateTime.TryParseExact(t, "yyyy-MM-dd HH:mm:ss", CultureInfo.InvariantCulture, DateTimeStyles.None, out var cam) &&
                Math.Abs((cam - DateTime.Now).TotalSeconds) > 120)
            {
                var now = DateTime.Now.ToString("yyyy-MM-dd_HH:mm:ss", CultureInfo.InvariantCulture);
                Exec($"set_time={now}", "Heure de la caméra corrigée");
            }
        }
    }

    void UpdateRecordUi()
    {
        RecBadge.Visibility = _recording ? Visibility.Visible : Visibility.Collapsed;
        RecordButton.Content = _recording ? "■  Arrêter" : "●  Enregistrer";
        RecordButton.Background = _recording
            ? new System.Windows.Media.SolidColorBrush(System.Windows.Media.Color.FromRgb(0xF2, 0xB8, 0xB5))
            : System.Windows.SystemColors.ControlBrush;
    }

    // ---------- Configuration Wi-Fi de la caméra (mode 2)

    void Conf_Changed(object sender, RoutedEventArgs e) => UpdateConf();

    string ConfText_()
    {
        var sb = new StringBuilder();
        sb.AppendLine($"router_ssid={SsidBox.Text.Trim()}");
        sb.AppendLine($"router_password={PasswordBox.Password}");
        var ip = StaticIpBox.Text.Trim();
        if (ip.Length > 0)
        {
            var router = RouterBox.Text.Trim();
            if (router.Length == 0 && ip.Contains('.')) router = ip[..ip.LastIndexOf('.')] + ".1";
            sb.AppendLine($"static_ip={ip}");
            sb.AppendLine($"static_router={router}");
            sb.AppendLine("static_netmask=255.255.255.0");
        }
        sb.AppendLine("stream_type=rtsp");
        sb.AppendLine("stream_resolution=1080P");
        sb.AppendLine("stream_bitrate=6000000");
        sb.AppendLine("stream_framerate=30");
        return sb.ToString();
    }

    void UpdateConf()
    {
        if (ConfText == null) return;
        ConfText.Text = ConfText_().Replace($"router_password={PasswordBox.Password}", "router_password=" + new string('•', PasswordBox.Password.Length));
    }

    bool ConfValid()
    {
        var ssid = SsidBox.Text.Trim();
        var pwd = PasswordBox.Password;
        if (ssid.Length == 0 || ssid.Contains('|')) { Message("Indique le nom du Wi-Fi"); return false; }
        if (pwd.Length != 0 && (pwd.Length < 8 || pwd.Length > 64)) { Message("Le mot de passe doit faire 8 à 64 caractères"); return false; }
        _prefs.Set("ssid", ssid);
        _prefs.Set("static_ip", StaticIpBox.Text.Trim());
        _prefs.Set("static_router", RouterBox.Text.Trim());
        return true;
    }

    void ShowQr_Click(object sender, RoutedEventArgs e)
    {
        if (!ConfValid()) return;
        using var gen = new QRCodeGenerator();
        using var data = gen.CreateQrCode($"17|{SsidBox.Text.Trim()}|{PasswordBox.Password}|rtsp", QRCodeGenerator.ECCLevel.M);
        var png = new PngByteQRCode(data).GetGraphic(12);
        var bmp = new BitmapImage();
        bmp.BeginInit();
        bmp.CacheOption = BitmapCacheOption.OnLoad;
        bmp.StreamSource = new MemoryStream(png);
        bmp.EndInit();
        QrImage.Source = bmp;
        QrImage.Visibility = Visibility.Visible;
        QrHint.Visibility = Visibility.Visible;
    }

    void SaveConf_Click(object sender, RoutedEventArgs e)
    {
        if (!ConfValid()) return;
        var dlg = new SaveFileDialog { FileName = "fmcam.conf", Filter = "Fichier de configuration (*.conf)|*.conf|Tous les fichiers|*.*" };
        if (dlg.ShowDialog(this) != true) return;
        try
        {
            File.WriteAllText(dlg.FileName, ConfText_().Replace("\r\n", "\n"), new UTF8Encoding(false));
            Message("fmcam.conf enregistré : copie-le à la racine de la carte SD");
        }
        catch (Exception ex)
        {
            Message($"Échec de l'enregistrement : {ex.Message}");
        }
    }

    // ================================================================ Live

    int _liveGeneration;

    async void StartLive()
    {
        if (_livePlayer == null || _api == null) return;
        var gen = ++_liveGeneration;
        var api = _api;
        _livePlayer.Stop();
        PlayerState.Visibility = Visibility.Visible;
        var direct = SrcRaw.IsChecked == true;
        if (direct)
        {
            // Comme l'app officielle : démarrer le viseur (port 7878), puis lire le port 8001.
            PlayerState.Text = "Démarrage de l'aperçu…";
            await AmbaSession.StartViewfinder(api.Host, (cmd, body, ok) =>
                OnLogged(new ApiResult(cmd, ok ? 200 : -1, body, ok ? null : "refusé ou sans réponse", 0, DateTime.Now)));
            if (gen != _liveGeneration || api != _api || _livePlayer == null) return;
        }
        PlayerState.Text = "Connexion au flux…";
        var media = direct
            ? new VlcMedia(_libVlc, new Uri(api.RawH264Url), ":demux=h264", ":network-caching=300")
            : new VlcMedia(_libVlc, new Uri(api.RtspUrl), ":rtsp-tcp", ":network-caching=300");
        _livePlayer.Play(media);
        media.Dispose();
    }

    void RestartPreview(int delayMs)
    {
        if (_api == null) return;
        _restartTimer.Stop();
        _restartTimer.Interval = TimeSpan.FromMilliseconds(Math.Max(50, delayMs));
        _restartTimer.Start();
    }

    /// <summary>Appelé à chaque interrogation de la caméra : relance si l'image n'avance plus.</summary>
    void CheckStall()
    {
        var p = _livePlayer;
        if (p == null || _api == null || !LiveTab.IsSelected) return;
        var t = p.Time;
        var now = DateTime.UtcNow;
        if (p.IsPlaying && t == _lastTime && (now - _lastFrameCheck).TotalSeconds >= 5)
        {
            RestartPreview(100);
            _lastFrameCheck = now;
        }
        else if (t != _lastTime)
        {
            _lastTime = t;
            _lastFrameCheck = now;
        }
    }

    void Source_Click(object sender, RoutedEventArgs e)
    {
        _prefs.Set("stream_mode_v2", SrcRaw.IsChecked == true ? "direct" : "rtsp");
        StartLive();
    }

    void Reload_Click(object sender, RoutedEventArgs e) => StartLive();

    void Mode_Click(object sender, RoutedEventArgs e)
    {
        var photo = ModePhoto.IsChecked == true;
        Exec(photo ? "switch_photo_mode" : "switch_video_mode", after: r =>
        {
            if (r.Ok) _photoMode = photo;
            RestartPreview(1500);
        });
    }

    async void Record_Click(object sender, RoutedEventArgs e)
    {
        if (_recording)
        {
            var r = await Call("stop_record");
            if (r == null) return;
            if (r.Ok) _recording = false; else Message($"Arrêt impossible : {r.ShortError}");
        }
        else
        {
            if (_photoMode)
            {
                await Call("switch_video_mode");
                _photoMode = false;
                ModeVideo.IsChecked = true;
                await Task.Delay(400);
            }
            var r = await Call("start_record");
            if (r == null) return;
            if (r.Ok) _recording = true; else Message($"Enregistrement impossible : {r.ShortError}");
        }
        UpdateRecordUi();
        RestartPreview(1500);
    }

    async void Photo_Click(object sender, RoutedEventArgs e)
    {
        if (!_photoMode)
        {
            await Call("switch_photo_mode");
            _photoMode = true;
            ModePhoto.IsChecked = true;
            await Task.Delay(500);
        }
        var r = await Call("take_photo");
        if (r != null) Message(r.Ok ? "Photo prise" : $"Photo impossible : {r.ShortError}");
        RestartPreview(1500);
    }

    void Zoom_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (ZoomLabel == null) return;
        ZoomLabel.Text = $"Zoom numérique : {(int)ZoomSlider.Value}";
        if (_api == null) return;
        _zoomTimer.Stop();
        _zoomTimer.Start();
    }

    void RecordNamed_Click(object sender, RoutedEventArgs e)
    {
        var name = RecName.Text.Trim();
        var id = RecId.Text.Trim();
        if (name.Length == 0 || id.Length == 0 || !(name + id).All(c => c < 128 && char.IsLetterOrDigit(c)))
        {
            Message("Nom et ID : lettres et chiffres uniquement");
            return;
        }
        _prefs.Set("rec_name", name);
        _prefs.Set("rec_id", id);
        Exec($"record_with_param={name}&sec_id={id}", $"Enregistrement « {name}_{id} » lancé", r =>
        {
            if (r.Ok) { _recording = true; UpdateRecordUi(); }
            RestartPreview(1500);
        });
    }

    void MediaInfo_Click(object sender, RoutedEventArgs e) => Exec("mediaInfo", "Réponse dans l'onglet Console");

    // ---------- Laser et haut-parleur (noms non documentés par Drift)

    string? Detect(params string[] hints) =>
        _cameraSettings.Keys.FirstOrDefault(k => hints.Any(h => k.Contains(h, StringComparison.OrdinalIgnoreCase)));

    string LaserKey => NonEmpty(_prefs.Get("laser_key")) ?? Detect("laser", "light", "pointer") ?? "laser";
    string SpeakerKey => NonEmpty(_prefs.Get("speaker_key")) ?? Detect("speaker", "volume", "vol") ?? "speaker_volume";
    static string? NonEmpty(string s) => string.IsNullOrWhiteSpace(s) ? null : s.Trim();

    void UpdateLaserUi() =>
        LaserCheck.Visibility = string.IsNullOrWhiteSpace(_prefs.Get("laser_key")) ? Visibility.Collapsed : Visibility.Visible;

    bool _probing;

    async void ProbeLaser_Click(object sender, RoutedEventArgs e)
    {
        if (_probing || _api == null) return;
        _probing = true;
        var accepted = new List<string>();
        for (var i = 0; i < X5.LaserCandidates.Length; i++)
        {
            var name = X5.LaserCandidates[i];
            ProbeState.Text = $"Essai {i + 1}/{X5.LaserCandidates.Length} : {name}=1";
            var r = await Call($"{name}=1");
            if (r == null) break;
            if (r.Ok) accepted.Add(name);
            await Task.Delay(250);
        }
        _probing = false;
        if (accepted.Count == 0)
        {
            ProbeState.Text = "Aucun nom accepté : le laser n'est pas commandable par le Wi-Fi avec ces noms.";
        }
        else
        {
            _prefs.Set("laser_key", accepted[0]);
            _laserOn = true;
            LaserCheck.IsChecked = true;
            ProbeState.Text = $"Acceptée(s) : {string.Join(", ", accepted)}. Le point rouge s'est-il allumé ?";
        }
        UpdateLaserUi();
    }

    void ForgetLaser_Click(object sender, RoutedEventArgs e)
    {
        _prefs.Set("laser_key", "");
        ProbeState.Text = "Commande du laser oubliée.";
        UpdateLaserUi();
    }

    void Laser_Click(object sender, RoutedEventArgs e)
    {
        var on = LaserCheck.IsChecked == true;
        Exec($"{LaserKey}={(on ? 1 : 0)}", after: r =>
        {
            if (r.Ok) _laserOn = on;
            LaserCheck.IsChecked = _laserOn;
        });
    }

    // ================================================================ Réglages

    void ReadSettings_Click(object sender, RoutedEventArgs e) => ReadSettings();

    void ReadSettings()
    {
        Exec("get_camera_setting", after: r =>
        {
            if (!r.Ok) return;
            _cameraSettingsRaw = r.Body;
            _cameraSettings.Clear();
            foreach (var (k, v) in Parsers.KeyValues(r.Body).Where(x => x.Key is not ("status" or "errmsg")))
            {
                _cameraSettings[k] = v;
                _settings[k == "mic" ? "mic_sensitivity" : k] = v;
            }
            if (_cameraSettings.TryGetValue(LaserKey, out var l)) { _laserOn = l == "1"; LaserCheck.IsChecked = _laserOn; }
            BuildSettings();
        });
    }

    void SetSetting(string key, string value)
    {
        Exec($"{key}={value}", after: r =>
        {
            if (!r.Ok) return;
            _settings[key] = value;
            _prefs.Set("set_" + key, value);
        });
    }

    void SyncClock_Click(object sender, RoutedEventArgs e)
    {
        var now = DateTime.Now.ToString("yyyy-MM-dd_HH:mm:ss", CultureInfo.InvariantCulture);
        Exec($"set_time={now}", $"Heure réglée : {now.Replace('_', ' ')}");
    }

    string? S(string key) => _settings.TryGetValue(key, out var v) ? v : null;

    void BuildSettings()
    {
        var p = SettingsPanel;
        p.Children.Clear();

        var image = Group(p, "Image");
        Choice(image, "Exposition", "exposure", X5.Exposures);
        Choice(image, "Filtre", "filter", X5.Filters);
        Choice(image, "Champ de vision", "fov", X5.Fovs);
        Choice(image, "ISO", "iso", X5.Isos);
        Switch(image, "Stabilisation (EIS)", "eis", defaultOn: false);

        var video = Group(p, "Enregistrement vidéo");
        Choice(video, "Résolution", "video_res", X5.Resolutions, rebuild: true);
        var rates = S("video_res") is { } res && X5.VideoFrameRates.TryGetValue(res, out var rr)
            ? rr : new[] { 24, 25, 30, 50, 60, 100, 120, 240 };
        Choice(video, "Images par seconde", "video_framerate", rates.Select(x => (x.ToString(), x.ToString())).ToArray());
        Choice(video, "Débit", "video_bitrate", X5.Bitrates.Select(b => (b.ToString(), X5.BitrateLabel(b))).ToArray());
        Switch(video, "Enregistrement en boucle", "cardv", defaultOn: false, rebuild: true);
        if (S("cardv") == "1") Choice(video, "Durée des segments", "cardv_interval", X5.LoopIntervals);
        Switch(video, "Timelapse vidéo", "video_timelapse", defaultOn: false, rebuild: true);
        if (S("video_timelapse") == "1") Choice(video, "Intervalle du timelapse", "video_timelapse_interval", X5.TimelapseIntervals);

        var stream = Group(p, "Aperçu / diffusion en direct");
        Hint(stream, "Doc Drift pour la X5 : 1080p, 6 000 000, 30 i/s recommandés.");
        Choice(stream, "Résolution du flux", "stream_res", X5.Resolutions);
        Choice(stream, "Images par seconde", "stream_framerate", new[] { ("30", "30"), ("60", "60") });
        Choice(stream, "Débit du flux", "stream_bitrate", X5.Bitrates.Select(b => (b.ToString(), X5.BitrateLabel(b))).ToArray());

        var sound = Group(p, "Son");
        Choice(sound, "Sensibilité du micro", "mic_sensitivity", X5.Levels0To5);
        Choice(sound, "Volume du haut-parleur (bips, annonces)", SpeakerKey, X5.SpeakerVolumes);
        Switch(sound, "Commande vocale (« Drift, … »)", "voice", defaultOn: true);

        var misc = Group(p, "Divers");
        Switch(misc, "Voyant LED", "led", defaultOn: true);
        Switch(misc, "Date et heure incrustées", "stamp", defaultOn: false);
        Switch(misc, "Générer des miniatures", "thm", defaultOn: false);

        BuildRawSettings(Group(p, "Tous les réglages de la caméra"));

        var cam = Group(p, "Caméra");
        var row = new WrapPanel();
        row.Children.Add(Danger("Réinitialiser", "Réinitialiser les réglages ?", "La caméra reviendra à ses réglages d'usine.", "reset_setting"));
        row.Children.Add(Danger("Redémarrer", "Redémarrer la caméra ?", "La connexion sera coupée le temps du redémarrage.", "reboot"));
        row.Children.Add(Danger("Éteindre", "Éteindre la caméra ?", "Il faudra la rallumer à la main.", "power_off"));
        cam.Children.Add(row);
    }

    static StackPanel Group(Panel parent, string title)
    {
        var inner = new StackPanel();
        parent.Children.Add(new GroupBox { Header = title, Content = inner });
        return inner;
    }

    static void Hint(Panel parent, string text) =>
        parent.Children.Add(new TextBlock { Text = text, Style = (Style)Application.Current.FindResource("Hint") });

    void Choice(Panel parent, string label, string key, (string Value, string Label)[] options, bool rebuild = false)
    {
        parent.Children.Add(new TextBlock { Text = label, Style = (Style)Application.Current.FindResource("Label") });
        var wrap = new WrapPanel();
        var current = S(key);
        foreach (var (value, text) in options)
        {
            var rb = new RadioButton { Content = text, GroupName = "g_" + key, IsChecked = value == current };
            rb.Click += (_, _) =>
            {
                Exec($"{key}={value}", after: r =>
                {
                    if (!r.Ok) return;
                    _settings[key] = value;
                    _prefs.Set("set_" + key, value);
                    if (rebuild) BuildSettings();
                });
            };
            wrap.Children.Add(rb);
        }
        parent.Children.Add(wrap);
    }

    void Switch(Panel parent, string label, string key, bool defaultOn, bool rebuild = false)
    {
        var cb = new CheckBox { Content = label, IsChecked = S(key) is { } v ? v != "0" : defaultOn };
        cb.Click += (_, _) =>
        {
            var value = cb.IsChecked == true ? "1" : "0";
            Exec($"{key}={value}", after: r =>
            {
                if (r.Ok)
                {
                    _settings[key] = value;
                    _prefs.Set("set_" + key, value);
                    if (rebuild) BuildSettings();
                }
                else cb.IsChecked = !(cb.IsChecked == true);
            });
        };
        parent.Children.Add(cb);
    }

    Button Danger(string text, string title, string question, string command)
    {
        var b = new Button { Content = text };
        b.Click += (_, _) =>
        {
            if (MessageBox.Show(this, question, title, MessageBoxButton.OKCancel, MessageBoxImage.Warning) == MessageBoxResult.OK)
                Exec(command, "Commande envoyée");
        };
        return b;
    }

    void BuildRawSettings(StackPanel panel)
    {
        Hint(panel, "Valeurs brutes lues avec get_camera_setting. Modifie une valeur puis clique sur Envoyer. Sert pour les réglages que Drift ne documente pas.");
        if (_cameraSettings.Count == 0)
            Hint(panel, string.IsNullOrWhiteSpace(_cameraSettingsRaw) ? "Rien de lu pour l'instant : clique sur « Relire la caméra »." : _cameraSettingsRaw);

        foreach (var (k, v) in _cameraSettings.OrderBy(x => x.Key))
        {
            var row = new DockPanel { Margin = new Thickness(0, 1, 0, 1) };
            var key = new TextBlock { Text = k, Width = 220, FontFamily = new System.Windows.Media.FontFamily("Consolas"), VerticalAlignment = VerticalAlignment.Center };
            var box = new TextBox { Text = v, Width = 160, FontFamily = new System.Windows.Media.FontFamily("Consolas") };
            var send = new Button { Content = "Envoyer", Margin = new Thickness(8, 0, 0, 0), Padding = new Thickness(8, 2, 8, 2) };
            send.Click += (_, _) =>
            {
                var value = box.Text.Trim();
                SetSetting(k, value);
                _cameraSettings[k] = value;
            };
            DockPanel.SetDock(key, Dock.Left);
            DockPanel.SetDock(box, Dock.Left);
            row.Children.Add(key);
            row.Children.Add(box);
            row.Children.Add(send);
            row.HorizontalAlignment = HorizontalAlignment.Left;
            panel.Children.Add(row);
        }

        panel.Children.Add(new TextBlock { Text = "Noms de commande (si la détection automatique se trompe)", Style = (Style)Application.Current.FindResource("Label") });
        panel.Children.Add(NameOverride("Laser", "laser_key", () => LaserKey));
        panel.Children.Add(NameOverride("Haut-parleur", "speaker_key", () => SpeakerKey));
    }

    UIElement NameOverride(string label, string prefKey, Func<string> effective)
    {
        var row = new StackPanel { Orientation = Orientation.Horizontal };
        row.Children.Add(new TextBlock { Text = label, Width = 120, VerticalAlignment = VerticalAlignment.Center });
        var box = new TextBox { Text = _prefs.Get(prefKey), Width = 200 };
        var info = new TextBlock { Text = $"utilisé : {effective()}", Margin = new Thickness(8, 0, 0, 0), VerticalAlignment = VerticalAlignment.Center, Foreground = System.Windows.Media.Brushes.Gray };
        box.LostFocus += (_, _) =>
        {
            _prefs.Set(prefKey, box.Text.Trim());
            info.Text = $"utilisé : {effective()}";
        };
        row.Children.Add(box);
        row.Children.Add(info);
        return row;
    }

    // ================================================================ Galerie

    void Tabs_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (e.Source != Tabs || _api == null) return;
        if (Tabs.SelectedItem == GalleryTab && !_mediaLoaded) LoadMedia();
        if (Tabs.SelectedItem is TabItem t && (t.Header as string)?.Contains("Réglages") == true && _cameraSettings.Count == 0) ReadSettings();
    }

    void LoadMedia_Click(object sender, RoutedEventArgs e) => LoadMedia();

    async void LoadMedia()
    {
        var api = _api;
        if (api == null) return;
        _mediaLoaded = true;
        GalleryInfo.Text = "Chargement…";
        var raw = new StringBuilder();
        var items = new List<MediaItem>();

        var rf = await api.Send("list_folders=/tmp/SD0/DCIM");
        raw.AppendLine($"list_folders → {(string.IsNullOrWhiteSpace(rf.Body) ? rf.ShortError : rf.Body)}").AppendLine();
        var folders = Parsers.Folders(rf.Body);

        var rr = await api.Send("list_files=/tmp/SD0/DCIM");
        raw.AppendLine($"list_files → {(string.IsNullOrWhiteSpace(rr.Body) ? rr.ShortError : rr.Body)}").AppendLine();
        items.AddRange(Parsers.Files(rr.Body, folders.Count == 1 ? folders[0] : null));
        folders = folders.Concat(items.Select(i => i.Folder)).Distinct().ToList();

        if (items.Count == 0)
        {
            foreach (var f in folders)
            {
                var r = await api.Send($"list_files=/tmp/SD0/DCIM/{f}");
                raw.AppendLine($"list_files {f} → {(string.IsNullOrWhiteSpace(r.Body) ? r.ShortError : r.Body)}").AppendLine();
                items.AddRange(Parsers.Files(r.Body, f));
            }
        }
        if (items.Count == 0)
        {
            var index = await api.Get("/DCIM/");
            var dirs = index.Ok ? Parsers.Hrefs(index.Body).Where(d => Parsers.Folders(d).Count > 0) : Enumerable.Empty<string>();
            foreach (var d in dirs.Concat(folders).Distinct())
            {
                var page = await api.Get($"/DCIM/{d}/");
                if (page.Ok) items.AddRange(Parsers.Files(string.Join("\n", Parsers.Hrefs(page.Body)), d));
            }
        }
        if (api != _api) return;

        items = items.Distinct().ToList();
        _thumbs.Clear();
        foreach (var t in items.Where(i => i.Extension == "thm")) _thumbs[t.BaseName] = t;
        _media.Clear();
        foreach (var m in items.Where(i => i.Extension != "thm").OrderByDescending(i => i.Folder).ThenByDescending(i => i.Name))
        {
            var entry = new MediaEntry(m);
            _media.Add(entry);
            _ = LoadThumb(entry);
        }
        MediaRawText.Text = raw.ToString();
        GalleryInfo.Text = $"{_media.Count} fichier(s) · destination : {_downloadDir}";
        if (_media.Count == 0) Message("Aucun fichier trouvé (voir le détail technique en bas)");
    }

    string? ThumbUrl(MediaItem m)
    {
        if (_api == null) return null;
        if (m.IsPhoto) return _api.FileUrl(m);
        return _thumbs.TryGetValue(m.BaseName, out var t) ? _api.FileUrl(t) : null;
    }

    async Task LoadThumb(MediaEntry entry)
    {
        var url = ThumbUrl(entry.Item);
        if (url == null) return;
        await _thumbGate.WaitAsync();
        try
        {
            var bytes = await DriftApi.Http.GetByteArrayAsync(url);
            entry.Thumb = Decode(bytes, 240);
        }
        catch
        {
            // vignette indisponible : on garde l'icône
        }
        finally
        {
            _thumbGate.Release();
        }
    }

    static BitmapSource Decode(byte[] bytes, int width)
    {
        var bmp = new BitmapImage();
        bmp.BeginInit();
        bmp.CacheOption = BitmapCacheOption.OnLoad;
        if (width > 0) bmp.DecodePixelWidth = width;
        bmp.StreamSource = new MemoryStream(bytes);
        bmp.EndInit();
        bmp.Freeze();
        return bmp;
    }

    List<MediaItem> Selected() => MediaList.SelectedItems.OfType<MediaEntry>().Select(x => x.Item).ToList();

    void DownloadSelected_Click(object sender, RoutedEventArgs e)
    {
        var items = Selected();
        if (items.Count == 0) { Message("Sélectionne des fichiers (Ctrl/Maj + clic pour plusieurs)"); return; }
        Download(items);
    }

    void DeleteSelected_Click(object sender, RoutedEventArgs e)
    {
        var items = Selected();
        if (items.Count == 0) { Message("Sélectionne des fichiers à supprimer"); return; }
        ConfirmDelete(items);
    }

    void ChooseFolder_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new OpenFolderDialog { InitialDirectory = Directory.Exists(_downloadDir) ? _downloadDir : null, Title = "Dossier où enregistrer les fichiers" };
        if (dlg.ShowDialog(this) != true) return;
        _downloadDir = dlg.FolderName;
        _prefs.Set("download_dir", _downloadDir);
        GalleryInfo.Text = $"{_media.Count} fichier(s) · destination : {_downloadDir}";
    }

    async void Download(List<MediaItem> items)
    {
        var api = _api;
        if (api == null) return;
        Directory.CreateDirectory(_downloadDir);
        var ok = 0;
        for (var i = 0; i < items.Count; i++)
        {
            var item = items[i];
            var label = $"{i + 1}/{items.Count} · {item.Name}";
            try
            {
                using var resp = await DriftApi.Http.GetAsync(api.FileUrl(item), HttpCompletionOption.ResponseHeadersRead);
                resp.EnsureSuccessStatusCode();
                var total = resp.Content.Headers.ContentLength ?? -1;
                var target = Path.Combine(_downloadDir, item.Name);
                await using (var input = await resp.Content.ReadAsStreamAsync())
                await using (var output = File.Create(target))
                {
                    var buf = new byte[1 << 16];
                    long done = 0, last = 0;
                    int n;
                    while ((n = await input.ReadAsync(buf)) > 0)
                    {
                        await output.WriteAsync(buf.AsMemory(0, n));
                        done += n;
                        if (total > 0 && done - last > 512 * 1024)
                        {
                            last = done;
                            Message($"Téléchargement {label} · {done * 100 / total} %");
                        }
                    }
                }
                ok++;
            }
            catch (Exception ex)
            {
                Message($"Échec {item.Name} : {ex.Message}");
            }
        }
        Message($"{ok} fichier(s) enregistré(s) dans {_downloadDir}");
    }

    void ConfirmDelete(List<MediaItem> items, Window? owner = null, Action? onDone = null)
    {
        var q = $"Supprimer {items.Count} fichier(s) de la carte SD de la caméra ? Cette action est définitive.";
        if (MessageBox.Show(owner ?? this, q, "Supprimer", MessageBoxButton.OKCancel, MessageBoxImage.Warning) != MessageBoxResult.OK) return;
        Delete(items, onDone);
    }

    async void Delete(List<MediaItem> items, Action? onDone)
    {
        var failed = 0;
        foreach (var item in items)
        {
            var r = await Call($"delete_media_file={item.Path}");
            if (r == null) break;
            if (r.Ok)
            {
                var entry = _media.FirstOrDefault(x => x.Item == item);
                if (entry != null) _media.Remove(entry);
                if (_thumbs.Remove(item.BaseName, out var thm)) await Call($"delete_media_file={thm.Path}");
            }
            else failed++;
        }
        Message(failed == 0 ? $"{items.Count} fichier(s) supprimé(s)" : $"{failed} suppression(s) en échec");
        onDone?.Invoke();
    }

    void MediaList_DoubleClick(object sender, MouseButtonEventArgs e)
    {
        if (MediaList.SelectedItem is MediaEntry entry) OpenViewer(entry.Item);
    }

    void OpenViewer(MediaItem item)
    {
        if (_api == null) return;
        var url = _api.FileUrl(item);
        var win = new Window
        {
            Title = item.Path,
            Width = 1100,
            Height = 720,
            Owner = this,
            Background = System.Windows.Media.Brushes.Black,
        };
        var dock = new DockPanel();
        var bar = new StackPanel { Orientation = Orientation.Horizontal, Background = System.Windows.Media.Brushes.White, Margin = new Thickness(0) };
        DockPanel.SetDock(bar, Dock.Bottom);
        var dl = new Button { Content = "Télécharger", Margin = new Thickness(10, 8, 6, 8) };
        dl.Click += (_, _) => Download(new List<MediaItem> { item });
        var del = new Button { Content = "Supprimer", Margin = new Thickness(6, 8, 6, 8) };
        del.Click += (_, _) => ConfirmDelete(new List<MediaItem> { item }, win, () => win.Close());
        var close = new Button { Content = "Fermer", Margin = new Thickness(6, 8, 6, 8) };
        close.Click += (_, _) => win.Close();
        bar.Children.Add(dl);
        bar.Children.Add(del);
        bar.Children.Add(close);
        dock.Children.Add(bar);

        if (item.IsVideo)
        {
            var player = new VlcPlayer(_libVlc);
            var view = new VideoView();
            view.Loaded += (_, _) =>
            {
                view.MediaPlayer = player;
                using var media = new VlcMedia(_libVlc, new Uri(url), ":network-caching=1000");
                player.Play(media);
            };
            var controls = new StackPanel { Orientation = Orientation.Horizontal };
            var pause = new Button { Content = "Lecture / pause", Margin = new Thickness(6, 8, 6, 8) };
            pause.Click += (_, _) => player.Pause();
            var back = new Button { Content = "−10 s", Margin = new Thickness(6, 8, 6, 8) };
            back.Click += (_, _) => player.Time = Math.Max(0, player.Time - 10_000);
            var fwd = new Button { Content = "+10 s", Margin = new Thickness(6, 8, 6, 8) };
            fwd.Click += (_, _) => player.Time += 10_000;
            bar.Children.Insert(0, fwd);
            bar.Children.Insert(0, back);
            bar.Children.Insert(0, pause);
            win.Closed += (_, _) =>
            {
                var p = player;
                Task.Run(() => { p.Stop(); p.Dispose(); });
            };
            dock.Children.Add(view);
        }
        else
        {
            var image = new Image { Stretch = System.Windows.Media.Stretch.Uniform };
            var loading = new TextBlock { Text = "Chargement…", Foreground = System.Windows.Media.Brushes.White, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
            var grid = new Grid();
            grid.Children.Add(loading);
            grid.Children.Add(image);
            dock.Children.Add(grid);
            _ = Task.Run(async () =>
            {
                try
                {
                    var bytes = await DriftApi.Http.GetByteArrayAsync(url);
                    var bmp = Decode(bytes, 0);
                    Dispatcher.Invoke(() => { image.Source = bmp; loading.Visibility = Visibility.Collapsed; });
                }
                catch (Exception ex)
                {
                    Dispatcher.Invoke(() => loading.Text = $"Image indisponible : {ex.Message}");
                }
            });
        }
        win.Content = dock;
        win.Show();
    }

    // ================================================================ Diffusion

    void StartRtmp_Click(object sender, RoutedEventArgs e)
    {
        var url = RtmpUrl.Text.Trim();
        var address = url.Replace("rtmp://", "", StringComparison.OrdinalIgnoreCase).Replace("&", "***");
        if (address.Length == 0) { Message("Indique l'adresse du serveur RTMP"); return; }
        var res = TagOf(RtmpRes);
        var bitrate = TagOf(RtmpBitrate);
        _prefs.Set("rtmp_url", url);
        _prefs.Set("rtmp_res", res);
        _prefs.Set("rtmp_bitrate", bitrate);
        Exec($"start_rtmp_with_param={address}&stream_res={res}&stream_bitrate={bitrate}", "Diffusion RTMP lancée", r =>
        {
            if (r.Ok) RtmpState.Text = "● Diffusion en cours";
        });
    }

    void StopRtmp_Click(object sender, RoutedEventArgs e) =>
        Exec("stop_rtmp", "Diffusion arrêtée", r => { if (r.Ok) RtmpState.Text = "Diffusion arrêtée"; });

    void PlaySd_Click(object sender, RoutedEventArgs e)
    {
        var name = AudioSdFile.Text.Trim().Replace("/tmp/SD0/", "").TrimStart('/');
        if (name.Length == 0) return;
        _prefs.Set("audio_sd", name);
        Exec($"play_audio_file=/tmp/SD0/{name}", "Lecture lancée sur la caméra");
    }

    void StopSd_Click(object sender, RoutedEventArgs e) => Exec("stop_play_audio_file", "Lecture arrêtée");

    async void PlayRemote_Click(object sender, RoutedEventArgs e)
    {
        var url = AudioUrl.Text.Trim();
        if (url.Length == 0) return;
        _prefs.Set("audio_url", url);
        long? size = long.TryParse(AudioSize.Text.Trim(), out var s) ? s : null;
        if (size == null)
        {
            try
            {
                using var req = new HttpRequestMessage(HttpMethod.Head, url);
                using var resp = await DriftApi.Http.SendAsync(req);
                size = resp.Content.Headers.ContentLength;
            }
            catch
            {
                // on demandera la taille
            }
        }
        if (size is not > 0) { Message("Taille du fichier inconnue : saisis-la en octets"); return; }
        Exec($"play_audio_url={Uri.EscapeDataString(url)}&file_size={size}", $"Lecture lancée ({size} octets)");
    }

    async void PlayRtspAudio_Click(object sender, RoutedEventArgs e)
    {
        var url = AudioRtsp.Text.Trim();
        if (url.Length == 0) return;
        _prefs.Set("audio_rtsp", url);
        var r1 = await Call($"rtsp_url={url}");
        if (r1 == null) return;
        if (!r1.Ok) { Message($"Échec rtsp_url : {r1.ShortError}"); return; }
        Exec($"start_rtsp={url}", "Lecture du flux audio lancée");
    }

    void StopRtspAudio_Click(object sender, RoutedEventArgs e) => Exec("stop_rtsp", "Flux audio arrêté");

    // ================================================================ Console

    void ConsoleSend_Click(object sender, RoutedEventArgs e)
    {
        var c = ConsoleCommand.Text.Trim();
        if (c.Length > 0) Exec(c);
    }

    void ConsoleCommand_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter) ConsoleSend_Click(sender, e);
    }

    void Quick_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: string cmd }) Exec(cmd);
    }

    void CopyLog_Click(object sender, RoutedEventArgs e)
    {
        Clipboard.SetText(_log.ToString());
        Message("Journal copié");
    }

    void ClearLog_Click(object sender, RoutedEventArgs e)
    {
        _log.Clear();
        LogText.Text = "";
    }

    void Window_Closing(object? sender, CancelEventArgs e)
    {
        _pollTimer.Stop();
        try
        {
            _livePlayer?.Stop();
            _livePlayer?.Dispose();
            _libVlc.Dispose();
        }
        catch
        {
            // fermeture
        }
    }
}
