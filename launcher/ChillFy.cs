// ChillFy.exe: start ChillFy instead of Spotify.
//
//  * The download server (downloader\server.js) starts in the background with no window.
//    It lives in a job object, so node and anything it starts (yt-dlp, ffmpeg) stop with ChillFy.
//  * Spotify gets the ChillFy patch (themes, ad blocking, downloads) if it doesn't have this one
//    yet, and opens.
//  * ChillFy waits in the tray while Spotify runs. When Spotify closes it finishes any queued
//    downloads, stops the server and exits.
//  * It checks the update manifest (manifest.json) for a newer ChillFy.exe, downloads it, checks
//    its size, SHA-256 and version, and swaps itself in when you choose "Restart now".
//
// Two layouts:
//  * folder mode: ChillFy.exe sits in a ChillFy source folder, or one level below it (dist\).
//    The server runs from that folder and the patch is built fresh from it with Python, so theme
//    edits apply without rebuilding the exe (no Python: the patch built into the exe is used).
//  * portable mode: anywhere else. The exe carries the server and the patch: the server is
//    unpacked to %LOCALAPPDATA%\ChillFy\app and songs go to Music\ChillFy.
//
// Command line: --no-spotify (server only), --update (install an update without asking),
// --quit (stop the running ChillFy), --patch-file <xpui.spa> (patch that file and exit; for tests).
//
// launcher/build.py compiles this with the .NET Framework's own csc.exe, so it is C# 5:
// no $"", ?. or => members.

using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Management;
using System.Net;
using System.Net.Cache;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;
using System.Windows.Forms;

namespace ChillFy
{
    static class Program
    {
        const string MutexName = "Local\\ChillFy.Launcher";
        public const string ActivateEvent = "Local\\ChillFy.Activate";
        public const string QuitEvent = "Local\\ChillFy.Quit";

        [DllImport("user32.dll")]
        static extern bool SetProcessDPIAware();

        [STAThread]
        static int Main(string[] argv)
        {
            var args = new HashSet<string>(argv.Select(a => a.ToLowerInvariant()));
            try { SetProcessDPIAware(); } catch { }
            Paths.Init();
            Log.Init();

            if (args.Contains("--quit")) { Signal(QuitEvent); return 0; }

            int pf = Array.FindIndex(argv, a => a.Equals("--patch-file", StringComparison.OrdinalIgnoreCase));
            if (pf >= 0 && pf + 1 < argv.Length) return PatchFile(argv[pf + 1]);

            bool owned;
            var mutex = new Mutex(true, MutexName, out owned);
            if (!owned && args.Contains("--updated"))
            {
                // the ChillFy that installed this update is on its way out
                try { owned = mutex.WaitOne(TimeSpan.FromSeconds(30)); }
                catch (AbandonedMutexException) { owned = true; }
            }
            if (!owned)
            {
                Log.Info("ChillFy is already running; asking it to open Spotify");
                Signal(ActivateEvent);
                return 0;
            }
            try
            {
                ServicePointManager.SecurityProtocol |= (SecurityProtocolType)3072;   // TLS 1.2, which GitHub requires
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
                Application.ThreadException += (s, e) => Log.Error("ui: " + e.Exception);
                AppDomain.CurrentDomain.UnhandledException += (s, e) => Log.Error("fatal: " + e.ExceptionObject);
                Application.Run(new Tray(argv, args));
                return 0;
            }
            catch (Exception e)
            {
                Log.Error("fatal: " + e);
                MessageBox.Show("ChillFy stopped: " + e.Message + "\n\nDetails are in " + Log.FilePath, "ChillFy",
                                MessageBoxButtons.OK, MessageBoxIcon.Error);
                return 1;
            }
            finally
            {
                try { mutex.ReleaseMutex(); } catch { }
            }
        }

        static void Signal(string name)
        {
            EventWaitHandle h;
            if (EventWaitHandle.TryOpenExisting(name, out h)) using (h) h.Set();
        }

        // 0 patched, 2 already had this patch, 1 failed
        static int PatchFile(string spa)
        {
            try
            {
                var payload = Payload.Load();
                var patcher = new Patcher(null, Path.GetFullPath(spa));
                if (patcher.IsCurrent(payload)) { Log.Info(spa + " already has this patch"); return 2; }
                patcher.Apply(payload);
                return 0;
            }
            catch (Exception e) { Log.Error("--patch-file " + spa + ": " + e); return 1; }
        }
    }

    // ------------------------------------------------------------------ where things are

    static class Paths
    {
        public static string Exe, ExeDir, Home, Logs, Source;
        public static int Port = 9798;
        public static bool FolderMode { get { return Source != null; } }

        public static void Init()
        {
            Exe = Path.GetFullPath(Assembly.GetExecutingAssembly().Location);
            ExeDir = Path.GetDirectoryName(Exe);
            Home = Env("CHILLFY_HOME") ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ChillFy");
            Logs = Path.Combine(Home, "logs");
            Directory.CreateDirectory(Logs);
            Source = FindSource(ExeDir);
            int port;
            if (int.TryParse(Env("CHILLFY_PORT"), out port) && port > 0 && port < 65536) Port = port;
        }

        static string FindSource(string dir)
        {
            for (int i = 0; i < 2 && dir != null; i++, dir = Path.GetDirectoryName(dir))
                if (File.Exists(Path.Combine(dir, "diskpatch.py")) && File.Exists(Path.Combine(dir, "downloader", "server.js"))
                    && File.Exists(Path.Combine(dir, "theme", "lofi.js")))
                    return dir;
            return null;
        }

        public static string Env(string name)
        {
            string v = Environment.GetEnvironmentVariable(name);
            return string.IsNullOrEmpty(v) ? null : v;
        }
    }

    static class Log
    {
        static readonly object gate = new object();
        public static string FilePath;

        public static void Init()
        {
            FilePath = Path.Combine(Paths.Logs, "chillfy.log");
            Rotate(FilePath);
        }

        public static void Rotate(string path)
        {
            try
            {
                var fi = new FileInfo(path);
                if (fi.Exists && fi.Length > 1024 * 1024) { File.Copy(path, path + ".1", true); File.Delete(path); }
            }
            catch { }
        }

        public static void Info(string msg) { Write("info ", msg); }
        public static void Warn(string msg) { Write("warn ", msg); }
        public static void Error(string msg) { Write("error", msg); }

        static void Write(string level, string msg)
        {
            lock (gate)
            {
                try { File.AppendAllText(FilePath, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss.fff", CultureInfo.InvariantCulture) + "  " + level + "  " + msg + Environment.NewLine, Enc.Utf8); }
                catch { }
            }
        }
    }

    sealed class LineLog
    {
        public readonly string FilePath;
        readonly object gate = new object();

        public LineLog(string path) { FilePath = path; Log.Rotate(path); }

        public void Write(string line)
        {
            lock (gate)
            {
                try { File.AppendAllText(FilePath, DateTime.Now.ToString("HH:mm:ss", CultureInfo.InvariantCulture) + "  " + line + Environment.NewLine, Enc.Utf8); }
                catch { }
            }
        }
    }

    // a problem worth a tray notification, worded for people
    sealed class UserError : Exception
    {
        public readonly string Title;
        public UserError(string title, string message) : base(message) { Title = title; }
    }

    static class Enc
    {
        public static readonly Encoding Utf8 = new UTF8Encoding(false);
        // invalid bytes become U+FFFD, like diskpatch.py's decode(..., "replace")
        public static string Decode(byte[] b) { return Utf8.GetString(b); }

        public static string Hex(byte[] b)
        {
            var sb = new StringBuilder(b.Length * 2);
            foreach (byte x in b) sb.Append(x.ToString("x2", CultureInfo.InvariantCulture));
            return sb.ToString();
        }

        public static string Sha256(byte[] data) { using (var h = SHA256.Create()) return Hex(h.ComputeHash(data)); }
        public static string Sha256(string path) { using (var h = SHA256.Create()) using (var f = File.OpenRead(path)) return Hex(h.ComputeHash(f)); }
    }

    static class Res
    {
        public static Stream Open(string name) { return Assembly.GetExecutingAssembly().GetManifestResourceStream(name); }

        public static byte[] Bytes(string name)
        {
            using (var s = Open(name))
            {
                if (s == null) return null;
                var ms = new MemoryStream();
                s.CopyTo(ms);
                return ms.ToArray();
            }
        }

        public static Icon AppIcon(int size)
        {
            using (var s = Open("chillfy.ico"))
                return s == null ? (Icon)SystemIcons.Application.Clone() : new Icon(s, size, size);
        }
    }

    static class Json
    {
        public static Dictionary<string, object> Parse(string s)
        {
            return new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(s);
        }

        public static string Str(Dictionary<string, object> m, string key)
        {
            object v;
            return m != null && m.TryGetValue(key, out v) && v != null ? Convert.ToString(v, CultureInfo.InvariantCulture) : "";
        }

        public static long Long(Dictionary<string, object> m, string key)
        {
            object v;
            if (m != null && m.TryGetValue(key, out v) && v != null)
                try { return Convert.ToInt64(v, CultureInfo.InvariantCulture); } catch { }
            return 0;
        }
    }

    // ------------------------------------------------------------------ helpers

    static class Tools
    {
        public sealed class Result { public int Code; public string Output; }

        public static string OnPath(string file)
        {
            foreach (string raw in (Environment.GetEnvironmentVariable("PATH") ?? "").Split(';'))
            {
                string dir = raw.Trim().Trim('"');
                if (dir.Length == 0) continue;
                try
                {
                    string f = Path.Combine(Environment.ExpandEnvironmentVariables(dir), file);
                    if (File.Exists(f)) return f;
                }
                catch { }
            }
            return null;
        }

        // this process's PATH plus the machine and user PATH from the registry, without repeats
        public static string FullPath()
        {
            var parts = new List<string>();
            var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (string src in new[] { Environment.GetEnvironmentVariable("PATH"),
                                           Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.Machine),
                                           Environment.GetEnvironmentVariable("PATH", EnvironmentVariableTarget.User) })
                foreach (string raw in (src ?? "").Split(';'))
                {
                    string d = Environment.ExpandEnvironmentVariables(raw.Trim().Trim('"'));
                    if (d.Length > 0 && seen.Add(d.TrimEnd('\\'))) parts.Add(d);
                }
            return string.Join(";", parts);
        }

        public static string FindNode()
        {
            var tries = new List<string> { Paths.Env("CHILLFY_NODE"), OnPath("node.exe"),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "nodejs", "node.exe"),
                Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Programs", "nodejs", "node.exe") };
            string nvm = Paths.Env("NVM_SYMLINK");
            if (nvm != null) tries.Add(Path.Combine(nvm, "node.exe"));
            return tries.FirstOrDefault(f => f != null && File.Exists(f));
        }

        // { python.exe, leading arguments }, or null. Skips the Microsoft Store stub
        // (WindowsApps\python.exe), which only offers to install Python.
        public static string[] FindPython()
        {
            string local = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            var tries = new List<string[]>();
            if (Paths.Env("CHILLFY_PYTHON") != null) tries.Add(new[] { Paths.Env("CHILLFY_PYTHON"), "" });
            tries.Add(new[] { Path.Combine(local, "Python", "bin", "python.exe"), "" });
            if (OnPath("python.exe") != null) tries.Add(new[] { OnPath("python.exe"), "" });
            foreach (string root in new[] { Path.Combine(local, "Programs", "Python"), Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles) })
            {
                try
                {
                    foreach (string d in Directory.GetDirectories(root, "Python3*").OrderByDescending(d => Minor(d)))
                        tries.Add(new[] { Path.Combine(d, "python.exe"), "" });
                }
                catch { }
            }
            tries.Add(new[] { Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "py.exe"), "-3 " });
            foreach (string[] t in tries)
            {
                if (!File.Exists(t[0]) || t[0].IndexOf("\\WindowsApps\\", StringComparison.OrdinalIgnoreCase) >= 0) continue;
                try
                {
                    var r = Run(t[0], t[1] + "-c \"import sys; print(sys.version_info[0])\"", null, 15000, null, null);
                    if (r.Code == 0 && r.Output.Trim() == "3") return t;
                }
                catch { }
            }
            return null;
        }

        static int Minor(string dir)
        {
            string digits = new string(Path.GetFileName(dir).Skip(7).TakeWhile(char.IsDigit).ToArray());   // Python3|12
            int n;
            return int.TryParse(digits, out n) ? n : 0;
        }

        // runs a console program with no window and collects what it prints
        public static Result Run(string exe, string args, string cwd, int timeoutMs, IDictionary<string, string> env, Action<string> onLine)
        {
            var psi = new ProcessStartInfo(exe, args)
            {
                UseShellExecute = false, CreateNoWindow = true, WindowStyle = ProcessWindowStyle.Hidden,
                RedirectStandardOutput = true, RedirectStandardError = true,
                StandardOutputEncoding = Enc.Utf8, StandardErrorEncoding = Enc.Utf8,
                WorkingDirectory = cwd ?? Paths.ExeDir
            };
            if (env != null) foreach (var kv in env) psi.EnvironmentVariables[kv.Key] = kv.Value;
            var sb = new StringBuilder();
            DataReceivedEventHandler collect = (s, e) =>
            {
                if (e.Data == null) return;
                lock (sb) sb.AppendLine(e.Data);
                if (onLine != null) onLine(e.Data);
            };
            using (var p = new Process { StartInfo = psi })
            {
                p.OutputDataReceived += collect;
                p.ErrorDataReceived += collect;
                p.Start();
                p.BeginOutputReadLine();
                p.BeginErrorReadLine();
                if (!p.WaitForExit(timeoutMs))
                {
                    try { p.Kill(); } catch { }
                    throw new TimeoutException(Path.GetFileName(exe) + " took too long");
                }
                p.WaitForExit();   // drain the output
                lock (sb) return new Result { Code = p.ExitCode, Output = sb.ToString() };
            }
        }

        public static string Quote(string arg) { return arg.IndexOf(' ') >= 0 ? "\"" + arg + "\"" : arg; }
    }

    static class Http
    {
        static HttpWebRequest Request(string url, int timeoutMs)
        {
            var r = (HttpWebRequest)WebRequest.Create(url);
            r.UserAgent = "ChillFy/" + BuildInfo.Version;
            r.Timeout = timeoutMs;
            r.ReadWriteTimeout = timeoutMs;
            r.AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate;
            r.CachePolicy = new HttpRequestCachePolicy(HttpRequestCacheLevel.NoCacheNoStore);
            if (r.RequestUri.IsLoopback) r.Proxy = null;
            return r;
        }

        public static string GetString(string url, int timeoutMs)
        {
            using (var resp = (HttpWebResponse)Request(url, timeoutMs).GetResponse())
            using (var rd = new StreamReader(resp.GetResponseStream(), Enc.Utf8))
                return rd.ReadToEnd();
        }

        public static void Download(string url, string dest, long maxBytes, int timeoutMs)
        {
            using (var resp = (HttpWebResponse)Request(url, timeoutMs).GetResponse())
            using (var s = resp.GetResponseStream())
            using (var f = File.Create(dest))
            {
                var buf = new byte[81920];
                long total = 0;
                int n;
                while ((n = s.Read(buf, 0, buf.Length)) > 0)
                {
                    total += n;
                    if (total > maxBytes) throw new IOException("the download is bigger than the manifest says");
                    f.Write(buf, 0, n);
                }
            }
        }

        public static Dictionary<string, object> Local(string path, int timeoutMs)
        {
            return Json.Parse(GetString("http://127.0.0.1:" + Paths.Port + path, timeoutMs));
        }

        public static bool IsChillFyServer(int timeoutMs)
        {
            try { return Json.Str(Local("/api/health", timeoutMs), "service") == "ChillFy Downloads"; }
            catch { return false; }
        }
    }

    // processes in the job die with ChillFy, however it ends
    static class Job
    {
        [StructLayout(LayoutKind.Sequential)]
        struct BasicLimits
        {
            public long PerProcessUserTimeLimit, PerJobUserTimeLimit;
            public uint LimitFlags;
            public UIntPtr MinimumWorkingSetSize, MaximumWorkingSetSize;
            public uint ActiveProcessLimit;
            public UIntPtr Affinity;
            public uint PriorityClass, SchedulingClass;
        }

        [StructLayout(LayoutKind.Sequential)]
        struct IoCounters { public ulong ReadOps, WriteOps, OtherOps, ReadBytes, WriteBytes, OtherBytes; }

        [StructLayout(LayoutKind.Sequential)]
        struct ExtendedLimits
        {
            public BasicLimits Basic;
            public IoCounters Io;
            public UIntPtr ProcessMemoryLimit, JobMemoryLimit, PeakProcessMemoryUsed, PeakJobMemoryUsed;
        }

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern IntPtr CreateJobObject(IntPtr attributes, string name);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool SetInformationJobObject(IntPtr job, int infoClass, ref ExtendedLimits info, int size);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);
        [DllImport("kernel32.dll", SetLastError = true)]
        static extern bool TerminateJobObject(IntPtr job, uint exitCode);

        public static IntPtr Create()
        {
            IntPtr job = CreateJobObject(IntPtr.Zero, null);
            if (job == IntPtr.Zero) return job;
            var info = new ExtendedLimits();
            info.Basic.LimitFlags = 0x2000;   // JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
            if (!SetInformationJobObject(job, 9, ref info, Marshal.SizeOf(typeof(ExtendedLimits))))
                Log.Warn("job object limits failed, error " + Marshal.GetLastWin32Error());
            return job;
        }

        public static bool Assign(IntPtr job, Process p) { return job != IntPtr.Zero && AssignProcessToJobObject(job, p.Handle); }
        public static void Terminate(IntPtr job) { if (job != IntPtr.Zero) TerminateJobObject(job, 0); }
    }

    static class PortOwner
    {
        [DllImport("iphlpapi.dll", SetLastError = true)]
        static extern uint GetExtendedTcpTable(IntPtr table, ref int size, bool order, int family, int tableClass, uint reserved);

        // the pid listening on the port (IPv4), or 0
        public static int Find(int port)
        {
            for (int attempt = 0; attempt < 3; attempt++)
            {
                int size = 0;
                GetExtendedTcpTable(IntPtr.Zero, ref size, false, 2, 3, 0);   // AF_INET, TCP_TABLE_OWNER_PID_LISTENER
                if (size <= 0) return 0;
                IntPtr buf = Marshal.AllocHGlobal(size);
                try
                {
                    if (GetExtendedTcpTable(buf, ref size, false, 2, 3, 0) != 0) continue;   // the table grew; ask again
                    int rows = Marshal.ReadInt32(buf);
                    for (int i = 0; i < rows; i++)
                    {
                        // MIB_TCPROW_OWNER_PID: state, local addr, local port, remote addr, remote port, pid
                        IntPtr row = IntPtr.Add(buf, 4 + i * 24);
                        int raw = Marshal.ReadInt32(row, 8);
                        if ((((raw & 0xFF) << 8) | ((raw >> 8) & 0xFF)) == port) return Marshal.ReadInt32(row, 20);
                    }
                    return 0;
                }
                finally { Marshal.FreeHGlobal(buf); }
            }
            return 0;
        }
    }

    // ------------------------------------------------------------------ the download server

    sealed class Server
    {
        public readonly string Root, Downloads;
        readonly Dictionary<string, string> env = new Dictionary<string, string>();
        readonly IntPtr job = Job.Create();
        readonly object gate = new object();
        readonly List<DateTime> exits = new List<DateTime>();
        readonly LineLog output = new LineLog(Path.Combine(Paths.Logs, "server.log"));
        Process proc;
        string node;
        volatile bool stopping;
        public event Action<string> Failed;

        public Server()
        {
            if (Paths.FolderMode)
            {
                Root = Paths.Source;
                Downloads = Paths.Env("CHILLFY_DOWNLOADS") ?? Path.Combine(Root, "Downloads");
            }
            else
            {
                Root = Path.Combine(Paths.Home, "app");
                Downloads = Paths.Env("CHILLFY_DOWNLOADS") ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyMusic), "ChillFy");
                env["CHILLFY_DATA"] = Paths.Env("CHILLFY_DATA") ?? Path.Combine(Paths.Home, "data");
                env["CHILLFY_DOWNLOADS"] = Downloads;
            }
            env["CHILLFY_PORT"] = Paths.Port.ToString(CultureInfo.InvariantCulture);
        }

        public string LogPath { get { return output.FilePath; } }

        public bool Running
        {
            get
            {
                var p = proc;
                try { return p != null && !p.HasExited; } catch { return false; }
            }
        }

        public void Start()
        {
            lock (gate)
            {
                stopping = false;
                node = Tools.FindNode();
                if (node == null)
                    throw new UserError("Downloads need Node.js", "Install Node.js 20 or newer from nodejs.org, then start ChillFy again. Themes and ad blocking work without it.");
                if (Paths.FolderMode) InstallPackages(); else Unpack();
                // the server's downloads run yt-dlp, often as "python -m yt_dlp": hand it a real Python
                // and the PATH from the registry, whatever ChillFy was started from
                string[] py = Tools.FindPython();
                if (py != null && py[1].Length == 0) env["CHILLFY_PYTHON"] = py[0];
                Log.Info("Python for yt-dlp: " + (py != null ? py[0] : "none found (downloads need yt-dlp on PATH)"));
                env["PATH"] = Tools.FullPath();
                FreePort();
                Launch();
            }
            if (!WaitHealthy(20000)) Log.Warn("the download server hasn't answered yet; see " + output.FilePath);
        }

        public void Stop()
        {
            lock (gate)
            {
                stopping = true;
                Job.Terminate(job);   // node, and the yt-dlp/ffmpeg it started
                var p = proc;
                if (p != null)
                {
                    try { if (!p.HasExited) p.Kill(); p.WaitForExit(5000); } catch { }
                }
                proc = null;
                Log.Info("download server stopped");
            }
        }

        // songs still queued or downloading
        public int Busy()
        {
            try
            {
                var m = Http.Local("/api/queue", 3000);
                return (int)(Json.Long(m, "pending") + Json.Long(m, "running"));
            }
            catch { return 0; }
        }

        void Launch()
        {
            var psi = new ProcessStartInfo(node, "downloader\\server.js")
            {
                WorkingDirectory = Root, UseShellExecute = false, CreateNoWindow = true, WindowStyle = ProcessWindowStyle.Hidden,
                RedirectStandardOutput = true, RedirectStandardError = true,
                StandardOutputEncoding = Enc.Utf8, StandardErrorEncoding = Enc.Utf8
            };
            foreach (var kv in env) psi.EnvironmentVariables[kv.Key] = kv.Value;
            var p = new Process { StartInfo = psi, EnableRaisingEvents = true };
            p.OutputDataReceived += (s, e) => { if (e.Data != null) output.Write(e.Data); };
            p.ErrorDataReceived += (s, e) => { if (e.Data != null) output.Write(e.Data); };
            p.Exited += OnExit;
            p.Start();
            if (!Job.Assign(job, p)) Log.Warn("couldn't tie the server to ChillFy (error " + Marshal.GetLastWin32Error() + "); it may outlive a crash");
            p.BeginOutputReadLine();
            p.BeginErrorReadLine();
            proc = p;
            output.Write("---- " + node + " downloader\\server.js (pid " + p.Id + ") in " + Root);
            Log.Info("download server started, pid " + p.Id + ", port " + Paths.Port + ", songs in " + Downloads);
        }

        void OnExit(object sender, EventArgs e)
        {
            var p = (Process)sender;
            int code = -1;
            try { code = p.ExitCode; } catch { }
            output.Write("---- exited with code " + code);
            if (stopping || p != proc) return;
            Log.Warn("download server exited with code " + code + "; restarting it");
            lock (exits)
            {
                exits.Add(DateTime.UtcNow);
                exits.RemoveAll(t => (DateTime.UtcNow - t).TotalMinutes > 2);
                if (exits.Count > 4)
                {
                    Log.Error("the download server keeps exiting; giving up");
                    var failed = Failed;
                    if (failed != null) failed("The download server keeps stopping. Details are in " + output.FilePath);
                    return;
                }
            }
            ThreadPool.QueueUserWorkItem(_ =>
            {
                Thread.Sleep(2000);
                lock (gate)
                {
                    if (stopping || p != proc) return;
                    try { FreePort(); Launch(); }
                    catch (Exception x) { Log.Error("restarting the download server failed: " + x.Message); }
                }
            });
        }

        bool WaitHealthy(int ms)
        {
            var sw = Stopwatch.StartNew();
            while (sw.ElapsedMilliseconds < ms)
            {
                if (Http.IsChillFyServer(1000)) { Log.Info("download server is answering on port " + Paths.Port); return true; }
                if (!Running) return false;
                Thread.Sleep(250);
            }
            return false;
        }

        // a server from before (start_chillfy.bat, an older ChillFy) has the port: replace it
        void FreePort()
        {
            int pid = PortOwner.Find(Paths.Port);
            if (pid == 0) return;
            string name = "another program";
            try { using (var p = Process.GetProcessById(pid)) name = p.ProcessName + ".exe"; } catch { }
            if (!Http.IsChillFyServer(2000))
                throw new UserError("Port " + Paths.Port + " is taken", name + " is using port " + Paths.Port + ", so the download server can't start.");
            Log.Info("replacing the download server that was already running (pid " + pid + ")");
            CloseOldConsole(pid);
            try { using (var p = Process.GetProcessById(pid)) { p.Kill(); p.WaitForExit(5000); } }
            catch (Exception e) { Log.Warn("couldn't stop pid " + pid + ": " + e.Message); }
            for (int i = 0; i < 25 && PortOwner.Find(Paths.Port) != 0; i++) Thread.Sleep(200);
        }

        // start_chillfy.bat ran the server in a "cmd /k" window, which would stay open: close it too
        static void CloseOldConsole(int nodePid)
        {
            try
            {
                int parent = 0;
                using (var q = new ManagementObjectSearcher("SELECT ParentProcessId FROM Win32_Process WHERE ProcessId = " + nodePid))
                    foreach (ManagementObject o in q.Get()) parent = Convert.ToInt32(o["ParentProcessId"], CultureInfo.InvariantCulture);
                if (parent == 0) return;
                using (var q = new ManagementObjectSearcher("SELECT Name, CommandLine FROM Win32_Process WHERE ProcessId = " + parent))
                    foreach (ManagementObject o in q.Get())
                    {
                        string name = Convert.ToString(o["Name"], CultureInfo.InvariantCulture), cmd = Convert.ToString(o["CommandLine"], CultureInfo.InvariantCulture) ?? "";
                        if (!string.Equals(name, "cmd.exe", StringComparison.OrdinalIgnoreCase) || cmd.IndexOf("downloader\\server.js", StringComparison.OrdinalIgnoreCase) < 0) continue;
                        using (var p = Process.GetProcessById(parent)) p.Kill();
                        Log.Info("closed the old download server window (cmd pid " + parent + ")");
                    }
            }
            catch (Exception e) { Log.Warn("looking for the old server window: " + e.Message); }
        }

        void InstallPackages()
        {
            if (File.Exists(Path.Combine(Root, "node_modules", "express", "package.json"))) return;
            Log.Info("installing the download server's packages (npm install) in " + Root);
            string npm = Path.Combine(Path.GetDirectoryName(node), "node_modules", "npm", "bin", "npm-cli.js");
            Tools.Result r = File.Exists(npm)
                ? Tools.Run(node, "\"" + npm + "\" install --no-audit --no-fund", Root, 600000, null, output.Write)
                : Tools.Run(Path.Combine(Environment.SystemDirectory, "cmd.exe"), "/d /c npm install --no-audit --no-fund", Root, 600000, null, output.Write);
            if (r.Code != 0)
                throw new UserError("Couldn't set up the download server", "npm install failed (details in " + output.FilePath + "). Run it in " + Root + ", then start ChillFy again.");
        }

        // portable mode: the server inside this exe, unpacked again only when a new build brings a different one
        void Unpack()
        {
            byte[] zip = Res.Bytes("server.zip");
            if (zip == null) throw new UserError("This ChillFy.exe has no download server inside", "Build it with launcher\\build.py.");
            string hash = Enc.Sha256(zip), stamp = Path.Combine(Root, ".bundle");
            if (File.Exists(stamp) && File.ReadAllText(stamp).Trim() == hash && File.Exists(Path.Combine(Root, "downloader", "server.js"))) return;
            Log.Info("unpacking the download server to " + Root);
            foreach (string d in new[] { "downloader", "node_modules" })
                if (Directory.Exists(Path.Combine(Root, d))) Directory.Delete(Path.Combine(Root, d), true);
            Directory.CreateDirectory(Root);
            string top = Path.GetFullPath(Root).TrimEnd('\\') + "\\";
            using (var archive = new ZipArchive(new MemoryStream(zip), ZipArchiveMode.Read))
                foreach (var e in archive.Entries)
                {
                    string dest = Path.GetFullPath(Path.Combine(Root, e.FullName));
                    if (!dest.StartsWith(top, StringComparison.OrdinalIgnoreCase)) continue;
                    if (e.FullName.EndsWith("/")) { Directory.CreateDirectory(dest); continue; }
                    Directory.CreateDirectory(Path.GetDirectoryName(dest));
                    e.ExtractToFile(dest, true);
                }
            File.WriteAllText(stamp, hash);
        }
    }

    // ------------------------------------------------------------------ the Spotify patch

    sealed class Payload
    {
        public string Html;     // the block that goes before </head>
        public byte[] Lofi;     // chillfy-lofi.js
        public string From;

        public static Payload Load()
        {
            if (Paths.FolderMode)
            {
                string[] py = Tools.FindPython();
                if (py == null) Log.Info("no Python found; using the patch built into this exe");
                else
                    try { return Build(py); }
                    catch (Exception e) { Log.Warn("couldn't build the patch from " + Paths.Source + " (" + e.Message + "); using the one built into this exe"); }
            }
            byte[] html = Res.Bytes("payload.html"), lofi = Res.Bytes("chillfy-lofi.js");
            if (html == null || lofi == null) throw new UserError("This ChillFy.exe has no theme inside", "Build it with launcher\\build.py.");
            return new Payload { Html = Enc.Decode(html), Lofi = lofi, From = "ChillFy.exe " + BuildInfo.Version };
        }

        static Payload Build(string[] py)
        {
            string dir = Path.Combine(Path.GetTempPath(), "ChillFy-payload-" + Process.GetCurrentProcess().Id);
            try
            {
                var env = new Dictionary<string, string> { { "PYTHONIOENCODING", "utf-8" }, { "PYTHONUTF8", "1" } };
                var r = Tools.Run(py[0], py[1] + "-X utf8 diskpatch.py payload \"" + dir + "\"", Paths.Source, 120000, env, null);
                foreach (string line in r.Output.Split('\n'))
                    if (line.Trim().Length > 0) Log.Info("  diskpatch: " + line.TrimEnd());
                if (r.Code != 0) throw new Exception("diskpatch.py exited with " + r.Code);
                return new Payload
                {
                    Html = Enc.Decode(File.ReadAllBytes(Path.Combine(dir, "payload.html"))),
                    Lofi = File.ReadAllBytes(Path.Combine(dir, "chillfy-lofi.js")),
                    From = Paths.Source
                };
            }
            finally { try { Directory.Delete(dir, true); } catch { } }
        }
    }

    // the same edit diskpatch.py makes: the payload goes into Apps\xpui.spa's index.html, rebuilt
    // from the stock backup every time so patches never stack, plus chillfy-lofi.js beside it
    sealed class Patcher
    {
        public const string Mark = "<!--SPOTDEV:START-->";
        static readonly string[,] Fences = { { "<!--SPOTDEV:START-->", "<!--SPOTDEV:END-->" }, { "<!--REA:START-->", "<!--REA:END-->" } };
        const long ProxyMax = 1000000;   // message.py's chrome_elf.dll proxy is ~56 KB; Spotify's own is several MB
        readonly string dir, spa, bak;

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
        static extern bool MoveFileEx(string from, string to, int flags);

        // spotifyDir null: only the given archive is touched (tests)
        public Patcher(string spotifyDir, string spaPath)
        {
            dir = spotifyDir;
            spa = spaPath ?? Path.Combine(dir, "Apps", "xpui.spa");
            bak = spa + ".bak";
        }

        public static string StripFences(string html)
        {
            for (int f = 0; f < Fences.GetLength(0); f++)
            {
                string a = Fences[f, 0], b = Fences[f, 1];
                while (true)
                {
                    int i = html.IndexOf(a, StringComparison.Ordinal);
                    if (i < 0) break;
                    int j = html.IndexOf(b, i, StringComparison.Ordinal);
                    if (j < 0) break;
                    html = html.Substring(0, i) + html.Substring(j + b.Length);
                }
            }
            return html;
        }

        public static string Inject(string html, string payload)
        {
            foreach (string tag in new[] { "</head>", "</body>" })
            {
                int i = html.IndexOf(tag, StringComparison.Ordinal);
                if (i >= 0) return html.Substring(0, i) + payload + html.Substring(i);
            }
            return html + payload;
        }

        // Spotify already has exactly this patch (so it needn't be closed)
        public bool IsCurrent(Payload p)
        {
            if (!File.Exists(spa)) return false;
            try
            {
                using (var z = ZipFile.OpenRead(spa))
                {
                    var index = z.GetEntry("index.html");
                    var lofi = z.GetEntry("chillfy-lofi.js");
                    if (index == null || lofi == null) return false;
                    string html = Enc.Decode(Read(index));
                    return html.IndexOf(Mark, StringComparison.Ordinal) >= 0
                        && Inject(StripFences(html), p.Html) == html
                        && Read(lofi).SequenceEqual(p.Lofi);
                }
            }
            catch (Exception e) { Log.Warn("couldn't read " + spa + ": " + e.Message); return false; }
        }

        // Spotify must be closed
        public void Apply(Payload p)
        {
            if (!File.Exists(spa)) throw new UserError("Spotify looks broken", spa + " is missing. Reinstall Spotify from spotify.com/download.");
            if (dir != null) UndoProxy();
            if (!File.Exists(bak) || !HasMark(spa))
            {
                // no backup yet, or Spotify updated itself and left a fresh stock archive: the old
                // backup would put the previous version's UI into the new Spotify
                File.Copy(spa, bak, true);
                Log.Info("backed up xpui.spa (" + new FileInfo(bak).Length + " bytes)");
            }
            string tmp = spa + ".tmp";
            File.Copy(bak, tmp, true);
            try
            {
                // Update mode rewrites only what we touch; every other entry keeps its compressed bytes
                using (var z = ZipFile.Open(tmp, ZipArchiveMode.Update))
                {
                    var index = z.GetEntry("index.html");
                    if (index == null) throw new UserError("Spotify looks broken", "xpui.spa has no index.html. Reinstall Spotify from spotify.com/download.");
                    using (var s = index.Open())
                    {
                        var ms = new MemoryStream();
                        s.CopyTo(ms);
                        byte[] html = Enc.Utf8.GetBytes(Inject(StripFences(Enc.Decode(ms.ToArray())), p.Html));
                        s.Seek(0, SeekOrigin.Begin);
                        s.SetLength(0);
                        s.Write(html, 0, html.Length);
                    }
                    var stale = z.GetEntry("chillfy-lofi.js");
                    if (stale != null) stale.Delete();
                    var lofi = z.CreateEntry("chillfy-lofi.js", CompressionLevel.Optimal);
                    lofi.LastWriteTime = index.LastWriteTime;
                    using (var s = lofi.Open()) s.Write(p.Lofi, 0, p.Lofi.Length);
                }
                Replace(tmp, spa);
            }
            finally { try { if (File.Exists(tmp)) File.Delete(tmp); } catch { } }
            if (!HasMark(spa)) throw new UserError("Patching Spotify didn't work", "The ChillFy block isn't in xpui.spa afterwards. Details are in " + Log.FilePath);
            Log.Info("patched " + spa + " (" + new FileInfo(spa).Length + " bytes) with the patch from " + p.From);
        }

        static void Replace(string from, string to)
        {
            for (int i = 0; ; i++)
            {
                if (MoveFileEx(from, to, 0x1 | 0x8)) return;   // MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH
                int err = Marshal.GetLastWin32Error();
                if (i >= 20) throw new UserError("Spotify is holding its files", "Couldn't replace xpui.spa (error " + err + "). Close Spotify and start ChillFy again.");
                Thread.Sleep(500);
            }
        }

        static bool HasMark(string path)
        {
            try
            {
                using (var z = ZipFile.OpenRead(path))
                {
                    var e = z.GetEntry("index.html");
                    return e != null && Enc.Decode(Read(e)).IndexOf(Mark, StringComparison.Ordinal) >= 0;
                }
            }
            catch { return false; }
        }

        static byte[] Read(ZipArchiveEntry e)
        {
            using (var s = e.Open())
            {
                var ms = new MemoryStream();
                s.CopyTo(ms);
                return ms.ToArray();
            }
        }

        // message.py's old chrome_elf.dll proxy, if it is still installed (the same rule as diskpatch.py)
        void UndoProxy()
        {
            string elf = Path.Combine(dir, "chrome_elf.dll"), orig = Path.Combine(dir, "chrome_elf_orig.dll"), ebak = Path.Combine(dir, "chrome_elf.dll.bak");
            try
            {
                if (!File.Exists(elf) || new FileInfo(elf).Length < ProxyMax)
                {
                    string src = File.Exists(orig) ? orig : ebak;
                    if (File.Exists(src)) { File.Copy(src, elf, true); Log.Info("restored Spotify's own chrome_elf.dll from " + Path.GetFileName(src)); }
                }
                if (File.Exists(orig) && File.Exists(elf) && new FileInfo(elf).Length >= ProxyMax) { File.Delete(orig); Log.Info("removed chrome_elf_orig.dll"); }
            }
            catch (Exception e) { Log.Warn("chrome_elf.dll: " + e.Message); }
        }
    }

    static class Spotify
    {
        public static readonly string Dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Spotify");
        public static string Exe { get { return Path.Combine(Dir, "Spotify.exe"); } }
        public static bool Installed { get { return File.Exists(Exe) && File.Exists(Path.Combine(Dir, "Apps", "xpui.spa")); } }

        public static bool Running
        {
            get
            {
                var ps = Process.GetProcessesByName("Spotify");
                foreach (var p in ps) p.Dispose();
                return ps.Length > 0;
            }
        }

        public static void Close()
        {
            for (int round = 0; round < 30; round++)
            {
                var ps = Process.GetProcessesByName("Spotify");
                if (ps.Length == 0) break;
                foreach (var p in ps) { try { p.Kill(); } catch { } p.Dispose(); }
                Thread.Sleep(500);
            }
            Thread.Sleep(1000);   // let go of its files, as run_disk.bat does
        }

        // also brings a running Spotify to the front
        public static void Open()
        {
            Process.Start(new ProcessStartInfo(Exe) { UseShellExecute = true, WorkingDirectory = Dir });
        }
    }

    // ------------------------------------------------------------------ updates

    sealed class Release
    {
        public Version Version;
        public string Url, Sha256, Notes, File;
        public long Size;
    }

    static class Updater
    {
        public static string ManifestUrl { get { return Paths.Env("CHILLFY_UPDATE_URL") ?? BuildInfo.ManifestUrl; } }
        public static bool Configured { get { return !string.IsNullOrEmpty(ManifestUrl); } }
        public static Version Current { get { return Norm(new Version(BuildInfo.Version)); } }

        public static Version Norm(Version v) { return new Version(v.Major, v.Minor, Math.Max(v.Build, 0)); }

        // https, or http to this machine (testing a build locally)
        static bool Safe(Uri u) { return u.Scheme == Uri.UriSchemeHttps || (u.Scheme == Uri.UriSchemeHttp && u.IsLoopback); }

        // a newer release, or null
        public static Release Check()
        {
            var manifestUri = new Uri(ManifestUrl);
            if (!Safe(manifestUri)) throw new Exception("the update manifest must be on https: " + ManifestUrl);
            var m = Json.Parse(Http.GetString(ManifestUrl, 15000));
            var v = Norm(new Version(Json.Str(m, "version")));
            if (Json.Str(m, "url").Length == 0) throw new Exception("the manifest has no url");
            if (v.CompareTo(Current) <= 0) return null;
            var r = new Release
            {
                Version = v,
                Url = new Uri(manifestUri, Json.Str(m, "url")).ToString(),
                Sha256 = Json.Str(m, "sha256").ToLowerInvariant(),
                Notes = Json.Str(m, "notes"),
                Size = Json.Long(m, "size")
            };
            if (r.Sha256.Length != 64 || r.Sha256.Any(c => "0123456789abcdef".IndexOf(c) < 0)) throw new Exception("the manifest has no valid sha256");
            if (r.Size <= 0 || r.Size > 256L * 1024 * 1024) throw new Exception("the manifest has no valid size");
            if (!Safe(new Uri(r.Url))) throw new Exception("refusing to download the update over plain http: " + r.Url);
            return r;
        }

        // downloads next to the exe and checks it is exactly the build the manifest describes
        public static void Download(Release r)
        {
            string tmp = Paths.Exe + ".download";
            try
            {
                Http.Download(r.Url, tmp, r.Size, 60000);
                long size = new FileInfo(tmp).Length;
                if (size != r.Size) throw new Exception("the download is " + size + " bytes; the manifest says " + r.Size);
                if (Enc.Sha256(tmp) != r.Sha256) throw new Exception("the download's SHA-256 doesn't match the manifest");
                string fv = FileVersionInfo.GetVersionInfo(tmp).FileVersion;
                Version got;
                if (fv == null || !Version.TryParse(fv, out got) || Norm(got).CompareTo(r.Version) != 0)
                    throw new Exception("the download is version " + (fv ?? "?") + ", not " + r.Version);
                r.File = tmp;
            }
            catch
            {
                try { File.Delete(tmp); } catch { }
                throw;
            }
        }

        // a running exe can be renamed but not overwritten: move it aside and put the new one in its place
        public static void Install(Release r)
        {
            string exe = Paths.Exe, old = exe + ".old";
            try { if (File.Exists(old)) File.Delete(old); }
            catch { old = exe + "." + DateTime.Now.Ticks.ToString(CultureInfo.InvariantCulture) + ".old"; }
            var sw = Stopwatch.StartNew();
            File.Move(exe, old);
            long aside = sw.ElapsedMilliseconds;
            try { File.Move(r.File, exe); }
            catch { File.Move(old, exe); throw; }
            Log.Info("installed ChillFy " + r.Version + " (old exe moved aside in " + aside + " ms, new one in place in "
                     + (sw.ElapsedMilliseconds - aside) + " ms); the previous exe is " + Path.GetFileName(old) + " until the next start");
        }

        public static void CleanUp()
        {
            string name = Path.GetFileName(Paths.Exe);
            var leftovers = Directory.GetFiles(Paths.ExeDir, name + ".*.old").Concat(Directory.GetFiles(Paths.ExeDir, name + ".old"))
                                     .Concat(Directory.GetFiles(Paths.ExeDir, name + ".download"));
            foreach (string f in leftovers)
                for (int i = 0; i < 10; i++)
                {
                    try { File.Delete(f); break; }
                    catch { Thread.Sleep(500); }   // the old ChillFy may still be closing
                }
        }
    }

    sealed class UpdateForm : Form
    {
        public UpdateForm(Release r)
        {
            AutoScaleMode = AutoScaleMode.Dpi;
            AutoScaleDimensions = new SizeF(96F, 96F);
            Text = "ChillFy update";
            Icon = Res.AppIcon(32);
            Font = new Font("Segoe UI", 9F);
            FormBorderStyle = FormBorderStyle.FixedDialog;
            MaximizeBox = false;
            MinimizeBox = false;
            StartPosition = FormStartPosition.CenterScreen;
            TopMost = true;
            BackColor = Color.White;
            bool notes = !string.IsNullOrEmpty(r.Notes);
            ClientSize = new Size(452, notes ? 246 : 150);

            var pic = new PictureBox { Image = Res.AppIcon(48).ToBitmap(), SizeMode = PictureBoxSizeMode.Zoom, Bounds = new Rectangle(20, 20, 48, 48) };
            var title = new Label { Text = "ChillFy " + r.Version + " is ready", Font = new Font("Segoe UI Semibold", 12F), AutoSize = true, Location = new Point(84, 18) };
            var body = new Label
            {
                Text = "You have " + BuildInfo.Version + ". ChillFy restarts to finish, and Spotify may restart with it.",
                Bounds = new Rectangle(84, 48, 348, 40)
            };
            Controls.Add(pic);
            Controls.Add(title);
            Controls.Add(body);
            if (notes)
                Controls.Add(new TextBox
                {
                    Text = r.Notes.Replace("\r\n", "\n").Replace("\n", "\r\n"),
                    Multiline = true, ReadOnly = true, ScrollBars = ScrollBars.Vertical, BorderStyle = BorderStyle.FixedSingle,
                    BackColor = Color.FromArgb(247, 246, 252), Bounds = new Rectangle(84, 92, 348, 96), TabStop = false
                });
            var later = new Button { Text = "Later", DialogResult = DialogResult.Cancel, Size = new Size(96, 30) };
            var now = new Button { Text = "Restart now", DialogResult = DialogResult.OK, Size = new Size(112, 30) };
            later.Location = new Point(ClientSize.Width - 20 - later.Width, ClientSize.Height - 18 - later.Height);
            now.Location = new Point(later.Left - 8 - now.Width, later.Top);
            Controls.Add(now);
            Controls.Add(later);
            AcceptButton = now;
            CancelButton = later;
        }
    }

    // ------------------------------------------------------------------ the tray

    sealed class Tray : ApplicationContext
    {
        readonly string[] argv;
        readonly bool noSpotify, updateNow, updated;
        readonly Control ui = new Control();
        readonly NotifyIcon icon;
        readonly ToolStripMenuItem updateItem;
        readonly Server server = new Server();
        readonly object spotifyGate = new object();
        volatile bool quitting, updating, preparing, spotifySeen;
        volatile Release ready;      // downloaded and checked, waiting for "Restart now"
        int spotifyGone;
        bool finishingShown, prompting;

        public Tray(string[] argv, HashSet<string> args)
        {
            this.argv = argv;
            noSpotify = args.Contains("--no-spotify");
            updateNow = args.Contains("--update");
            updated = args.Contains("--updated");
            IntPtr handle = ui.Handle;   // a window handle, so other threads can BeginInvoke onto this one

            var menu = new ContextMenuStrip();
            var title = new ToolStripMenuItem("ChillFy " + BuildInfo.Version) { Enabled = false };
            updateItem = new ToolStripMenuItem("Check for updates", null, delegate { UpdateClicked(); }) { Available = Updater.Configured };
            menu.Items.AddRange(new ToolStripItem[] {
                title,
                new ToolStripSeparator(),
                new ToolStripMenuItem("Open Spotify", null, delegate { Activate(); }),
                new ToolStripMenuItem("Open downloads folder", null, delegate { OpenFolder(); }),
                new ToolStripSeparator(),
                new ToolStripMenuItem("Restart download server", null, delegate { RestartServer(); }),
                updateItem,
                new ToolStripSeparator(),
                new ToolStripMenuItem("Quit ChillFy", null, delegate { Quit(); })
            });
            icon = new NotifyIcon
            {
                Icon = Res.AppIcon(SystemInformation.SmallIconSize.Width),
                Text = "ChillFy " + BuildInfo.Version,
                ContextMenuStrip = menu,
                Visible = true
            };
            icon.MouseDoubleClick += delegate { Activate(); };
            icon.BalloonTipClicked += delegate { if (ready != null) PromptUpdate(); };
            server.Failed += msg => Notify("Downloads stopped", msg, ToolTipIcon.Warning);

            Listen(Program.ActivateEvent, Activate);
            Listen(Program.QuitEvent, Quit);
            new Thread(Startup) { IsBackground = true, Name = "startup" }.Start();
        }

        void Startup()
        {
            try { StartupSteps(); }
            catch (Exception e) { Log.Error("start-up: " + e); Notify("ChillFy hit a problem", e.Message, ToolTipIcon.Error); }
        }

        void StartupSteps()
        {
            Log.Info("ChillFy " + BuildInfo.Version + " starting in " + (Paths.FolderMode ? "folder mode (" + Paths.Source + ")" : "portable mode") + " from " + Paths.Exe);
            Updater.CleanUp();
            if (updated) Notify("ChillFy updated", "You're on version " + BuildInfo.Version + ".", ToolTipIcon.Info);
            else FirstRunTip();
            StartServer();
            if (!noSpotify) OpenSpotify(!updated);
            new Thread(Watch) { IsBackground = true, Name = "watch" }.Start();
            if (Updater.Configured)
            {
                if (!updateNow) Thread.Sleep(10000);   // Spotify gets the start-up to itself
                CheckForUpdate(false);
            }
            else Log.Info("updates aren't set up for this build (no manifest URL)");
        }

        void Listen(string name, Action action)
        {
            var h = new EventWaitHandle(false, EventResetMode.AutoReset, name);
            new Thread(() =>
            {
                while (true)
                {
                    h.WaitOne();
                    if (quitting) return;
                    OnUi(action);
                }
            }) { IsBackground = true }.Start();
        }

        void OnUi(Action a)
        {
            try { if (!ui.IsDisposed) ui.BeginInvoke(a); }
            catch (InvalidOperationException) { }
        }

        void Notify(string title, string text, ToolTipIcon kind)
        {
            OnUi(() => { if (!quitting && icon.Visible) icon.ShowBalloonTip(8000, title, text, kind); });
        }

        void FirstRunTip()
        {
            string stamp = Path.Combine(Paths.Home, "first-run");
            if (File.Exists(stamp)) return;
            try { File.WriteAllText(stamp, BuildInfo.Version); } catch { }
            Notify("ChillFy is running", "The download server runs in the background while Spotify is open. ChillFy waits here in the tray.", ToolTipIcon.Info);
        }

        void SetStatus()
        {
            OnUi(() =>
            {
                if (quitting) return;
                icon.Text = "ChillFy " + BuildInfo.Version + (server.Running ? " - downloads on" : " - downloads off");
                updateItem.Enabled = true;
                updateItem.Text = ready != null ? "Restart to update to " + ready.Version : "Check for updates";
            });
        }

        // the tray's "Open Spotify", a double-click on the icon, or ChillFy.exe started again
        void Activate()
        {
            if (quitting || updating) return;
            if (!server.Running) ThreadPool.QueueUserWorkItem(_ => StartServer());
            OpenSpotify(true);
        }

        void StartServer()
        {
            try { server.Start(); }
            catch (UserError e) { Log.Warn(e.Title + ": " + e.Message); Notify(e.Title, e.Message, ToolTipIcon.Warning); }
            catch (Exception e) { Log.Error("download server: " + e); Notify("The download server didn't start", e.Message, ToolTipIcon.Warning); }
            SetStatus();
        }

        void RestartServer()
        {
            ThreadPool.QueueUserWorkItem(_ =>
            {
                server.Stop();
                StartServer();
                if (server.Running) Notify("Download server restarted", "It's running again.", ToolTipIcon.Info);
            });
        }

        void OpenFolder()
        {
            try
            {
                Directory.CreateDirectory(server.Downloads);
                Process.Start("explorer.exe", "\"" + server.Downloads + "\"");
            }
            catch (Exception e) { Notify("Couldn't open the downloads folder", e.Message, ToolTipIcon.Warning); }
        }

        void OpenSpotify(bool focus)
        {
            ThreadPool.QueueUserWorkItem(_ =>
            {
                lock (spotifyGate)
                {
                    preparing = true;
                    try { PrepareSpotify(focus); }
                    catch (UserError e) { Log.Warn(e.Title + ": " + e.Message); Notify(e.Title, e.Message, ToolTipIcon.Warning); }
                    catch (Exception e) { Log.Error("Spotify: " + e); Notify("Couldn't open Spotify", e.Message, ToolTipIcon.Error); }
                    finally { preparing = false; }
                }
            });
        }

        void PrepareSpotify(bool focus)
        {
            if (!Spotify.Installed)
                throw new UserError("Spotify isn't installed", "ChillFy needs the desktop Spotify from spotify.com/download. The Microsoft Store version can't be patched.");
            var payload = Payload.Load();
            var patcher = new Patcher(Spotify.Dir, null);
            if (patcher.IsCurrent(payload))
            {
                Log.Info("Spotify already has this ChillFy patch");
                if (focus || !Spotify.Running) Spotify.Open();
                return;
            }
            if (Spotify.Running) { Log.Info("closing Spotify to patch it"); Spotify.Close(); }
            patcher.Apply(payload);
            Spotify.Open();
            Log.Info("Spotify started");
        }

        // when Spotify has been gone for ~15 s (so its own restarts don't count) and nothing is
        // downloading, ChillFy is done
        void Watch()
        {
            while (!quitting)
            {
                Thread.Sleep(5000);
                if (noSpotify || quitting || updating) continue;
                if (preparing) { spotifyGone = 0; continue; }
                if (Spotify.Running) { spotifySeen = true; spotifyGone = 0; finishingShown = false; continue; }
                if (!spotifySeen || ++spotifyGone < 3) continue;
                int busy = server.Busy();
                if (busy > 0)
                {
                    if (!finishingShown)
                    {
                        finishingShown = true;
                        Notify("Finishing your downloads", busy + (busy == 1 ? " song is" : " songs are") + " still downloading. ChillFy closes when they're done.", ToolTipIcon.Info);
                    }
                    continue;
                }
                Log.Info("Spotify has closed and nothing is downloading; quitting");
                OnUi(Quit);
                return;
            }
        }

        void Quit()
        {
            if (quitting) return;
            quitting = true;
            Log.Info("quitting");
            icon.Visible = false;
            server.Stop();
            icon.Dispose();
            ExitThread();
        }

        void UpdateClicked()
        {
            if (ready != null) { PromptUpdate(); return; }
            updateItem.Enabled = false;
            updateItem.Text = "Checking for updates...";
            ThreadPool.QueueUserWorkItem(_ => CheckForUpdate(true));
        }

        void CheckForUpdate(bool manual)
        {
            try
            {
                var r = Updater.Check();
                if (r == null)
                {
                    Log.Info("ChillFy " + BuildInfo.Version + " is the latest");
                    if (manual) Notify("ChillFy is up to date", "You have the latest version, " + BuildInfo.Version + ".", ToolTipIcon.Info);
                    return;
                }
                Log.Info("ChillFy " + r.Version + " is out; downloading " + r.Url);
                Updater.Download(r);
                ready = r;
                Log.Info("ChillFy " + r.Version + " is downloaded and checked");
                if (updateNow) OnUi(() => InstallUpdate(r));
                else OnUi(PromptUpdate);
            }
            catch (Exception e)
            {
                Log.Warn("update check failed: " + e.Message);
                if (manual) Notify("Couldn't check for updates", e.Message, ToolTipIcon.Warning);
            }
            finally { SetStatus(); }
        }

        void PromptUpdate()
        {
            var r = ready;
            if (r == null || prompting || quitting) return;
            prompting = true;
            try
            {
                using (var f = new UpdateForm(r))
                    if (f.ShowDialog() == DialogResult.OK) InstallUpdate(r);
            }
            finally { prompting = false; }
        }

        void InstallUpdate(Release r)
        {
            if (quitting || updating) return;
            Log.Info("updating to ChillFy " + r.Version);
            updating = true;
            icon.Text = "ChillFy - updating to " + r.Version;
            icon.ShowBalloonTip(5000, "Updating ChillFy", "ChillFy " + r.Version + " starts in a moment.", ToolTipIcon.Info);
            ThreadPool.QueueUserWorkItem(_ =>
            {
                server.Stop();
                try { Updater.Install(r); }
                catch (Exception e)
                {
                    Log.Error("update failed: " + e);
                    updating = false;
                    OnUi(() => MessageBox.Show("ChillFy couldn't update itself: " + e.Message, "ChillFy", MessageBoxButtons.OK, MessageBoxIcon.Warning));
                    StartServer();
                    return;
                }
                OnUi(Relaunch);
            });
        }

        // hand over to the new exe, keeping this run's options
        void Relaunch()
        {
            var keep = argv.Where(a => !a.Equals("--update", StringComparison.OrdinalIgnoreCase) && !a.Equals("--updated", StringComparison.OrdinalIgnoreCase));
            string args = string.Join(" ", keep.Select(a => Tools.Quote(a)).Concat(new[] { "--updated" }));
            quitting = true;
            icon.Visible = false;
            icon.Dispose();
            Process.Start(new ProcessStartInfo(Paths.Exe, args) { UseShellExecute = false, WorkingDirectory = Paths.ExeDir });
            ExitThread();
        }
    }
}
