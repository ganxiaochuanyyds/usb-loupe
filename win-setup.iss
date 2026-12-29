; Inno Setup 6 installer script for Loupe (Windows x64)
#ifndef MyAppVersion
  #define MyAppVersion "0.8.1"
#endif

[Setup]
AppId={{B9F2E8D4-7C5A-4E1B-9F02-8C3A4E6D1B7A}
AppName=微镜 Loupe
AppVersion={#MyAppVersion}
AppVerName=微镜 Loupe {#MyAppVersion}
AppPublisher=ZhengYYDS
AppPublisherURL=https://weijing.zhengyyds.online/
AppSupportURL=https://weijing.zhengyyds.online/faq/
AppUpdatesURL=https://weijing.zhengyyds.online/download/
DefaultDirName={autopf}\Loupe
DefaultGroupName=微镜 Loupe
AllowNoIcons=yes
PrivilegesRequired=lowest
PrivilegesRequiredOverridesAllowed=dialog
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
OutputDir=out
OutputBaseFilename=Loupe-{#MyAppVersion}-Windows-x64-Setup
SetupIconFile=Loupe.ico
UninstallDisplayIcon={app}\loupe.exe
UninstallDisplayName=微镜 Loupe
Compression=lzma2/max
SolidCompression=yes
WizardStyle=modern
CloseApplications=yes
RestartApplications=no

[Languages]
#ifdef HasZhCn
Name: "chinesesimplified"; MessagesFile: "compiler:Languages\ChineseSimplified.isl"
#else
Name: "english"; MessagesFile: "compiler:Default.isl"
#endif

[Tasks]
Name: "desktopicon"; Description: "创建桌面快捷方式 (Create a desktop shortcut)"; GroupDescription: "附加任务 (Additional tasks):"

[Files]
Source: "target\release\loupe.exe"; DestDir: "{app}"; Flags: ignoreversion

[Icons]
Name: "{group}\微镜 Loupe"; Filename: "{app}\loupe.exe"
Name: "{group}\卸载 微镜 Loupe"; Filename: "{uninstallexe}"
Name: "{autodesktop}\微镜 Loupe"; Filename: "{app}\loupe.exe"; Tasks: desktopicon

[Run]
Filename: "{app}\loupe.exe"; Description: "立即启动 微镜 Loupe (Launch Loupe)"; Flags: nowait postinstall skipifsilent
