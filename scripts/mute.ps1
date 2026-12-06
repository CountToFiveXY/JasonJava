$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;

public static class JasonAudio
{
    private enum EDataFlow { Render, Capture, All }
    private enum ERole { Console, Multimedia, Communications }

    [Flags]
    private enum CLSCTX : uint
    {
        InprocServer = 0x1,
        InprocHandler = 0x2,
        LocalServer = 0x4,
        RemoteServer = 0x10,
        All = InprocServer | InprocHandler | LocalServer | RemoteServer
    }

    [ComImport]
    [Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    private class MMDeviceEnumerator { }

    [ComImport]
    [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDeviceEnumerator
    {
        int EnumAudioEndpoints(EDataFlow dataFlow, uint stateMask, out IntPtr devices);
        [PreserveSig]
        int GetDefaultAudioEndpoint(EDataFlow dataFlow, ERole role, out IMMDevice endpoint);
        int GetDevice([MarshalAs(UnmanagedType.LPWStr)] string id, out IMMDevice device);
        int RegisterEndpointNotificationCallback(IntPtr client);
        int UnregisterEndpointNotificationCallback(IntPtr client);
    }

    [ComImport]
    [Guid("D666063F-1587-4E43-81F1-B948E807363F")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDevice
    {
        [PreserveSig]
        int Activate(
            ref Guid interfaceId,
            CLSCTX classContext,
            IntPtr activationParameters,
            [MarshalAs(UnmanagedType.IUnknown)] out object instance);
        int OpenPropertyStore(uint access, out IntPtr properties);
        int GetId([MarshalAs(UnmanagedType.LPWStr)] out string id);
        int GetState(out uint state);
    }

    [ComImport]
    [Guid("5CDF2C82-841E-4546-9722-0CF74078229A")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IAudioEndpointVolume
    {
        int RegisterControlChangeNotify(IntPtr notify);
        int UnregisterControlChangeNotify(IntPtr notify);
        int GetChannelCount(out uint channelCount);
        int SetMasterVolumeLevel(float levelDb, ref Guid eventContext);
        [PreserveSig]
        int SetMasterVolumeLevelScalar(float level, ref Guid eventContext);
        int GetMasterVolumeLevel(out float levelDb);
        [PreserveSig]
        int GetMasterVolumeLevelScalar(out float level);
        int SetChannelVolumeLevel(uint channel, float levelDb, ref Guid eventContext);
        int SetChannelVolumeLevelScalar(uint channel, float level, ref Guid eventContext);
        int GetChannelVolumeLevel(uint channel, out float levelDb);
        int GetChannelVolumeLevelScalar(uint channel, out float level);
        [PreserveSig]
        int SetMute([MarshalAs(UnmanagedType.Bool)] bool muted, ref Guid eventContext);
        [PreserveSig]
        int GetMute([MarshalAs(UnmanagedType.Bool)] out bool muted);
        int GetVolumeStepInfo(out uint step, out uint stepCount);
        int VolumeStepUp(ref Guid eventContext);
        int VolumeStepDown(ref Guid eventContext);
        int QueryHardwareSupport(out uint hardwareSupportMask);
        int GetVolumeRange(out float minimumDb, out float maximumDb, out float incrementDb);
    }

    // A null target reads the current audible volume.
    public static float PlaybackVolume(float? target)
    {
        IMMDeviceEnumerator enumerator = null;
        IMMDevice device = null;
        IAudioEndpointVolume endpoint = null;
        object endpointObject = null;

        try
        {
            enumerator = (IMMDeviceEnumerator)new MMDeviceEnumerator();
            Marshal.ThrowExceptionForHR(
                enumerator.GetDefaultAudioEndpoint(EDataFlow.Render, ERole.Multimedia, out device));

            Guid interfaceId = typeof(IAudioEndpointVolume).GUID;
            Marshal.ThrowExceptionForHR(
                device.Activate(ref interfaceId, CLSCTX.All, IntPtr.Zero, out endpointObject));
            endpoint = (IAudioEndpointVolume)endpointObject;

            if (!target.HasValue)
            {
                bool muted;
                float volume;
                Marshal.ThrowExceptionForHR(endpoint.GetMute(out muted));
                Marshal.ThrowExceptionForHR(endpoint.GetMasterVolumeLevelScalar(out volume));
                return muted ? 0.0f : volume;
            }

            Guid eventContext = Guid.Empty;
            Marshal.ThrowExceptionForHR(endpoint.SetMasterVolumeLevelScalar(target.Value, ref eventContext));
            Marshal.ThrowExceptionForHR(endpoint.SetMute(false, ref eventContext));
            return target.Value;
        }
        finally
        {
            if (endpoint != null) Marshal.ReleaseComObject(endpoint);
            if (device != null) Marshal.ReleaseComObject(device);
            if (enumerator != null) Marshal.ReleaseComObject(enumerator);
        }
    }
}
'@

function Set-ScreenBrightness([byte]$Brightness) {
    $result = Invoke-CimMethod -InputObject $brightnessControl -MethodName WmiSetBrightness -Arguments @{
        Timeout = [uint32]0
        Brightness = $Brightness
    }
    if ($result.ReturnValue -ne 0) {
        throw "Setting display brightness failed with WMI code $($result.ReturnValue)."
    }
}

try {
    $monitor = Get-CimInstance -Namespace 'root\wmi' -ClassName WmiMonitorBrightness |
        Where-Object Active | Select-Object -First 1
    if (-not $monitor) {
        throw 'No active display exposes Windows WMI brightness control.'
    }

    $brightnessControl = Get-CimInstance -Namespace 'root\wmi' -ClassName WmiMonitorBrightnessMethods |
        Where-Object { $_.Active -and $_.InstanceName -eq $monitor.InstanceName } |
        Select-Object -First 1
    if (-not $brightnessControl) {
        throw 'No brightness control was found for the active display.'
    }

    $currentVolume = [JasonAudio]::PlaybackVolume($null)
    $gameBrightness = $monitor.Level | Sort-Object { [Math]::Abs([int]$_ - 10) } | Select-Object -First 1
    $isGameMode = ($monitor.CurrentBrightness -eq $gameBrightness) -and ([Math]::Round($currentVolume * 100) -eq 5)
    $brightness = if ($isGameMode) { 100 } else { $gameBrightness }
    $volumePercent = if ($isGameMode) { 30 } else { 5 }

    Set-ScreenBrightness $brightness
    try {
        [void][JasonAudio]::PlaybackVolume([single]($volumePercent / 100))
    } catch {
        Set-ScreenBrightness $monitor.CurrentBrightness
        throw
    }
    Write-Output "Display brightness set to ${brightness}% and playback volume to ${volumePercent}%."
} catch {
    Write-Error $_ -ErrorAction Continue
    exit 1
}
