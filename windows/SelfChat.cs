// The Windows app: starts the Self Chat server without a console window,
// shows the page in its own window, and stays in the tray so sync,
// clipboard and notifications keep working after the window is closed.
using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Threading;
using System.Windows.Forms;

static class SelfChat
{
    const string Title = "Self Chat";
    const int AlreadyRunning = 3; // exit code from server.js

    static readonly string Folder = AppDomain.CurrentDomain.BaseDirectory;
    static readonly string Port = Environment.GetEnvironmentVariable("PORT") ?? "4321";
    static readonly string Page = "http://localhost:" + Port;
    static Process server;
    static NotifyIcon tray;
    static volatile bool quitting;

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    static extern IntPtr FindWindow(string className, string title);
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr window);
    [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr window, int command);
    [DllImport("user32.dll")] static extern bool IsIconic(IntPtr window);

    [STAThread]
    static void Main()
    {
        bool first;
        using (var mutex = new Mutex(true, "SelfChat-" + Port, out first))
        {
            // Opening the app a second time just brings the window back.
            if (!first) { OpenWindow(); return; }
            Application.EnableVisualStyles();
            if (!StartServer()) return;

            var menu = new ContextMenuStrip();
            menu.Items.Add("Open Self Chat", null, delegate { OpenWindow(); });
            menu.Items.Add("Quit", null, delegate { Quit(); });
            tray = new NotifyIcon
            {
                Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath),
                Text = Title, ContextMenuStrip = menu, Visible = true
            };
            tray.MouseClick += delegate(object s, MouseEventArgs e)
            {
                if (e.Button == MouseButtons.Left) OpenWindow();
            };

            if (WaitForServer()) OpenWindow();
            else Fail("Self Chat did not start. Open start.cmd to see the error.");
            Application.Run();
            tray.Visible = false;
        }
    }

    static bool StartServer()
    {
        try
        {
            server = new Process();
            server.StartInfo = new ProcessStartInfo("node", "server.js --app")
            {
                WorkingDirectory = Folder, UseShellExecute = false,
                CreateNoWindow = true, RedirectStandardInput = true
            };
            server.EnableRaisingEvents = true;
            server.Exited += delegate(object sender, EventArgs e)
            {
                // Another copy (start.cmd) already runs the server: use that one.
                if (quitting || ((Process)sender).ExitCode == AlreadyRunning) return;
                Thread.Sleep(3000);
                if (!quitting) StartServer();
            };
            server.Start();
            return true;
        }
        catch (System.ComponentModel.Win32Exception)
        {
            Fail("Self Chat needs Node.js. Install it from nodejs.org, then open the app again.");
            return false;
        }
    }

    static bool WaitForServer()
    {
        for (int i = 0; i < 50; i++)
        {
            try { using (new TcpClient("127.0.0.1", int.Parse(Port))) return true; }
            catch (SocketException) { Thread.Sleep(200); }
        }
        return false;
    }

    static void OpenWindow()
    {
        var window = FindWindow("Chrome_WidgetWin_1", Title);
        if (window != IntPtr.Zero)
        {
            if (IsIconic(window)) ShowWindow(window, 9); // restore if minimised
            SetForegroundWindow(window);
            return;
        }
        // Edge and Chrome can both show a page as an app: no tabs, no address bar.
        string[] browsers = {
            @"%ProgramFiles(x86)%\Microsoft\Edge\Application\msedge.exe",
            @"%ProgramFiles%\Microsoft\Edge\Application\msedge.exe",
            @"%ProgramFiles%\Google\Chrome\Application\chrome.exe"
        };
        foreach (var entry in browsers)
        {
            var path = Environment.ExpandEnvironmentVariables(entry);
            if (!File.Exists(path)) continue;
            Process.Start(new ProcessStartInfo(path, "--app=" + Page + " --window-size=900,760") { UseShellExecute = false });
            return;
        }
        Process.Start(Page);
    }

    static void Quit()
    {
        quitting = true;
        try { server.StandardInput.Close(); } catch (Exception) { } // the server stops when this closes
        var window = FindWindow("Chrome_WidgetWin_1", Title);
        if (window != IntPtr.Zero) PostMessage(window, 0x0010, IntPtr.Zero, IntPtr.Zero); // close it
        Application.Exit();
    }

    [DllImport("user32.dll")]
    static extern bool PostMessage(IntPtr window, uint message, IntPtr w, IntPtr l);

    static void Fail(string message)
    {
        MessageBox.Show(message, Title, MessageBoxButtons.OK, MessageBoxIcon.Warning);
    }
}
