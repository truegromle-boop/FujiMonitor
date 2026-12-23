# Read only the firmware version property from the single connected X-A5.
$ErrorActionPreference = 'Stop'
Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
public static class FujiVersion {
    [StructLayout(LayoutKind.Sequential, Pack=4)] struct Key {
        public Guid id; public uint pid;
        public Key(string fmt, uint n) { id = new Guid(fmt); pid = n; }
    }
    [ComImport, Guid("a1567595-4c2f-4574-a6fa-ecef917b9a40"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface Manager { void GetDevices(IntPtr array, ref uint count); }
    [ComImport, Guid("625e2df8-6392-4cf0-9ad1-3cfa5f17775c"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface Device {
        void Open([MarshalAs(UnmanagedType.LPWStr)]string id, Values client);
        void Skip1(); void Content(out Content content); void Skip2(); void Skip3(); void Close();
    }
    [ComImport, Guid("6a96ed84-7c73-4480-9938-bf5af477d426"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface Content { void Skip1(); void Properties(out Props props); }
    [ComImport, Guid("7f6d695c-03df-4439-a809-59266beee3a6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface Props {
        void Skip1(); void Skip2();
        void GetValues([MarshalAs(UnmanagedType.LPWStr)]string id, Keys keys, out Values result);
    }
    [ComImport, Guid("6848f6f2-3155-4f86-b6f5-263eeeab3143"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface Values {
        void Skip1(); void Skip2(); void Skip3(); void Skip4(); void Skip5();
        void GetStringValue(ref Key key, [MarshalAs(UnmanagedType.LPWStr)]out string value);
        void SetUnsignedIntegerValue(ref Key key, uint value);
    }
    [ComImport, Guid("dada2357-e0ad-492e-98db-dd61c53ba353"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface Keys { void Skip1(); void Skip2(); void Add(ref Key key); }
    static object Com(string cls) { return Activator.CreateInstance(Type.GetTypeFromCLSID(new Guid(cls))); }
    static string Find() {
        Manager mgr = (Manager)Com("0af10cec-2ecd-4b92-9581-34f6ae0637f3");
        uint n = 0; mgr.GetDevices(IntPtr.Zero, ref n);
        if (n == 0 || n > 128) return null;
        int size = (int)n * IntPtr.Size;
        IntPtr arr = Marshal.AllocCoTaskMem(size);
        for (int j=0;j<size;j+=IntPtr.Size) Marshal.WriteIntPtr(arr,j,IntPtr.Zero);
        try {
            mgr.GetDevices(arr, ref n);
            string target = null;
            for(int j=0;j<size;j+=IntPtr.Size) {
                string id = Marshal.PtrToStringUni(Marshal.ReadIntPtr(arr,j));
                if (id == null || id.IndexOf("VID_04CB&PID_02D5",StringComparison.OrdinalIgnoreCase)<0) continue;
                if (target != null) return null;
                target = id;
            }
            return target;
        } finally {
            for(int j=0;j<size;j+=IntPtr.Size) Marshal.FreeCoTaskMem(Marshal.ReadIntPtr(arr,j));
            Marshal.FreeCoTaskMem(arr);
        }
    }
    public static string Read() {
        string id = Find(); if (id == null) return "No unique X-A5";
        Device dev = (Device)Com("728a21c5-3d9e-48d7-9810-864848f0f404");
        Values client = (Values)Com("0c15d503-d017-47ce-9016-7b3f978721cc");
        Key access = new Key("204d9f0c-2292-4080-9f42-40664e70f859",9);
        client.SetUnsignedIntegerValue(ref access, 0x80000000u); // GENERIC_READ, local client options
        Key fw = new Key("26d4979a-e643-4626-9e2b-736dc0c92fdc",3);
        Keys keys = (Keys)Com("de2d022d-2480-43be-97f0-d1fa2cf98f4f"); keys.Add(ref fw);
        dev.Open(id, client);
        try {
            Content content; Props props; Values result; string version;
            dev.Content(out content); content.Properties(out props);
            props.GetValues("DEVICE", keys, out result); result.GetStringValue(ref fw,out version);
            return System.Text.RegularExpressions.Regex.IsMatch(version.Trim(), @"^[vV]?\d{1,3}(\.\d{1,4}){1,3}$") ? version.Trim() : "Unrecognized version format";
        } finally { dev.Close(); }
    }
}
'@
try { [FujiVersion]::Read() } catch { 'WPD property not available: 0x{0:X8}' -f $_.Exception.GetBaseException().HResult }
