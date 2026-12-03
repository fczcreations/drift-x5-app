using System.Windows;

namespace DriftX5;

public partial class App : Application
{
    protected override void OnStartup(StartupEventArgs e)
    {
        LibVLCSharp.Shared.Core.Initialize();
        base.OnStartup(e);
    }
}
